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
import java.util.function.Consumer;

/**
 * AR 会话控制器，负责 ARCore Session 生命周期、OpenGL 视图管理、扫描锚点采集、
 * 准心深度探测、Cloud Anchor 托管/解析与相机帧位姿分发。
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
    private volatile double crosshairDepthM = 1.0;
    private volatile long lastFrameTimestampNs;
    private volatile Transform lastWorldFromCamera;
    private long lastCaptureNs;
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

    /** 创建或复用已有的 GLSurfaceView，防止多次创建引发 EGL 上下文竞态与黑屏。 */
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

    /** 收集当前扫描过程中所有关键帧 Anchor 的最新优化位姿（必须在 GL 线程安全读取）。 */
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

    /** 释放所有扫描锚点。 */
    public void clearScanAnchors() {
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

    /** 在当前相机/地图原点托管 Cloud Anchor（有效期 1 天）。 */
    public void hostCloudAnchor(CloudAnchorCallback callback) {
        if (!BuildConfig.CLOUD_CONFIGURED) {
            callback.onError("未配置 ARCORE_API_KEY，Cloud Anchor 不可用（本地视觉定位可正常使用）");
            return;
        }
        if (surfaceView == null || session == null || !active) {
            callback.onError("AR 会话未就绪，请先进入 AR 页面并等待追踪正常");
            return;
        }
        surfaceView.queueEvent(() -> {
            try {
                if (session == null || lastWorldFromCamera == null) {
                    callback.onError("尚未获得有效相机位姿，请稍后重试");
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
                        callback.onError("Cloud Anchor 托管失败：" + status.name());
                    }
                    try { origin.detach(); } catch (Exception ignored) {}
                });
            } catch (Exception e) {
                callback.onError("Cloud Anchor 托管异常：" + e.getMessage());
            }
        });
    }

    /** 解析已托管的 Cloud Anchor 并将观测提交至 AbsolutePoseService。 */
    public void resolveCloudAnchor(String cloudAnchorId, CloudAnchorCallback callback) {
        if (!BuildConfig.CLOUD_CONFIGURED) {
            callback.onError("未配置 ARCORE_API_KEY，无法解析 Cloud Anchor");
            return;
        }
        if (cloudAnchorId == null || cloudAnchorId.isBlank()) {
            callback.onError("当前地图未绑定 Cloud Anchor");
            return;
        }
        if (surfaceView == null || session == null || !active) {
            callback.onError("AR 会话未就绪，请先进入 AR 页面");
            return;
        }
        surfaceView.queueEvent(() -> {
            try {
                if (session == null) {
                    callback.onError("AR 会话已关闭");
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
                        callback.onError("Cloud Anchor 解析失败：" + status.name());
                    }
                });
            } catch (Exception e) {
                callback.onError("Cloud Anchor 解析异常：" + e.getMessage());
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

        if (state == TrackingState.TRACKING) {
            lastFrameTimestampNs = f.getTimestamp();
            Transform t = FrameCapture.pose(camera.getPose());
            lastWorldFromCamera = t;
            if (poseService != null) {
                poseService.submitArFrame(f.getTimestamp(), t.m);
            }

            // 更新投影矩阵与屏幕中央准心深度估计
            camera.getProjectionMatrix(projectionMatrix, 0, 0.05f, 50.0f);
            int vw = surfaceView != null ? surfaceView.getWidth() : 0;
            int vh = surfaceView != null ? surfaceView.getHeight() : 0;
            if (vw > 0 && vh > 0) {
                try {
                    List<HitResult> hits = f.hitTest(vw / 2f, vh / 2f);
                    for (HitResult hit : hits) {
                        Trackable trackable = hit.getTrackable();
                        if ((trackable instanceof Plane && ((Plane) trackable).isPoseInPolygon(hit.getHitPose()))
                                || (trackable instanceof Point)) {
                            double dist = hit.getDistance();
                            if (dist >= 0.25 && dist <= 8.0) {
                                crosshairDepthM = dist;
                                break;
                            }
                        }
                    }
                } catch (Exception ignored) {}
                if (projectionListener != null) {
                    projectionListener.onFrameProjection(projectionMatrix.clone(), vw, vh, crosshairDepthM);
                }
            }

            // 视觉关键帧采集或重定位（500ms 节流）
            if (visualCoordinator != null && visualCoordinator.ready()
                    && f.getTimestamp() - lastCaptureNs > 500_000_000L) {
                lastCaptureNs = f.getTimestamp();
                try {
                    Observation obs = FrameCapture.copy(f);
                    final boolean isScanning = visualCoordinator.scanning();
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

        if (statusListener != null) {
            String desc = switch (state) {
                case TRACKING -> "追踪正常";
                case PAUSED -> "正在搜索特征点…";
                case STOPPED -> "追踪已停止";
            };
            statusListener.onStatus(desc, state);
        }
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
            statusListener.onStatus("相机异常: " + (e == null ? "未知错误" : e.getMessage()), TrackingState.STOPPED);
        }
    }

    @Override
    public int rotation() {
        if (activity.getDisplay() != null) return activity.getDisplay().getRotation();
        return Surface.ROTATION_0;
    }
}
