package com.arfind.lab.vision;

import com.arfind.lab.core.Transform;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 实时绝对位姿发布器与 SE(3) 切空间信息滤波器。
 */
public final class AbsolutePoseProvider {
    public static final int SOURCE_VISUAL = 1, SOURCE_CLOUD = 2, SOURCE_EXTERNAL = 4;

    public record Snapshot(long timestampNs, Transform mapFromCamera, double[] covariance6x6,
                            int sourceMask, double confidence, long referenceVersion,
                            double innovation, String status) {}

    private final CopyOnWriteArrayList<Consumer<Snapshot>> listeners = new CopyOnWriteArrayList<>();
    private volatile Snapshot latest;
    private Transform lastArPose;
    private long referenceVersion;

    public void subscribe(Consumer<Snapshot> l) {
        listeners.add(l);
        if (latest != null) l.accept(latest);
    }

    public void unsubscribe(Consumer<Snapshot> l) {
        listeners.remove(l);
    }

    public Snapshot latest() { return latest; }
    public Snapshot snapshot() { return latest; }
    public Snapshot at(long t) { return latest != null && latest.timestampNs <= t ? latest : null; }

    public synchronized void publish(Snapshot v) {
        latest = v;
        for (Consumer<Snapshot> l : listeners) l.accept(v);
    }

    /**
     * 输入 ARCore 帧相对位姿，在切空间进行位姿推演与协方差膨胀传播。
     */
    public synchronized void submitArRelative(long t, Transform arPose) {
        if (arPose == null) return;
        if (lastArPose == null || latest == null) {
            lastArPose = arPose;
            return;
        }

        Transform delta = lastArPose.inverse().times(arPose);
        lastArPose = arPose;

        // 位姿传播
        Transform propagated = latest.mapFromCamera().times(delta);

        // 计算运动幅度与时间差，注入过程噪声
        double dt = Math.max(1e-4, Math.min(1.0, (t - latest.timestampNs()) / 1e9));
        double transDisp = Math.sqrt(delta.m[12] * delta.m[12] + delta.m[13] * delta.m[13] + delta.m[14] * delta.m[14]);
        double rotCos = Math.max(-1.0, Math.min(1.0, (delta.m[0] + delta.m[5] + delta.m[10] - 1.0) * 0.5));
        double rotRad = Math.acos(rotCos);

        double qTrans = 0.001 * dt + 0.05 * transDisp * transDisp;
        double qRot = 0.0001 * dt + 0.01 * rotRad * rotRad;

        double[] cov = latest.covariance6x6().clone();
        cov[0] += qTrans; cov[7] += qTrans; cov[14] += qTrans;
        cov[21] += qRot;  cov[28] += qRot;  cov[35] += qRot;

        double conf = Math.max(0.1, latest.confidence() * 0.999);
        publish(new Snapshot(t, propagated, cov, latest.sourceMask(), conf, referenceVersion, latest.innovation(), "propagated"));
    }

    /**
     * 输入视觉/云锚点绝对观测，执行 SE(3) 切空间信息滤波器更新。
     */
    public synchronized void submitAbsolute(long t, Transform pose, double[] obsCov, int source, double innovation) {
        if (obsCov == null || obsCov.length != 36) {
            throw new IllegalArgumentException("协方差需要 6×6 矩阵");
        }
        if (latest == null) {
            publish(new Snapshot(t, pose, obsCov.clone(), source, 1.0, referenceVersion, innovation, "absolute"));
            return;
        }

        // 计算当前观测相对先验预测的创新量
        Transform delta = latest.mapFromCamera().inverse().times(pose);
        double[] xiObs = SE3Fusion.log(delta);
        double innovNorm = SE3Fusion.norm6(xiObs);
        double transDist = latest.mapFromCamera().distance(pose);
        double rotDeg = latest.mapFromCamera().rotationDegrees(pose);

        // 若位姿跳变过大 (距离 > 0.6m 或旋转 > 35度)，说明 ARCore 发生了较大重定位或跟踪漂移，触发参考重置
        if (transDist > 0.6 || rotDeg > 35.0) {
            resetArReference(lastArPose);
            publish(new Snapshot(t, pose, obsCov.clone(), source, 1.0, referenceVersion, innovNorm, "reset_absolute"));
            return;
        }

        // 正常信息滤波器更新:
        // Lambda_prior = Sigma_prior^-1, Lambda_obs = Sigma_obs^-1
        // Lambda_post = Lambda_prior + Lambda_obs
        // eta_post = Lambda_obs * xi_obs (以 prior 为切空间原点，xi_prior = 0)
        // xi_post = Lambda_post^-1 * eta_post
        // Sigma_post = Lambda_post^-1
        double[] lambdaPrior = SE3Fusion.invert6x6(latest.covariance6x6());
        double[] lambdaObs = SE3Fusion.invert6x6(obsCov);
        double[] lambdaPost = SE3Fusion.add6x6(lambdaPrior, lambdaObs);
        double[] sigmaPost = SE3Fusion.invert6x6(lambdaPost);

        double[] etaPost = SE3Fusion.matVec6(lambdaObs, xiObs);
        double[] xiPost = SE3Fusion.matVec6(sigmaPost, etaPost);

        Transform updatedPose = latest.mapFromCamera().times(SE3Fusion.exp(xiPost));
        publish(new Snapshot(t, updatedPose, sigmaPost, latest.sourceMask() | source, 1.0, referenceVersion, innovNorm, "absolute"));
    }

    /**
     * ARCore 世界坐标系发生破坏性跳变或丢失重置时，更新参考版本并清空旧世界坐标对齐。
     */
    public synchronized void resetArReference(Transform p) {
        referenceVersion++;
        lastArPose = p;
        if (latest != null) {
            publish(new Snapshot(latest.timestampNs(), latest.mapFromCamera(), latest.covariance6x6(),
                latest.sourceMask(), latest.confidence(), referenceVersion, latest.innovation(), "reference_reset"));
        }
    }
}
