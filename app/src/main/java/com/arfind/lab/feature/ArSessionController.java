package com.arfind.lab.feature;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.opengl.GLSurfaceView;
import android.view.Surface;
import com.arfind.lab.spatial.AbsolutePoseService;
import com.arfind.lab.spatial.CameraRenderer;
import com.arfind.lab.spatial.FrameCapture;
import com.arfind.lab.spatial.Transform;
import com.arfind.lab.feature.VisualCoordinator;
import com.google.ar.core.*;

/**
 * AR 会话控制器，负责 ARCore Session 生命周期、OpenGL 视图管理与相机帧位姿分发。
 */
public final class ArSessionController implements CameraRenderer.Listener {
    /**
     * 帧状态监听器，向 UI 汇报当前追踪状态与提示信息。
     */
    public interface FrameStatusListener {
        void onStatus(String statusText, TrackingState trackingState);
    }

    private final Activity activity;
    private Session session;
    private boolean active;
    private CameraRenderer renderer;
    private GLSurfaceView surfaceView;
    private AbsolutePoseService poseService;
    private FrameStatusListener statusListener;
    private VisualCoordinator visualCoordinator;
    private long lastCaptureNs;

    public ArSessionController(Activity a) {
        activity = a;
    }

    public void setPoseService(AbsolutePoseService service) {
        this.poseService = service;
    }

    public void setStatusListener(FrameStatusListener listener) {
        this.statusListener = listener;
    }
    public void setVisualCoordinator(VisualCoordinator coordinator) { this.visualCoordinator=coordinator; }

    /**
     * 创建或复用已有的 GLSurfaceView，防止多次创建引发 EGL 上下文竞态与黑屏。
     */
    public synchronized GLSurfaceView createView() {
        if (surfaceView != null) {
            return surfaceView;
        }
        surfaceView = new GLSurfaceView(activity);
        surfaceView.setEGLContextClientVersion(3);
        renderer = new CameraRenderer(this);
        surfaceView.setRenderer(renderer);
        surfaceView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        return surfaceView;
    }

    public synchronized void resume() throws Exception {
        if (activity.checkSelfPermission("android.permission.CAMERA") != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{"android.permission.CAMERA"}, 42);
            return;
        }
        if (session == null) {
            session = new Session(activity);
            Config c = session.getConfig();
            c.setFocusMode(Config.FocusMode.AUTO);
            c.setUpdateMode(Config.UpdateMode.LATEST_CAMERA_IMAGE);
            session.configure(c);
        }
        if (!active) {
            session.resume();
            active = true;
            if (surfaceView != null) {
                surfaceView.onResume();
            }
        }
    }

    public synchronized void pause() {
        if (active && session != null) {
            session.pause();
            active = false;
            if (surfaceView != null) {
                surfaceView.onPause();
            }
        }
    }

    public Session session() {
        return session;
    }

    public boolean cameraActive() {
        return active;
    }

    @Override
    public void frame(Frame f) {
        if (f == null) return;
        Camera camera = f.getCamera();
        TrackingState state = camera.getTrackingState();

        // 提交帧位姿到空间绝对定位服务
        if (poseService != null && state == TrackingState.TRACKING) {
            Transform t = FrameCapture.pose(camera.getPose());
            poseService.submitArFrame(f.getTimestamp(), t.m);
            if (visualCoordinator != null && f.getTimestamp()-lastCaptureNs > 500_000_000L) {
                lastCaptureNs=f.getTimestamp();
                try {
                    visualCoordinator.submit(FrameCapture.copy(f), accepted -> {});
                } catch (Exception ignored) { }
            }
        }

        // 通知状态监听器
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
        // 渲染心跳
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
        if (activity.getDisplay() != null) {
            return activity.getDisplay().getRotation();
        }
        return Surface.ROTATION_0;
    }
}
