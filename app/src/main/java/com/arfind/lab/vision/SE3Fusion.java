package com.arfind.lab.vision;

import com.arfind.lab.spatial.Transform;
import java.util.List;

/**
 * 李群 SE(3) 切空间工具与多候选位姿信息融合：
 * - log/exp 与 logRelativeInto 采用向量叉积恒等式直接求值，消除中间 Transform 与 3x3 矩阵分配；
 * - 6x6 协方差求逆与马氏距离内置无分支对角检测快速路径（6 次标量运算，零中间分配）与扁平 1D 稠密消元回退；
 * - 融合门控先判物理粗门限再算李代数与马氏距离，离群候选纳秒级过滤。
 */
public final class SE3Fusion {
    private static final double COARSE_TRANS_SQ = 0.15 * 0.15;
    private static final double COARSE_ROT_COS = Math.cos(Math.toRadians(8.0));
    private static final ThreadLocal<double[]> DENSE_SCRATCH = ThreadLocal.withInitial(() -> new double[72]);

    private SE3Fusion() {}

    public record CandidatePose(Transform pose, double[] covariance6x6, int inliers) {}

    public record FusionResult(Transform pose, double[] covariance6x6, int contributingCount, double maxInnovation) {}

    public static double[] log(Transform transform) {
        double[] out = new double[6];
        logInto(transform, out);
        return out;
    }

    /** 零分配 SE(3) 对数映射，结果写入 out[0..5]。 */
    public static void logInto(Transform transform, double[] out) {
        double[] m = transform.m;
        double r00 = m[0], r10 = m[1], r20 = m[2];
        double r01 = m[4], r11 = m[5], r21 = m[6];
        double r02 = m[8], r12 = m[9], r22 = m[10];
        double tx = m[12], ty = m[13], tz = m[14];

        double cosTheta = (r00 + r11 + r22 - 1.0) * 0.5;
        if (cosTheta > 1.0) cosTheta = 1.0;
        else if (cosTheta < -1.0) cosTheta = -1.0;

        if (cosTheta > 0.999999999999995) {
            out[0] = tx;
            out[1] = ty;
            out[2] = tz;
            out[3] = 0.5 * (r21 - r12);
            out[4] = 0.5 * (r02 - r20);
            out[5] = 0.5 * (r10 - r01);
            return;
        }

        double theta = Math.acos(cosTheta);
        double sinTheta = Math.sin(theta);
        double alpha = theta / (2.0 * sinTheta);
        double phiX = alpha * (r21 - r12);
        double phiY = alpha * (r02 - r20);
        double phiZ = alpha * (r10 - r01);

        double theta2 = theta * theta;
        double coef = theta < 1e-4
                ? (1.0 / 12.0 + theta2 / 720.0)
                : (1.0 - (theta * sinTheta) / (2.0 * (1.0 - cosTheta))) / theta2;

        double c1x = phiY * tz - phiZ * ty;
        double c1y = phiZ * tx - phiX * tz;
        double c1z = phiX * ty - phiY * tx;

        double c2x = phiY * c1z - phiZ * c1y;
        double c2y = phiZ * c1x - phiX * c1z;
        double c2z = phiX * c1y - phiY * c1x;

        out[0] = tx - 0.5 * c1x + coef * c2x;
        out[1] = ty - 0.5 * c1y + coef * c2y;
        out[2] = tz - 0.5 * c1z + coef * c2z;
        out[3] = phiX;
        out[4] = phiY;
        out[5] = phiZ;
    }

    /** 零分配相对变换 SE(3) 对数映射：直接计算 log(a^-1 * b) 写入 out[0..5]，不分配中间 Transform。 */
    public static void logRelativeInto(Transform a, Transform b, double[] out) {
        double[] am = a.m, bm = b.m;
        double a0 = am[0], a1 = am[1], a2 = am[2];
        double a4 = am[4], a5 = am[5], a6 = am[6];
        double a8 = am[8], a9 = am[9], a10 = am[10];
        double dx = bm[12] - am[12], dy = bm[13] - am[13], dz = bm[14] - am[14];

        double b0 = bm[0], b1 = bm[1], b2 = bm[2];
        double b4 = bm[4], b5 = bm[5], b6 = bm[6];
        double b8 = bm[8], b9 = bm[9], b10 = bm[10];

        double r00 = a0 * b0 + a1 * b1 + a2 * b2;
        double r10 = a4 * b0 + a5 * b1 + a6 * b2;
        double r20 = a8 * b0 + a9 * b1 + a10 * b2;
        double r01 = a0 * b4 + a1 * b5 + a2 * b6;
        double r11 = a4 * b4 + a5 * b5 + a6 * b6;
        double r21 = a8 * b4 + a9 * b5 + a10 * b6;
        double r02 = a0 * b8 + a1 * b9 + a2 * b10;
        double r12 = a4 * b8 + a5 * b9 + a6 * b10;
        double r22 = a8 * b8 + a9 * b9 + a10 * b10;
        double tx = a0 * dx + a1 * dy + a2 * dz;
        double ty = a4 * dx + a5 * dy + a6 * dz;
        double tz = a8 * dx + a9 * dy + a10 * dz;

        double cosTheta = (r00 + r11 + r22 - 1.0) * 0.5;
        if (cosTheta > 1.0) cosTheta = 1.0;
        else if (cosTheta < -1.0) cosTheta = -1.0;

        if (cosTheta > 0.999999999999995) {
            out[0] = tx;
            out[1] = ty;
            out[2] = tz;
            out[3] = 0.5 * (r21 - r12);
            out[4] = 0.5 * (r02 - r20);
            out[5] = 0.5 * (r10 - r01);
            return;
        }

        double theta = Math.acos(cosTheta);
        double sinTheta = Math.sin(theta);
        double alpha = theta / (2.0 * sinTheta);
        double phiX = alpha * (r21 - r12);
        double phiY = alpha * (r02 - r20);
        double phiZ = alpha * (r10 - r01);

        double theta2 = theta * theta;
        double coef = theta < 1e-4
                ? (1.0 / 12.0 + theta2 / 720.0)
                : (1.0 - (theta * sinTheta) / (2.0 * (1.0 - cosTheta))) / theta2;

        double c1x = phiY * tz - phiZ * ty;
        double c1y = phiZ * tx - phiX * tz;
        double c1z = phiX * ty - phiY * tx;

        double c2x = phiY * c1z - phiZ * c1y;
        double c2y = phiZ * c1x - phiX * c1z;
        double c2z = phiX * c1y - phiY * c1x;

        out[0] = tx - 0.5 * c1x + coef * c2x;
        out[1] = ty - 0.5 * c1y + coef * c2y;
        out[2] = tz - 0.5 * c1z + coef * c2z;
        out[3] = phiX;
        out[4] = phiY;
        out[5] = phiZ;
    }

    public static Transform exp(double[] xi) {
        if (xi == null || xi.length != 6) {
            throw new IllegalArgumentException("xi 必须为 6 维切向量");
        }
        return expScalar(xi[0], xi[1], xi[2], xi[3], xi[4], xi[5]);
    }

    public static Transform expScalar(double rhoX, double rhoY, double rhoZ,
                                      double phiX, double phiY, double phiZ) {
        double theta2 = phiX * phiX + phiY * phiY + phiZ * phiZ;
        if (theta2 < 1e-14) {
            return Transform.ofTrusted(new double[]{
                1.0,   phiZ, -phiY, 0.0,
                -phiZ, 1.0,   phiX, 0.0,
                phiY, -phiX,  1.0,  0.0,
                rhoX,  rhoY,  rhoZ, 1.0
            });
        }

        double theta = Math.sqrt(theta2);
        double sinTheta = Math.sin(theta);
        double cosTheta = Math.cos(theta);
        double c1 = sinTheta / theta;
        double c2 = (1.0 - cosTheta) / theta2;
        double c3 = (theta - sinTheta) / (theta2 * theta);

        double px2 = phiX * phiX, py2 = phiY * phiY, pz2 = phiZ * phiZ;
        double pxy = phiX * phiY, pxz = phiX * phiZ, pyz = phiY * phiZ;

        double r00 = 1.0 - c2 * (py2 + pz2);
        double r01 = -c1 * phiZ + c2 * pxy;
        double r02 = c1 * phiY + c2 * pxz;

        double r10 = c1 * phiZ + c2 * pxy;
        double r11 = 1.0 - c2 * (px2 + pz2);
        double r12 = -c1 * phiX + c2 * pyz;

        double r20 = -c1 * phiY + c2 * pxz;
        double r21 = c1 * phiX + c2 * pyz;
        double r22 = 1.0 - c2 * (px2 + py2);

        double c1x = phiY * rhoZ - phiZ * rhoY;
        double c1y = phiZ * rhoX - phiX * rhoZ;
        double c1z = phiX * rhoY - phiY * rhoX;

        double c2x = phiY * c1z - phiZ * c1y;
        double c2y = phiZ * c1x - phiX * c1z;
        double c2z = phiX * c1y - phiY * c1x;

        return Transform.ofTrusted(new double[]{
            r00, r10, r20, 0.0,
            r01, r11, r21, 0.0,
            r02, r12, r22, 0.0,
            rhoX + c2 * c1x + c3 * c2x,
            rhoY + c2 * c1y + c3 * c2y,
            rhoZ + c2 * c1z + c3 * c2z,
            1.0
        });
    }

    /** 无分支快速检测 6x6 矩阵是否为对角阵（按行累加非对角绝对值，单次比较）。 */
    public static boolean isDiagonal6x6(double[] m) {
        double off = Math.abs(m[1]) + Math.abs(m[2]) + Math.abs(m[3]) + Math.abs(m[4]) + Math.abs(m[5])
                   + Math.abs(m[6]) + Math.abs(m[8]) + Math.abs(m[9]) + Math.abs(m[10]) + Math.abs(m[11])
                   + Math.abs(m[12]) + Math.abs(m[13]) + Math.abs(m[15]) + Math.abs(m[16]) + Math.abs(m[17])
                   + Math.abs(m[18]) + Math.abs(m[19]) + Math.abs(m[20]) + Math.abs(m[22]) + Math.abs(m[23])
                   + Math.abs(m[24]) + Math.abs(m[25]) + Math.abs(m[26]) + Math.abs(m[27]) + Math.abs(m[29])
                   + Math.abs(m[30]) + Math.abs(m[31]) + Math.abs(m[32]) + Math.abs(m[33]) + Math.abs(m[34]);
        return off == 0.0;
    }

    private static double safePivot(double v) {
        if (Math.abs(v) < 1e-12) return v < 0.0 ? -1e-10 : 1e-10;
        return v;
    }

    public static double[] invert6x6(double[] mat) {
        if (mat == null || mat.length != 36) {
            throw new IllegalArgumentException("矩阵维度必须为 6x6");
        }
        double[] inv = new double[36];
        if (isDiagonal6x6(mat)) {
            inv[0] = 1.0 / safePivot(mat[0]);
            inv[7] = 1.0 / safePivot(mat[7]);
            inv[14] = 1.0 / safePivot(mat[14]);
            inv[21] = 1.0 / safePivot(mat[21]);
            inv[28] = 1.0 / safePivot(mat[28]);
            inv[35] = 1.0 / safePivot(mat[35]);
            return inv;
        }
        invertDense6x6Into(mat, inv);
        return inv;
    }

    private static void invertDense6x6Into(double[] mat, double[] inv) {
        double[] a = DENSE_SCRATCH.get();
        for (int i = 0; i < 6; i++) {
            int srcOff = i * 6;
            int dstOff = i * 12;
            a[dstOff]     = mat[srcOff];
            a[dstOff + 1] = mat[srcOff + 1];
            a[dstOff + 2] = mat[srcOff + 2];
            a[dstOff + 3] = mat[srcOff + 3];
            a[dstOff + 4] = mat[srcOff + 4];
            a[dstOff + 5] = mat[srcOff + 5];
            a[dstOff + 6] = 0.0;
            a[dstOff + 7] = 0.0;
            a[dstOff + 8] = 0.0;
            a[dstOff + 9] = 0.0;
            a[dstOff + 10] = 0.0;
            a[dstOff + 11] = 0.0;
            a[dstOff + 6 + i] = 1.0;
        }

        for (int i = 0; i < 6; i++) {
            int rowI = i * 12;
            int maxRow = i;
            double maxVal = Math.abs(a[rowI + i]);
            for (int r = i + 1; r < 6; r++) {
                double val = Math.abs(a[r * 12 + i]);
                if (val > maxVal) {
                    maxVal = val;
                    maxRow = r;
                }
            }
            if (maxRow != i) {
                int rowM = maxRow * 12;
                for (int j = i; j < 12; j++) {
                    double tmp = a[rowI + j];
                    a[rowI + j] = a[rowM + j];
                    a[rowM + j] = tmp;
                }
            }

            double pivot = safePivot(a[rowI + i]);
            a[rowI + i] = pivot;
            double invPivot = 1.0 / pivot;
            for (int j = i; j < 12; j++) {
                a[rowI + j] *= invPivot;
            }

            for (int r = 0; r < 6; r++) {
                if (r != i) {
                    int rowR = r * 12;
                    double factor = a[rowR + i];
                    if (Math.abs(factor) > 1e-18) {
                        for (int j = i + 1; j < 12; j++) {
                            a[rowR + j] -= factor * a[rowI + j];
                        }
                        a[rowR + i] = 0.0;
                    }
                }
            }
        }

        for (int i = 0; i < 6; i++) {
            int srcOff = i * 12 + 6;
            int dstOff = i * 6;
            inv[dstOff]     = a[srcOff];
            inv[dstOff + 1] = a[srcOff + 1];
            inv[dstOff + 2] = a[srcOff + 2];
            inv[dstOff + 3] = a[srcOff + 3];
            inv[dstOff + 4] = a[srcOff + 4];
            inv[dstOff + 5] = a[srcOff + 5];
        }
    }

    /** 快速计算 xi^T * (covA + covB)^-1 * xi（双对角协方差走 6 次除法零分配路径）。 */
    public static double mahalanobisDistSqSum(double[] xi, double[] covA, double[] covB) {
        if (isDiagonal6x6(covA) && isDiagonal6x6(covB)) {
            return xi[0] * xi[0] / safePivot(covA[0] + covB[0])
                 + xi[1] * xi[1] / safePivot(covA[7] + covB[7])
                 + xi[2] * xi[2] / safePivot(covA[14] + covB[14])
                 + xi[3] * xi[3] / safePivot(covA[21] + covB[21])
                 + xi[4] * xi[4] / safePivot(covA[28] + covB[28])
                 + xi[5] * xi[5] / safePivot(covA[35] + covB[35]);
        }
        double[] covSum = add6x6(covA, covB);
        double[] invCovSum = invert6x6(covSum);
        return mahalanobisDistSq(xi, invCovSum);
    }

    /** 单步双位姿信息矩阵融合（供 AbsolutePoseService 使用，零中间 Transform 分配）。 */
    public static FusionResult fusePair(Transform poseA, double[] covA,
                                        Transform poseB, double[] covB,
                                        double mahalanobisThreshold) {
        if (poseA.distanceSquared(poseB) >= COARSE_TRANS_SQ) return null;
        if ((poseA.rotationTrace(poseB) - 1.0) * 0.5 <= COARSE_ROT_COS) return null;

        double[] xi = new double[6];
        logRelativeInto(poseA, poseB, xi);
        boolean bothDiag = isDiagonal6x6(covA) && isDiagonal6x6(covB);
        double d2 = bothDiag
                ? (xi[0] * xi[0] / safePivot(covA[0] + covB[0])
                 + xi[1] * xi[1] / safePivot(covA[7] + covB[7])
                 + xi[2] * xi[2] / safePivot(covA[14] + covB[14])
                 + xi[3] * xi[3] / safePivot(covA[21] + covB[21])
                 + xi[4] * xi[4] / safePivot(covA[28] + covB[28])
                 + xi[5] * xi[5] / safePivot(covA[35] + covB[35]))
                : mahalanobisDistSq(xi, invert6x6(add6x6(covA, covB)));
        if (d2 > mahalanobisThreshold) return null;

        if (bothDiag) {
            double[] sigmaFused = new double[36];
            double f0 = fuseDiagAxis(covA[0], covB[0], xi[0], sigmaFused, 0);
            double f1 = fuseDiagAxis(covA[7], covB[7], xi[1], sigmaFused, 7);
            double f2 = fuseDiagAxis(covA[14], covB[14], xi[2], sigmaFused, 14);
            double f3 = fuseDiagAxis(covA[21], covB[21], xi[3], sigmaFused, 21);
            double f4 = fuseDiagAxis(covA[28], covB[28], xi[4], sigmaFused, 28);
            double f5 = fuseDiagAxis(covA[35], covB[35], xi[5], sigmaFused, 35);
            Transform fusedPose = poseA.times(expScalar(f0, f1, f2, f3, f4, f5));
            return new FusionResult(fusedPose, sigmaFused, 2, norm6(xi));
        }

        double[] lamA = invert6x6(covA);
        double[] lamB = invert6x6(covB);
        add6x6InPlace(lamA, lamB);
        double[] eta = matVec6(lamB, xi);
        double[] sigmaFused = invert6x6(lamA);
        double[] xiFused = matVec6(sigmaFused, eta);
        Transform fusedPose = poseA.times(expScalar(
                xiFused[0], xiFused[1], xiFused[2], xiFused[3], xiFused[4], xiFused[5]));
        return new FusionResult(fusedPose, sigmaFused, 2, norm6(xi));
    }

    private static double fuseDiagAxis(double varA, double varB, double xi, double[] sigmaOut, int diagIdx) {
        double lamA = 1.0 / safePivot(varA);
        double lamB = 1.0 / safePivot(varB);
        double varFused = 1.0 / safePivot(lamA + lamB);
        sigmaOut[diagIdx] = varFused;
        return varFused * lamB * xi;
    }

    /**
     * 多候选位姿马氏距离门控与切空间信息矩阵融合（全标量对角快速路径，零中间 Transform/ArrayList 分配）。
     */
    public static FusionResult fuse(List<CandidatePose> candidates, double mahalanobisThreshold) {
        if (candidates == null || candidates.isEmpty()) return null;
        int total = candidates.size();
        CandidatePose best = candidates.get(0);
        if (total == 1) {
            return new FusionResult(best.pose, best.covariance6x6.clone(), 1, 0.0);
        }

        Transform ref = best.pose;
        double[] bestCov = best.covariance6x6;
        if (!isDiagonal6x6(bestCov)) {
            return fuseDenseFallback(candidates, mahalanobisThreshold);
        }

        double l0 = 1.0 / safePivot(bestCov[0]);
        double l1 = 1.0 / safePivot(bestCov[7]);
        double l2 = 1.0 / safePivot(bestCov[14]);
        double l3 = 1.0 / safePivot(bestCov[21]);
        double l4 = 1.0 / safePivot(bestCov[28]);
        double l5 = 1.0 / safePivot(bestCov[35]);
        double e0 = 0.0, e1 = 0.0, e2 = 0.0, e3 = 0.0, e4 = 0.0, e5 = 0.0;

        int acceptedCount = 1;
        double maxInnovation = 0.0;
        double[] xi = new double[6];

        for (int i = 1; i < total; i++) {
            CandidatePose cand = candidates.get(i);
            if (ref.distanceSquared(cand.pose) >= COARSE_TRANS_SQ) continue;
            if ((ref.rotationTrace(cand.pose) - 1.0) * 0.5 <= COARSE_ROT_COS) continue;

            double[] cc = cand.covariance6x6;
            if (!isDiagonal6x6(cc)) {
                return fuseDenseFallback(candidates, mahalanobisThreshold);
            }

            logRelativeInto(ref, cand.pose, xi);
            double x0 = xi[0], x1 = xi[1], x2 = xi[2], x3 = xi[3], x4 = xi[4], x5 = xi[5];
            double d2 = x0 * x0 / safePivot(bestCov[0] + cc[0])
                      + x1 * x1 / safePivot(bestCov[7] + cc[7])
                      + x2 * x2 / safePivot(bestCov[14] + cc[14])
                      + x3 * x3 / safePivot(bestCov[21] + cc[21])
                      + x4 * x4 / safePivot(bestCov[28] + cc[28])
                      + x5 * x5 / safePivot(bestCov[35] + cc[35]);

            if (d2 <= mahalanobisThreshold) {
                double norm = Math.sqrt(x0 * x0 + x1 * x1 + x2 * x2 + x3 * x3 + x4 * x4 + x5 * x5);
                if (norm > maxInnovation) maxInnovation = norm;

                double w0 = 1.0 / safePivot(cc[0]); l0 += w0; e0 += w0 * x0;
                double w1 = 1.0 / safePivot(cc[7]); l1 += w1; e1 += w1 * x1;
                double w2 = 1.0 / safePivot(cc[14]); l2 += w2; e2 += w2 * x2;
                double w3 = 1.0 / safePivot(cc[21]); l3 += w3; e3 += w3 * x3;
                double w4 = 1.0 / safePivot(cc[28]); l4 += w4; e4 += w4 * x4;
                double w5 = 1.0 / safePivot(cc[35]); l5 += w5; e5 += w5 * x5;
                acceptedCount++;
            }
        }

        if (acceptedCount == 1) {
            return new FusionResult(best.pose, bestCov.clone(), 1, 0.0);
        }

        double[] sigmaFused = new double[36];
        double v0 = 1.0 / safePivot(l0); sigmaFused[0] = v0;
        double v1 = 1.0 / safePivot(l1); sigmaFused[7] = v1;
        double v2 = 1.0 / safePivot(l2); sigmaFused[14] = v2;
        double v3 = 1.0 / safePivot(l3); sigmaFused[21] = v3;
        double v4 = 1.0 / safePivot(l4); sigmaFused[28] = v4;
        double v5 = 1.0 / safePivot(l5); sigmaFused[35] = v5;

        Transform poseFused = ref.times(expScalar(v0 * e0, v1 * e1, v2 * e2, v3 * e3, v4 * e4, v5 * e5));
        return new FusionResult(poseFused, sigmaFused, acceptedCount, maxInnovation);
    }

    private static FusionResult fuseDenseFallback(List<CandidatePose> candidates, double mahalanobisThreshold) {
        CandidatePose best = candidates.get(0);
        Transform ref = best.pose;
        double[] lambdaTotal = invert6x6(best.covariance6x6);
        double[] etaTotal = new double[6];
        int acceptedCount = 1;
        double maxInnovation = 0.0;
        double[] xi = new double[6];

        for (int i = 1, total = candidates.size(); i < total; i++) {
            CandidatePose cand = candidates.get(i);
            if (ref.distanceSquared(cand.pose) >= COARSE_TRANS_SQ) continue;
            if ((ref.rotationTrace(cand.pose) - 1.0) * 0.5 <= COARSE_ROT_COS) continue;
            logRelativeInto(ref, cand.pose, xi);
            if (mahalanobisDistSqSum(xi, best.covariance6x6, cand.covariance6x6) <= mahalanobisThreshold) {
                double[] lambda = invert6x6(cand.covariance6x6);
                add6x6InPlace(lambdaTotal, lambda);
                for (int r = 0; r < 6; r++) {
                    int row = r * 6;
                    etaTotal[r] += lambda[row] * xi[0] + lambda[row + 1] * xi[1] + lambda[row + 2] * xi[2]
                            + lambda[row + 3] * xi[3] + lambda[row + 4] * xi[4] + lambda[row + 5] * xi[5];
                }
                double norm = norm6(xi);
                if (norm > maxInnovation) maxInnovation = norm;
                acceptedCount++;
            }
        }
        if (acceptedCount == 1) {
            return new FusionResult(best.pose, best.covariance6x6.clone(), 1, 0.0);
        }
        double[] sigmaFused = invert6x6(lambdaTotal);
        double[] xiFused = matVec6(sigmaFused, etaTotal);
        Transform poseFused = ref.times(expScalar(
                xiFused[0], xiFused[1], xiFused[2], xiFused[3], xiFused[4], xiFused[5]));
        return new FusionResult(poseFused, sigmaFused, acceptedCount, maxInnovation);
    }

    public static double[] add6x6(double[] a, double[] b) {
        double[] out = new double[36];
        for (int i = 0; i < 36; i++) out[i] = a[i] + b[i];
        return out;
    }

    public static void add6x6InPlace(double[] target, double[] b) {
        for (int i = 0; i < 36; i++) target[i] += b[i];
    }

    public static double[] matVec6(double[] m, double[] v) {
        double[] out = new double[6];
        for (int r = 0; r < 6; r++) {
            int row = r * 6;
            out[r] = m[row] * v[0] + m[row + 1] * v[1] + m[row + 2] * v[2]
                   + m[row + 3] * v[3] + m[row + 4] * v[4] + m[row + 5] * v[5];
        }
        return out;
    }

    public static double mahalanobisDistSq(double[] v, double[] invCov) {
        double sum = 0.0;
        for (int r = 0; r < 6; r++) {
            int row = r * 6;
            double rowSum = invCov[row] * v[0] + invCov[row + 1] * v[1] + invCov[row + 2] * v[2]
                          + invCov[row + 3] * v[3] + invCov[row + 4] * v[4] + invCov[row + 5] * v[5];
            sum += v[r] * rowSum;
        }
        return sum;
    }

    public static double norm6(double[] v) {
        return Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]
                + v[3] * v[3] + v[4] * v[4] + v[5] * v[5]);
    }
}
