package com.arfind.lab.feature;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.opengl.GLSurfaceView;
import android.view.Surface;
import com.arfind.lab.BuildConfig;
import com.arfind.lab.spatial.AbsolutePoseService;
import com.arfind.lab.spatial.CameraRenderer;
import com.arfind.lab.spatial.FrameCapture;
import com.arfind.lab.spatial.Transform;
import com.arfind.lab.vision.model.Observation;
import com.google.ar.core.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * AR 会话控制器：
 * - 负责会话生命周期、OpenGL 视图管理、按需实景缩略图捕获、扫描锚点管理与自适应视觉调度；
 * - 10Hz 节流深度探测 + EMA 平滑，30Hz 叠加层投影派发，状态去重通知，确保相机预览 60fps 零卡顿。
 */
public final class ArSessionController implements CameraRenderer.Listener {
    public interface FrameStatusListener {
        void onStatus(String statusText, TrackingState trackingState);
    }

    public interface FrameProjectionListener {
        void onFrameProjection(float[] projectionMatrix, int viewportWidth, int viewportHeight, double crosshairDepthM);
    }

    public interface CloudAnchorCallback {
        void onSuccess(String cloudAnchorId);
        void onError(String message);
    }

    private static final long HIT_TEST_INTERVAL_NS = 100_000_000L;     // 10 Hz
    private static final long PROJECTION_INTERVAL_NS = 33_000_000L;    // ~30 Hz
    private static final long HUD_INTERVAL_NS = 200_000_000L;          // 5 Hz
    private static final long SCAN_MIN_INTERVAL_NS = 250_000_000L;     // 扫描最小间隔
    private static final long RELOCALIZE_INTERVAL_NS = 350_000_000L;   // 未定位快速重定位
    private static final long STEADY_MIN_INTERVAL_NS = 800_000_000L;   // 稳态最小校验间隔

    private final Activity activity;
    private Session session;
    private boolean active;
    private CameraRenderer renderer;
    private GLSurfaceView surfaceView;
    private AbsolutePoseService poseService;
    private FrameStatusListener statusListener;
    private FrameProjectionListener projectionListener;
    private VisualCoordinator visualCoordinator;

    private final List<Anchor> scanAnchors = new ArrayList<>();
    private final Queue<Anchor> pendingDetach = new ArrayDeque<>();
    private final float[] projectionMatrix = new float[16];
    private final AtomicReference<Consumer<byte[]>> pendingThumbnailRequest = new AtomicReference<>();

    private volatile double crosshairDepthM = 1.0;
    private volatile long lastFrameTimestampNs;
    private volatile Transform lastWorldFromCamera;

    private long lastHitTestNs;
    private long lastProjectionDispatchNs;
    private long lastHudDispatchNs;
    private long lastCaptureNs;
    private Transform lastScanCapturePose;
    private TrackingState lastNotifiedTrackingState;

    private HostCloudAnchorFuture hostingFuture;
    private ResolveCloudAnchorFuture resolvingFuture;
    private Anchor resolvedCloudAnchor;

    public ArSessionController(Activity a) {
        activity = a;
    }

    public void setPoseService(AbsolutePoseService service) { this.poseService = service; }
    public void setStatusListener(FrameStatusListener listener) { this.statusListener = listener; }
    public void setProjectionListener(FrameProjectionListener listener) { this.projectionListener = listener; }
    public void setVisualCoordinator(VisualCoordinator coordinator) { this.visualCoordinator = coordinator; }

    public double crosshairDepthM() { return crosshairDepthM; }
    public boolean isCloudConfigured() { return BuildConfig.CLOUD_CONFIGURED; }

    /** 请求在下一渲染帧捕获一张轻量实景缩略图（不阻塞 UI，零日常帧开销）。 */
    public void captureThumbnail(Consumer<byte[]> callback) {
        if (!active || surfaceView == null) {
            callback.accept(null);
            return;
        }
        pendingThumbnailRequest.set(callback);
    }

    public synchronized GLSurfaceView createView() {
        if (surfaceView != null) return surfaceView;
        surfaceView = new GLSurfaceView(activity);
        surfaceView.setEGLContextClientVersion(3);
        renderer = new CameraRenderer(this);
        surfaceView.setRenderer(renderer);
        surfaceView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        return surfaceView;
    }

    public synchronized void resume() throws Exception {
        if (activity.checkSelfPermission("android.permission.CAMERA") != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (session == null) {
            session = new Session(activity);
            Config c = session.getConfig();
            c.setFocusMode(Config.FocusMode.AUTO);
            c.setUpdateMode(Config.UpdateMode.LATEST_CAMERA_IMAGE);
            c.setCloudAnchorMode(BuildConfig.CLOUD_CONFIGURED
                    ? Config.CloudAnchorMode.ENABLED
                    : Config.CloudAnchorMode.DISABLED);
            session.configure(c);
        }
        if (!active) {
            session.resume();
            active = true;
            if (surfaceView != null) surfaceView.onResume();
        }
    }

    public synchronized void pause() {
        if (active && session != null) {
            session.pause();
            active = false;
            if (surfaceView != null) surfaceView.onPause();
        }
    }

    public synchronized void destroy() {
        clearScanAnchors();
        if (hostingFuture != null) { hostingFuture.cancel(); hostingFuture = null; }
        if (resolvingFuture != null) { resolvingFuture.cancel(); resolvingFuture = null; }
        if (resolvedCloudAnchor != null) {
            try { resolvedCloudAnchor.detach(); } catch (Exception ignored) {}
            resolvedCloudAnchor = null;
        }
        if (session != null) {
            try { session.close(); } catch (Exception ignored) {}
            session = null;
            active = false;
        }
    }

    public void collectScanAnchorPoses(Consumer<List<Transform>> callback) {
        if (surfaceView == null) {
            callback.accept(List.of());
            return;
        }
        surfaceView.queueEvent(() -> {
            List<Transform> poses = new ArrayList<>();
            synchronized (scanAnchors) {
                for (Anchor a : scanAnchors) {
                    try {
                        poses.add(FrameCapture.pose(a.getPose()));
                    } catch (Exception ignored) {}
                }
            }
            callback.accept(poses);
        });
    }

    public void clearScanAnchors() {
        lastScanCapturePose = null;
        if (surfaceView != null) {
            surfaceView.queueEvent(this::detachAllScanAnchorsOnGlThread);
        } else {
            detachAllScanAnchorsOnGlThread();
        }
    }

    private void detachAllScanAnchorsOnGlThread() {
        synchronized (scanAnchors) {
            for (Anchor a : scanAnchors) {
                try { a.detach(); } catch (Exception ignored) {}
            }
            scanAnchors.clear();
        }
    }

    public void hostCloudAnchor(CloudAnchorCallback callback) {
        if (!BuildConfig.CLOUD_CONFIGURED) {
            callback.onError("当前设备使用纯本地空间记忆，无需云端配置");
            return;
        }
        if (surfaceView == null || session == null || !active) {
            callback.onError("请先进入 AR 画面并等待空间就绪");
            return;
        }
        surfaceView.queueEvent(() -> {
            try {
                if (session == null || lastWorldFromCamera == null) {
                    callback.onError("画面尚未稳定，请稍后重试");
                    return;
                }
                Anchor origin = session.createAnchor(new Pose(
                        lastWorldFromCamera.translationFloats(),
                        lastWorldFromCamera.quaternionFloats()));
                if (hostingFuture != null) hostingFuture.cancel();
                hostingFuture = session.hostCloudAnchorAsync(origin, 1, (cloudId, status) -> {
                    if (status == Anchor.CloudAnchorState.SUCCESS && cloudId != null && !cloudId.isBlank()) {
                        callback.onSuccess(cloudId);
                    } else {
                        callback.onError("云端同步暂未成功，本地空间记忆不受影响");
                    }
                    try { origin.detach(); } catch (Exception ignored) {}
                });
            } catch (Exception e) {
                callback.onError("云端同步异常：" + e.getMessage());
            }
        });
    }

    public void resolveCloudAnchor(String cloudAnchorId, CloudAnchorCallback callback) {
        if (!BuildConfig.CLOUD_CONFIGURED || cloudAnchorId == null || cloudAnchorId.isBlank()) {
            callback.onError("该房间未开启云端同步");
            return;
        }
        if (surfaceView == null || session == null || !active) {
            callback.onError("请先进入 AR 画面");
            return;
        }
        surfaceView.queueEvent(() -> {
            try {
                if (session == null) {
                    callback.onError("相机尚未就绪");
                    return;
                }
                if (resolvingFuture != null) resolvingFuture.cancel();
                resolvingFuture = session.resolveCloudAnchorAsync(cloudAnchorId, (anchor, status) -> {
                    if (status == Anchor.CloudAnchorState.SUCCESS && anchor != null) {
                        if (resolvedCloudAnchor != null) {
                            try { resolvedCloudAnchor.detach(); } catch (Exception ignored) {}
                        }
                        resolvedCloudAnchor = anchor;
                        Transform worldFromAnchor = FrameCapture.pose(anchor.getPose());
                        Transform worldFromCam = lastWorldFromCamera;
                        if (poseService != null && worldFromCam != null && lastFrameTimestampNs > 0) {
                            Transform mapFromCam = worldFromAnchor.inverse().times(worldFromCam);
                            poseService.submitAbsoluteObservation(lastFrameTimestampNs, mapFromCam.m,
                                    AbsolutePoseService.diagonal(0.02), AbsolutePoseService.CLOUD, 0);
                        }
                        callback.onSuccess(cloudAnchorId);
                    } else {
                        callback.onError("云端校准未完成，已自动使用本地识别");
                    }
                });
            } catch (Exception e) {
                callback.onError("云端校准异常：" + e.getMessage());
            }
        });
    }

    @Override public Session session() { return session; }
    @Override public boolean cameraActive() { return active; }

    @Override
    public void frame(Frame f) {
        if (f == null) return;
        Camera camera = f.getCamera();
        TrackingState state = camera.getTrackingState();
        long ts = f.getTimestamp();

        // 处理按需实景缩略图捕获请求
        Consumer<byte[]> thumbCb = pendingThumbnailRequest.getAndSet(null);
        if (thumbCb != null) {
            byte[] jpeg = FrameCapture.captureJpegThumbnail(f, 76);
            thumbCb.accept(jpeg);
        }

        if (state == TrackingState.TRACKING) {
            lastFrameTimestampNs = ts;
            Transform t = FrameCapture.pose(camera.getPose());
            lastWorldFromCamera = t;
            if (poseService != null) {
                poseService.submitArFrame(ts, t.m);
            }

            int vw = surfaceView != null ? surfaceView.getWidth() : 0;
            int vh = surfaceView != null ? surfaceView.getHeight() : 0;
            if (vw > 0 && vh > 0) {
                // 10 Hz 节流准心深度探测 + EMA 平滑
                if (ts - lastHitTestNs >= HIT_TEST_INTERVAL_NS) {
                    lastHitTestNs = ts;
                    try {
                        List<HitResult> hits = f.hitTest(vw / 2f, vh / 2f);
                        for (HitResult hit : hits) {
                            Trackable trackable = hit.getTrackable();
                            if ((trackable instanceof Plane && ((Plane) trackable).isPoseInPolygon(hit.getHitPose()))
                                    || (trackable instanceof Point)) {
                                double dist = hit.getDistance();
                                if (dist >= 0.25 && dist <= 8.0) {
                                    crosshairDepthM = crosshairDepthM * 0.72 + dist * 0.28;
                                    break;
                                }
                            }
                        }
                    } catch (Exception ignored) {}
                }

                // ~30 Hz 节流叠加层投影更新
                if (projectionListener != null && ts - lastProjectionDispatchNs >= PROJECTION_INTERVAL_NS) {
                    lastProjectionDispatchNs = ts;
                    camera.getProjectionMatrix(projectionMatrix, 0, 0.05f, 50.0f);
                    projectionListener.onFrameProjection(projectionMatrix.clone(), vw, vh, crosshairDepthM);
                }
            }

            // 自适应视觉调度：按模式与运动变化决定是否抽帧，杜绝无效拷贝与发热卡顿
            if (visualCoordinator != null && visualCoordinator.ready() && shouldDispatchVisualFrame(ts, t)) {
                lastCaptureNs = ts;
                try {
                    Observation obs = FrameCapture.copy(f);
                    final boolean isScanning = visualCoordinator.scanning();
                    if (isScanning) {
                        lastScanCapturePose = t;
                    }
                    final Anchor candidateAnchor = isScanning && session != null
                            ? session.createAnchor(camera.getPose())
                            : null;
                    visualCoordinator.submit(obs, accepted -> {
                        if (candidateAnchor != null) {
                            if (accepted) {
                                synchronized (scanAnchors) { scanAnchors.add(candidateAnchor); }
                            } else {
                                synchronized (pendingDetach) { pendingDetach.add(candidateAnchor); }
                            }
                        }
                    });
                } catch (Exception ignored) {}
            }
        } else if (state == TrackingState.STOPPED && poseService != null) {
            poseService.trackingLost();
        }

        // HUD 状态去重 + 5 Hz 节流，避免 60fps 刷爆主线程消息队列
        if (statusListener != null && (state != lastNotifiedTrackingState || ts - lastHudDispatchNs >= HUD_INTERVAL_NS)) {
            lastNotifiedTrackingState = state;
            lastHudDispatchNs = ts;
            String desc = switch (state) {
                case TRACKING -> "画面稳定";
                case PAUSED -> "正在感知周围环境…";
                case STOPPED -> "相机追踪已暂停";
            };
            statusListener.onStatus(desc, state);
        }
    }

    private boolean shouldDispatchVisualFrame(long ts, Transform currentPose) {
        if (visualCoordinator.scanning()) {
            if (ts - lastCaptureNs < SCAN_MIN_INTERVAL_NS) return false;
            if (lastScanCapturePose == null) return true;
            return lastScanCapturePose.distanceSquared(currentPose) >= 0.10 * 0.10
                    || !lastScanCapturePose.isRotationLessThanDegrees(currentPose, 10.0);
        }
        // 定位模式：未锁定时快速重定位；已锁定稳态时仅在显著移动或周期漂移检查时触发
        if (poseService == null || poseService.latest() == null) {
            return ts - lastCaptureNs >= RELOCALIZE_INTERVAL_NS;
        }
        return ts - lastCaptureNs >= STEADY_MIN_INTERVAL_NS
                && poseService.needsVisualRefresh(ts, currentPose);
    }

    @Override
    public void tick() {
        synchronized (pendingDetach) {
            while (!pendingDetach.isEmpty()) {
                Anchor a = pendingDetach.poll();
                if (a != null) {
                    try { a.detach(); } catch (Exception ignored) {}
                }
            }
        }
    }

    @Override
    public void failure(Exception e) {
        active = false;
        if (statusListener != null) {
            statusListener.onStatus("相机启动遇到问题，请稍后重试", TrackingState.STOPPED);
        }
    }

    @Override
    public int rotation() {
        if (activity.getDisplay() != null) return activity.getDisplay().getRotation();
        return Surface.ROTATION_0;
    }
}
