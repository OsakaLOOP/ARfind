package com.arfind.lab.spatial;

import java.util.Arrays;

/** 列优先刚体变换，采用 T_A_B 命名，平移单位为米。 */
public final class Transform {
    public final double[] m;

    public Transform(double[] matrix) {
        if (matrix.length != 16) throw new IllegalArgumentException("变换矩阵需要 16 个元素");
        for (double v : matrix) if (!Double.isFinite(v)) throw new IllegalArgumentException("变换包含非有限值");
        m = matrix.clone();
    }

    public static Transform identity() {
        return new Transform(new double[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1});
    }

    public static Transform from(float[] t, float[] q) {
        double x = q[0], y = q[1], z = q[2], w = q[3];
        double n = Math.sqrt(x * x + y * y + z * z + w * w);
        if (n < 1e-12) throw new IllegalArgumentException("四元数长度为零");
        x /= n; y /= n; z /= n; w /= n;
        return new Transform(new double[]{
            1 - 2 * (y * y + z * z), 2 * (x * y + z * w), 2 * (x * z - y * w), 0,
            2 * (x * y - z * w), 1 - 2 * (x * x + z * z), 2 * (y * z + x * w), 0,
            2 * (x * z + y * w), 2 * (y * z - x * w), 1 - 2 * (x * x + y * y), 0,
            t[0], t[1], t[2], 1});
    }

    public static Transform opticalFlip() {
        return new Transform(new double[]{1, 0, 0, 0, 0, -1, 0, 0, 0, 0, -1, 0, 0, 0, 0, 1});
    }

    /** 沿平移线性插值并沿旋转四元数球面线性插值（SLERP），alpha ∈ [0, 1]。 */
    public static Transform interpolate(Transform a, Transform b, double alpha) {
        double t = Math.max(0.0, Math.min(1.0, alpha));
        float[] pos = new float[]{
            (float) (a.m[12] + (b.m[12] - a.m[12]) * t),
            (float) (a.m[13] + (b.m[13] - a.m[13]) * t),
            (float) (a.m[14] + (b.m[14] - a.m[14]) * t)
        };
        double[] qa = a.quaternion();
        double[] qb = b.quaternion();
        double dot = qa[0] * qb[0] + qa[1] * qb[1] + qa[2] * qb[2] + qa[3] * qb[3];
        if (dot < 0.0) {
            dot = -dot;
            for (int i = 0; i < 4; i++) qb[i] = -qb[i];
        }
        double[] q = new double[4];
        if (dot > 0.9995) {
            for (int i = 0; i < 4; i++) q[i] = qa[i] + (qb[i] - qa[i]) * t;
        } else {
            double theta = Math.acos(Math.max(-1.0, Math.min(1.0, dot)));
            double sinTheta = Math.sin(theta);
            double wa = Math.sin((1.0 - t) * theta) / sinTheta;
            double wb = Math.sin(t * theta) / sinTheta;
            for (int i = 0; i < 4; i++) q[i] = wa * qa[i] + wb * qb[i];
        }
        return from(pos, new float[]{(float) q[0], (float) q[1], (float) q[2], (float) q[3]});
    }

    public Transform times(Transform b) {
        double[] out = new double[16];
        for (int c = 0; c < 4; c++)
            for (int r = 0; r < 4; r++)
                for (int k = 0; k < 4; k++)
                    out[c * 4 + r] += m[k * 4 + r] * b.m[c * 4 + k];
        return new Transform(out);
    }

    public Transform inverse() {
        double[] out = identity().m;
        for (int c = 0; c < 3; c++)
            for (int r = 0; r < 3; r++)
                out[c * 4 + r] = m[r * 4 + c];
        for (int r = 0; r < 3; r++)
            out[12 + r] = -(out[r] * m[12] + out[4 + r] * m[13] + out[8 + r] * m[14]);
        return new Transform(out);
    }

    public double[] point(double x, double y, double z) {
        return new double[]{
            m[0] * x + m[4] * y + m[8] * z + m[12],
            m[1] * x + m[5] * y + m[9] * z + m[13],
            m[2] * x + m[6] * y + m[10] * z + m[14]
        };
    }

    public double distance(Transform b) {
        return Math.sqrt(sq(m[12] - b.m[12]) + sq(m[13] - b.m[13]) + sq(m[14] - b.m[14]));
    }

    public double rotationDegrees(Transform b) {
        Transform delta = inverse().times(b);
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, (delta.m[0] + delta.m[5] + delta.m[10] - 1) / 2))));
    }

    /** 相对基准相机固定轴的外禀 XYZ Euler 角，R = Rz(z) Ry(y) Rx(x)。 */
    public double[] eulerXyzDegrees() {
        double y = Math.asin(Math.max(-1, Math.min(1, -m[2])));
        double x, z;
        if (Math.abs(Math.cos(y)) > 1e-7) {
            x = Math.atan2(m[6], m[10]);
            z = Math.atan2(m[1], m[0]);
        } else {
            x = Math.atan2(-m[9], m[5]);
            z = 0;
        }
        return new double[]{Math.toDegrees(x), Math.toDegrees(y), Math.toDegrees(z)};
    }

    public double[] quaternion() {
        double x, y, z, w, tr = m[0] + m[5] + m[10];
        if (tr > 0) {
            double s = Math.sqrt(tr + 1) * 2;
            w = s / 4; x = (m[6] - m[9]) / s; y = (m[8] - m[2]) / s; z = (m[1] - m[4]) / s;
        } else if (m[0] > m[5] && m[0] > m[10]) {
            double s = Math.sqrt(1 + m[0] - m[5] - m[10]) * 2;
            w = (m[6] - m[9]) / s; x = s / 4; y = (m[4] + m[1]) / s; z = (m[8] + m[2]) / s;
        } else if (m[5] > m[10]) {
            double s = Math.sqrt(1 + m[5] - m[0] - m[10]) * 2;
            w = (m[8] - m[2]) / s; x = (m[4] + m[1]) / s; y = s / 4; z = (m[9] + m[6]) / s;
        } else {
            double s = Math.sqrt(1 + m[10] - m[0] - m[5]) * 2;
            w = (m[1] - m[4]) / s; x = (m[8] + m[2]) / s; y = (m[9] + m[6]) / s; z = s / 4;
        }
        double sign = w < 0 ? -1 : 1;
        return new double[]{sign * x, sign * y, sign * z, sign * w};
    }

    public float[] translationFloats() { return new float[]{(float) m[12], (float) m[13], (float) m[14]}; }

    public float[] quaternionFloats() {
        double[] q = quaternion();
        return new float[]{(float) q[0], (float) q[1], (float) q[2], (float) q[3]};
    }

    /**
     * 以光学相机内参将地图点投影到图像像素（ARCore 相机 -Z 朝前经 opticalFlip 转为 +Z 朝前光学系）。
     * 返回 null 表示位于相机后方。
     */
    public static float[] project(Transform mapFromCamera, double[] mapPoint,
                                  double fx, double fy, double cx, double cy) {
        double[] optical = opticalFlip().times(mapFromCamera.inverse()).point(mapPoint[0], mapPoint[1], mapPoint[2]);
        if (optical[2] <= 1e-6) return null;
        return new float[]{(float) (fx * optical[0] / optical[2] + cx),
                (float) (fy * optical[1] / optical[2] + cy)};
    }

    /**
     * 计算地图点在相机坐标系下的相对方向（+X 右，+Y 上，+Z 远离前方；前向深度为 -camZ），
     * 并结合 OpenGL 4x4 投影矩阵返回屏幕像素坐标（若位于相机后方则返回 null）。
     */
    public static float[] projectToScreen(Transform mapFromCamera, double[] mapPoint,
                                          float[] projectionMatrix, int viewWidth, int viewHeight) {
        if (projectionMatrix == null || projectionMatrix.length != 16 || viewWidth <= 0 || viewHeight <= 0) {
            return null;
        }
        double[] cam = mapFromCamera.inverse().point(mapPoint[0], mapPoint[1], mapPoint[2]);
        if (cam[2] >= -1e-4) return null; // ARCore/OpenGL 相机前向为 -Z
        double x = cam[0], y = cam[1], z = cam[2];
        double clipX = projectionMatrix[0] * x + projectionMatrix[4] * y + projectionMatrix[8] * z + projectionMatrix[12];
        double clipY = projectionMatrix[1] * x + projectionMatrix[5] * y + projectionMatrix[9] * z + projectionMatrix[13];
        double clipW = projectionMatrix[3] * x + projectionMatrix[7] * y + projectionMatrix[11] * z + projectionMatrix[15];
        if (Math.abs(clipW) < 1e-6 || clipW < 0) return null;
        double ndcX = clipX / clipW;
        double ndcY = clipY / clipW;
        float sx = (float) ((ndcX * 0.5 + 0.5) * viewWidth);
        float sy = (float) ((0.5 - ndcY * 0.5) * viewHeight);
        return new float[]{sx, sy};
    }

    /**
     * 计算从相机看向地图点的水平偏航角（弧度，0 为正前方，正向右，负向左）与俯仰角（弧度）。
     */
    public static double[] cameraBearingRadians(Transform mapFromCamera, double[] mapPoint) {
        double[] cam = mapFromCamera.inverse().point(mapPoint[0], mapPoint[1], mapPoint[2]);
        double forward = -cam[2];
        double yaw = Math.atan2(cam[0], forward);
        double horiz = Math.hypot(cam[0], forward);
        double pitch = Math.atan2(cam[1], Math.max(1e-6, horiz));
        return new double[]{yaw, pitch};
    }

    private static double sq(double x) { return x * x; }

    @Override public String toString() { return Arrays.toString(m); }
}
