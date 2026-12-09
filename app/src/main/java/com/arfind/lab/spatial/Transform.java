package com.arfind.lab.spatial;

import java.util.Arrays;

/** 列优先刚体变换，采用 T_A_B 命名，平移单位为米。 */
public final class Transform {
    public final double[] m;

    public Transform(double[] matrix) {
        if (matrix.length != 16) throw new IllegalArgumentException("变换矩阵需要 16 个元素");
        for (int i = 0; i < 16; i++) {
            if (!Double.isFinite(matrix[i])) throw new IllegalArgumentException("变换包含非有限值");
        }
        m = matrix.clone();
    }

    private Transform(double[] trustedMatrix, boolean trusted) {
        m = trustedMatrix;
    }

    /** 内部零拷贝构造（调用方保证数组长度为 16、全有限值且后续不再修改）。 */
    public static Transform ofTrusted(double[] trustedMatrix) {
        return new Transform(trustedMatrix, true);
    }

    public static Transform identity() {
        return new Transform(new double[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1}, true);
    }

    public static Transform from(float[] t, float[] q) {
        return fromDouble(t[0], t[1], t[2], q[0], q[1], q[2], q[3]);
    }

    private static Transform fromDouble(double tx, double ty, double tz,
                                        double x, double y, double z, double w) {
        double n2 = x * x + y * y + z * z + w * w;
        if (n2 < 1e-24) throw new IllegalArgumentException("四元数长度为零");
        double invN = 1.0 / Math.sqrt(n2);
        x *= invN; y *= invN; z *= invN; w *= invN;
        double xx = x * x, yy = y * y, zz = z * z;
        double xy = x * y, xz = x * z, yz = y * z;
        double xw = x * w, yw = y * w, zw = z * w;
        return new Transform(new double[]{
            1.0 - 2.0 * (yy + zz), 2.0 * (xy + zw), 2.0 * (xz - yw), 0.0,
            2.0 * (xy - zw), 1.0 - 2.0 * (xx + zz), 2.0 * (yz + xw), 0.0,
            2.0 * (xz + yw), 2.0 * (yz - xw), 1.0 - 2.0 * (xx + yy), 0.0,
            tx, ty, tz, 1.0
        }, true);
    }

    public static Transform opticalFlip() {
        return new Transform(new double[]{1, 0, 0, 0, 0, -1, 0, 0, 0, 0, -1, 0, 0, 0, 0, 1}, true);
    }

    /** 沿平移线性插值并沿旋转四元数球面线性插值（SLERP），alpha ∈ [0, 1]。 */
    public static Transform interpolate(Transform a, Transform b, double alpha) {
        double t = alpha <= 0.0 ? 0.0 : (alpha >= 1.0 ? 1.0 : alpha);
        double[] am = a.m, bm = b.m;
        double tx = am[12] + (bm[12] - am[12]) * t;
        double ty = am[13] + (bm[13] - am[13]) * t;
        double tz = am[14] + (bm[14] - am[14]) * t;
        double[] qa = a.quaternion();
        double[] qb = b.quaternion();
        double ax = qa[0], ay = qa[1], az = qa[2], aw = qa[3];
        double bx = qb[0], by = qb[1], bz = qb[2], bw = qb[3];
        double dot = ax * bx + ay * by + az * bz + aw * bw;
        if (dot < 0.0) {
            dot = -dot;
            bx = -bx; by = -by; bz = -bz; bw = -bw;
        }
        double qx, qy, qz, qw;
        if (dot > 0.9995) {
            qx = ax + (bx - ax) * t;
            qy = ay + (by - ay) * t;
            qz = az + (bz - az) * t;
            qw = aw + (bw - aw) * t;
        } else {
            double theta = Math.acos(dot > 1.0 ? 1.0 : dot);
            double invSin = 1.0 / Math.sin(theta);
            double wa = Math.sin((1.0 - t) * theta) * invSin;
            double wb = Math.sin(t * theta) * invSin;
            qx = wa * ax + wb * bx;
            qy = wa * ay + wb * by;
            qz = wa * az + wb * bz;
            qw = wa * aw + wb * bw;
        }
        return fromDouble(tx, ty, tz, qx, qy, qz, qw);
    }

    /** 展开的 SE(3) 刚体矩阵乘法（底行恒为 [0,0,0,1]，36 次乘法，单次分配）。 */
    public Transform times(Transform b) {
        return new Transform(timesRaw(m, b.m), true);
    }

    /** 展开的 SE(3) 刚体矩阵乘法，直接返回新 double[16]（避免包装 Transform 对象）。 */
    public static double[] timesRaw(double[] a, double[] bm) {
        double a0 = a[0], a1 = a[1], a2 = a[2];
        double a4 = a[4], a5 = a[5], a6 = a[6];
        double a8 = a[8], a9 = a[9], a10 = a[10];

        double b0 = bm[0], b1 = bm[1], b2 = bm[2];
        double b4 = bm[4], b5 = bm[5], b6 = bm[6];
        double b8 = bm[8], b9 = bm[9], b10 = bm[10];
        double b12 = bm[12], b13 = bm[13], b14 = bm[14];

        return new double[]{
            a0 * b0 + a4 * b1 + a8 * b2,
            a1 * b0 + a5 * b1 + a9 * b2,
            a2 * b0 + a6 * b1 + a10 * b2,
            0.0,
            a0 * b4 + a4 * b5 + a8 * b6,
            a1 * b4 + a5 * b5 + a9 * b6,
            a2 * b4 + a6 * b5 + a10 * b6,
            0.0,
            a0 * b8 + a4 * b9 + a8 * b10,
            a1 * b8 + a5 * b9 + a9 * b10,
            a2 * b8 + a6 * b9 + a10 * b10,
            0.0,
            a0 * b12 + a4 * b13 + a8 * b14 + a[12],
            a1 * b12 + a5 * b13 + a9 * b14 + a[13],
            a2 * b12 + a6 * b13 + a10 * b14 + a[14],
            1.0
        };
    }

    /** 直接计算 this^-1 * b，避免中间 inverse() 对象与数组分配。 */
    public Transform inverseTimes(Transform b) {
        double[] a = m, bm = b.m;
        double a0 = a[0], a1 = a[1], a2 = a[2];
        double a4 = a[4], a5 = a[5], a6 = a[6];
        double a8 = a[8], a9 = a[9], a10 = a[10];
        double dx = bm[12] - a[12], dy = bm[13] - a[13], dz = bm[14] - a[14];

        double b0 = bm[0], b1 = bm[1], b2 = bm[2];
        double b4 = bm[4], b5 = bm[5], b6 = bm[6];
        double b8 = bm[8], b9 = bm[9], b10 = bm[10];

        return new Transform(new double[]{
            a0 * b0 + a1 * b1 + a2 * b2,
            a4 * b0 + a5 * b1 + a6 * b2,
            a8 * b0 + a9 * b1 + a10 * b2,
            0.0,
            a0 * b4 + a1 * b5 + a2 * b6,
            a4 * b4 + a5 * b5 + a6 * b6,
            a8 * b4 + a9 * b5 + a10 * b6,
            0.0,
            a0 * b8 + a1 * b9 + a2 * b10,
            a4 * b8 + a5 * b9 + a6 * b10,
            a8 * b8 + a9 * b9 + a10 * b10,
            0.0,
            a0 * dx + a1 * dy + a2 * dz,
            a4 * dx + a5 * dy + a6 * dz,
            a8 * dx + a9 * dy + a10 * dz,
            1.0
        }, true);
    }

    /** 直接计算 this * b^-1，避免中间 inverse() 对象与数组分配。 */
    public Transform timesInverse(Transform b) {
        double[] a = m, bm = b.m;
        double a0 = a[0], a1 = a[1], a2 = a[2];
        double a4 = a[4], a5 = a[5], a6 = a[6];
        double a8 = a[8], a9 = a[9], a10 = a[10];

        double b0 = bm[0], b1 = bm[1], b2 = bm[2];
        double b4 = bm[4], b5 = bm[5], b6 = bm[6];
        double b8 = bm[8], b9 = bm[9], b10 = bm[10];
        double b12 = bm[12], b13 = bm[13], b14 = bm[14];

        double r00 = a0 * b0 + a4 * b4 + a8 * b8;
        double r10 = a1 * b0 + a5 * b4 + a9 * b8;
        double r20 = a2 * b0 + a6 * b4 + a10 * b8;
        double r01 = a0 * b1 + a4 * b5 + a8 * b9;
        double r11 = a1 * b1 + a5 * b5 + a9 * b9;
        double r21 = a2 * b1 + a6 * b5 + a10 * b9;
        double r02 = a0 * b2 + a4 * b6 + a8 * b10;
        double r12 = a1 * b2 + a5 * b6 + a9 * b10;
        double r22 = a2 * b2 + a6 * b6 + a10 * b10;

        return new Transform(new double[]{
            r00, r10, r20, 0.0,
            r01, r11, r21, 0.0,
            r02, r12, r22, 0.0,
            a[12] - (r00 * b12 + r01 * b13 + r02 * b14),
            a[13] - (r10 * b12 + r11 * b13 + r12 * b14),
            a[14] - (r20 * b12 + r21 * b13 + r22 * b14),
            1.0
        }, true);
    }

    /** 展开的 SE(3) 刚体求逆（单次数组分配，零循环）。 */
    public Transform inverse() {
        double[] a = m;
        double r00 = a[0], r10 = a[1], r20 = a[2];
        double r01 = a[4], r11 = a[5], r21 = a[6];
        double r02 = a[8], r12 = a[9], r22 = a[10];
        double tx = a[12], ty = a[13], tz = a[14];
        return new Transform(new double[]{
            r00, r01, r02, 0.0,
            r10, r11, r12, 0.0,
            r20, r21, r22, 0.0,
            -(r00 * tx + r10 * ty + r20 * tz),
            -(r01 * tx + r11 * ty + r21 * tz),
            -(r02 * tx + r12 * ty + r22 * tz),
            1.0
        }, true);
    }

    public double[] point(double x, double y, double z) {
        double[] a = m;
        return new double[]{
            a[0] * x + a[4] * y + a[8] * z + a[12],
            a[1] * x + a[5] * y + a[9] * z + a[13],
            a[2] * x + a[6] * y + a[10] * z + a[14]
        };
    }

    public double distanceSquared(Transform b) {
        double dx = m[12] - b.m[12];
        double dy = m[13] - b.m[13];
        double dz = m[14] - b.m[14];
        return dx * dx + dy * dy + dz * dz;
    }

    public double distance(Transform b) {
        return Math.sqrt(distanceSquared(b));
    }

    /** 计算相对旋转矩阵 R_A^T * R_B 的迹（零分配，9 次乘法）。 */
    public double rotationTrace(Transform b) {
        double[] a = m, bm = b.m;
        return a[0] * bm[0] + a[1] * bm[1] + a[2] * bm[2]
             + a[4] * bm[4] + a[5] * bm[5] + a[6] * bm[6]
             + a[8] * bm[8] + a[9] * bm[9] + a[10] * bm[10];
    }

    public double rotationDegrees(Transform b) {
        double cosTheta = (rotationTrace(b) - 1.0) * 0.5;
        if (cosTheta >= 1.0) return 0.0;
        if (cosTheta <= -1.0) return 180.0;
        return Math.toDegrees(Math.acos(cosTheta));
    }

    /** 零 acos / 零分配的旋转角门限判断（等价于 rotationDegrees(b) < maxDegrees）。 */
    public boolean isRotationLessThanDegrees(Transform b, double maxDegrees) {
        double cosThresh = Math.cos(Math.toRadians(maxDegrees));
        return (rotationTrace(b) - 1.0) * 0.5 > cosThresh;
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
     * 直接计算 R^T * (p - t)，零逆矩阵与中间对象分配。返回 null 表示位于相机后方。
     */
    public static float[] project(Transform mapFromCamera, double[] mapPoint,
                                  double fx, double fy, double cx, double cy) {
        double[] a = mapFromCamera.m;
        double dx = mapPoint[0] - a[12];
        double dy = mapPoint[1] - a[13];
        double dz = mapPoint[2] - a[14];
        double oz = -(a[8] * dx + a[9] * dy + a[10] * dz);
        if (oz <= 1e-6) return null;
        double ox = a[0] * dx + a[1] * dy + a[2] * dz;
        double oy = -(a[4] * dx + a[5] * dy + a[6] * dz);
        double invZ = 1.0 / oz;
        return new float[]{(float) (fx * ox * invZ + cx), (float) (fy * oy * invZ + cy)};
    }

    /**
     * 计算地图点在相机坐标系下的相对方向并结合 OpenGL 4x4 投影矩阵返回屏幕像素坐标。
     * 直接计算 R^T * (p - t)，零逆矩阵分配。若位于相机后方则返回 null。
     */
    public static float[] projectToScreen(Transform mapFromCamera, double[] mapPoint,
                                          float[] projectionMatrix, int viewWidth, int viewHeight) {
        float[] out = new float[2];
        return projectToScreen(mapFromCamera.m, mapPoint[0], mapPoint[1], mapPoint[2],
                projectionMatrix, viewWidth, viewHeight, out) ? out : null;
    }

    /** 零分配屏幕投影重载（供 60fps AR 叠加层直接复用缓冲区）。 */
    public static boolean projectToScreen(double[] camMatrix, double px, double py, double pz,
                                          float[] projectionMatrix, int viewWidth, int viewHeight,
                                          float[] outXY) {
        if (projectionMatrix == null || projectionMatrix.length != 16 || viewWidth <= 0 || viewHeight <= 0) {
            return false;
        }
        double dx = px - camMatrix[12];
        double dy = py - camMatrix[13];
        double dz = pz - camMatrix[14];
        double z = camMatrix[8] * dx + camMatrix[9] * dy + camMatrix[10] * dz;
        if (z >= -1e-4) return false;
        double x = camMatrix[0] * dx + camMatrix[1] * dy + camMatrix[2] * dz;
        double y = camMatrix[4] * dx + camMatrix[5] * dy + camMatrix[6] * dz;

        double clipW = projectionMatrix[3] * x + projectionMatrix[7] * y + projectionMatrix[11] * z + projectionMatrix[15];
        if (clipW < 1e-6) return false;
        double invW = 1.0 / clipW;
        double ndcX = (projectionMatrix[0] * x + projectionMatrix[4] * y + projectionMatrix[8] * z + projectionMatrix[12]) * invW;
        double ndcY = (projectionMatrix[1] * x + projectionMatrix[5] * y + projectionMatrix[9] * z + projectionMatrix[13]) * invW;
        outXY[0] = (float) ((ndcX * 0.5 + 0.5) * viewWidth);
        outXY[1] = (float) ((0.5 - ndcY * 0.5) * viewHeight);
        return true;
    }

    /**
     * 计算从相机看向地图点的水平偏航角（弧度，0 为正前方，正向右，负向左）与俯仰角（弧度）。
     */
    public static double[] cameraBearingRadians(Transform mapFromCamera, double[] mapPoint) {
        double[] out = new double[2];
        cameraBearingRadians(mapFromCamera.m, mapPoint[0], mapPoint[1], mapPoint[2], out);
        return out;
    }

    /** 零分配方位角计算重载。 */
    public static void cameraBearingRadians(double[] camMatrix, double px, double py, double pz, double[] outYawPitch) {
        double dx = px - camMatrix[12];
        double dy = py - camMatrix[13];
        double dz = pz - camMatrix[14];
        double cx = camMatrix[0] * dx + camMatrix[1] * dy + camMatrix[2] * dz;
        double cy = camMatrix[4] * dx + camMatrix[5] * dy + camMatrix[6] * dz;
        double forward = -(camMatrix[8] * dx + camMatrix[9] * dy + camMatrix[10] * dz);
        outYawPitch[0] = Math.atan2(cx, forward);
        double horiz = Math.sqrt(cx * cx + forward * forward);
        outYawPitch[1] = Math.atan2(cy, horiz < 1e-6 ? 1e-6 : horiz);
    }

    @Override public String toString() { return Arrays.toString(m); }
}
