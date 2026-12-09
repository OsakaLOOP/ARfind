package com.arfind.lab.vision;

import com.arfind.lab.spatial.Transform;
import java.util.ArrayList;
import java.util.List;

/**
 * 李群 SE(3) 切空间工具与多候选位姿信息融合。
 */
public final class SE3Fusion {
    private SE3Fusion() {}

    public record CandidatePose(Transform pose, double[] covariance6x6, int inliers) {}

    public record FusionResult(Transform pose, double[] covariance6x6, int contributingCount, double maxInnovation) {}

    /**
     * 将刚体变换映射到切空间李代数向量 xi = [rho, phi] (平移 3 + 旋转向量 3)。
     */
    public static double[] log(Transform transform) {
        double[] m = transform.m;
        // 提取旋转矩阵 R (列优先: m[c*4+r])
        double r00 = m[0], r10 = m[1], r20 = m[2];
        double r01 = m[4], r11 = m[5], r21 = m[6];
        double r02 = m[8], r12 = m[9], r22 = m[10];
        double tx = m[12], ty = m[13], tz = m[14];

        double trace = r00 + r11 + r22;
        double cosTheta = Math.max(-1.0, Math.min(1.0, (trace - 1.0) * 0.5));
        double theta = Math.acos(cosTheta);

        double phiX, phiY, phiZ;
        double[] vInv = new double[9];

        if (theta < 1e-7) {
            phiX = 0.5 * (r21 - r12);
            phiY = 0.5 * (r02 - r20);
            phiZ = 0.5 * (r10 - r01);
            vInv[0] = 1.0; vInv[4] = 1.0; vInv[8] = 1.0;
        } else {
            double alpha = theta / (2.0 * Math.sin(theta));
            phiX = alpha * (r21 - r12);
            phiY = alpha * (r02 - r20);
            phiZ = alpha * (r10 - r01);

            // 计算 K = [phi]x
            double[] k = new double[]{
                0.0, -phiZ, phiY,
                phiZ, 0.0, -phiX,
                -phiY, phiX, 0.0
            };
            double[] k2 = matMul3x3(k, k);

            // V^-1 = I - 0.5*K + (1/theta^2)*(1 - theta*sin(theta)/(2*(1 - cos(theta))))*K^2
            double sinTheta = Math.sin(theta);
            double coef = (1.0 - (theta * sinTheta) / (2.0 * (1.0 - cosTheta))) / (theta * theta);

            for (int i = 0; i < 9; i++) {
                vInv[i] = -0.5 * k[i] + coef * k2[i];
            }
            vInv[0] += 1.0; vInv[4] += 1.0; vInv[8] += 1.0;
        }

        // rho = V^-1 * t
        double rhoX = vInv[0] * tx + vInv[1] * ty + vInv[2] * tz;
        double rhoY = vInv[3] * tx + vInv[4] * ty + vInv[5] * tz;
        double rhoZ = vInv[6] * tx + vInv[7] * ty + vInv[8] * tz;

        return new double[]{rhoX, rhoY, rhoZ, phiX, phiY, phiZ};
    }

    /**
     * 将切空间李代数向量 xi = [rho, phi] 指数映射回刚体变换 Transform。
     */
    public static Transform exp(double[] xi) {
        if (xi == null || xi.length != 6) {
            throw new IllegalArgumentException("xi 必须为 6 维切向量");
        }
        double rhoX = xi[0], rhoY = xi[1], rhoZ = xi[2];
        double phiX = xi[3], phiY = xi[4], phiZ = xi[5];

        double theta = Math.sqrt(phiX * phiX + phiY * phiY + phiZ * phiZ);
        double[] r = new double[9];
        double tx, ty, tz;

        if (theta < 1e-7) {
            // R = I + [phi]x
            r[0] = 1.0;  r[1] = -phiZ; r[2] = phiY;
            r[3] = phiZ; r[4] = 1.0;   r[5] = -phiX;
            r[6] = -phiY; r[7] = phiX; r[8] = 1.0;
            tx = rhoX; ty = rhoY; tz = rhoZ;
        } else {
            double[] k = new double[]{
                0.0, -phiZ, phiY,
                phiZ, 0.0, -phiX,
                -phiY, phiX, 0.0
            };
            double[] k2 = matMul3x3(k, k);

            double sinTheta = Math.sin(theta);
            double cosTheta = Math.cos(theta);
            double c1 = sinTheta / theta;
            double c2 = (1.0 - cosTheta) / (theta * theta);

            // R = I + c1*K + c2*K^2
            for (int i = 0; i < 9; i++) {
                r[i] = c1 * k[i] + c2 * k2[i];
            }
            r[0] += 1.0; r[4] += 1.0; r[8] += 1.0;

            // V = I + c2*K + ((theta - sin(theta)) / theta^3)*K^2
            double c3 = (theta - sinTheta) / (theta * theta * theta);
            double[] v = new double[9];
            for (int i = 0; i < 9; i++) {
                v[i] = c2 * k[i] + c3 * k2[i];
            }
            v[0] += 1.0; v[4] += 1.0; v[8] += 1.0;

            // t = V * rho
            tx = v[0] * rhoX + v[1] * rhoY + v[2] * rhoZ;
            ty = v[3] * rhoX + v[4] * rhoY + v[5] * rhoZ;
            tz = v[6] * rhoX + v[7] * rhoY + v[8] * rhoZ;
        }

        // 列优先 4x4
        double[] m = new double[]{
            r[0], r[3], r[6], 0.0,
            r[1], r[4], r[7], 0.0,
            r[2], r[5], r[8], 0.0,
            tx,   ty,   tz,   1.0
        };
        return new Transform(m);
    }

    /**
     * 6x6 矩阵求逆 (Gauss-Jordan 全主元或列主元消元，含数值正则化防奇异)。
     */
    public static double[] invert6x6(double[] mat) {
        if (mat == null || mat.length != 36) {
            throw new IllegalArgumentException("矩阵维度必须为 6x6");
        }
        int n = 6;
        double[][] a = new double[n][2 * n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                a[i][j] = mat[i * n + j];
            }
            a[i][i + n] = 1.0;
        }

        for (int i = 0; i < n; i++) {
            // 主元选择
            int maxRow = i;
            double maxVal = Math.abs(a[i][i]);
            for (int r = i + 1; r < n; r++) {
                double val = Math.abs(a[r][i]);
                if (val > maxVal) {
                    maxVal = val;
                    maxRow = r;
                }
            }
            if (maxRow != i) {
                double[] tmp = a[i];
                a[i] = a[maxRow];
                a[maxRow] = tmp;
            }

            double pivot = a[i][i];
            if (Math.abs(pivot) < 1e-12) {
                pivot = pivot < 0 ? -1e-10 : 1e-10;
                a[i][i] = pivot;
            }

            double invPivot = 1.0 / pivot;
            for (int j = 0; j < 2 * n; j++) {
                a[i][j] *= invPivot;
            }

            for (int r = 0; r < n; r++) {
                if (r != i) {
                    double factor = a[r][i];
                    if (Math.abs(factor) > 1e-18) {
                        for (int j = i; j < 2 * n; j++) {
                            a[r][j] -= factor * a[i][j];
                        }
                    }
                }
            }
        }

        double[] inv = new double[36];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                inv[i * n + j] = a[i][j + n];
            }
        }
        return inv;
    }

    /**
     * 多候选位姿马氏距离门控与切空间信息矩阵融合。
     *
     * @param candidates 候选列表 (已按质量从优到劣排序)
     * @param mahalanobisThreshold 门限 (建议 9.49 ~ 12.59)
     */
    public static FusionResult fuse(List<CandidatePose> candidates, double mahalanobisThreshold) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        if (candidates.size() == 1) {
            CandidatePose c = candidates.get(0);
            return new FusionResult(c.pose, c.covariance6x6.clone(), 1, 0.0);
        }

        CandidatePose best = candidates.get(0);
        Transform ref = best.pose;
        Transform refInv = ref.inverse();

        List<CandidatePose> accepted = new ArrayList<>();
        List<double[]> acceptedXi = new ArrayList<>();
        accepted.add(best);
        acceptedXi.add(new double[6]); // 最佳候选相对自身李代数为 0

        double maxInnovation = 0.0;

        for (int i = 1; i < candidates.size(); i++) {
            CandidatePose cand = candidates.get(i);
            Transform delta = refInv.times(cand.pose);
            double[] xi = log(delta);

            // 马氏距离门控: d^2 = xi^T * (Sigma_0 + Sigma_i)^-1 * xi
            double[] covSum = add6x6(best.covariance6x6, cand.covariance6x6);
            double[] invCovSum = invert6x6(covSum);
            double d2 = mahalanobisDistSq(xi, invCovSum);

            double transDist = ref.distance(cand.pose);
            double rotDeg = ref.rotationDegrees(cand.pose);

            // 同时满足马氏门限与物理粗门限 (15 cm, 8 度)
            if (d2 <= mahalanobisThreshold && transDist < 0.15 && rotDeg < 8.0) {
                accepted.add(cand);
                acceptedXi.add(xi);
                double norm = norm6(xi);
                if (norm > maxInnovation) maxInnovation = norm;
            }
        }

        if (accepted.size() == 1) {
            return new FusionResult(best.pose, best.covariance6x6.clone(), 1, 0.0);
        }

        // 信息矩阵融合: Lambda = sum(Lambda_i), eta = sum(Lambda_i * xi_i)
        double[] lambdaTotal = new double[36];
        double[] etaTotal = new double[6];

        for (int i = 0; i < accepted.size(); i++) {
            CandidatePose cand = accepted.get(i);
            double[] xi = acceptedXi.get(i);
            double[] lambda = invert6x6(cand.covariance6x6);
            add6x6InPlace(lambdaTotal, lambda);
            double[] eta = matVec6(lambda, xi);
            for (int k = 0; k < 6; k++) etaTotal[k] += eta[k];
        }

        double[] sigmaFused = invert6x6(lambdaTotal);
        double[] xiFused = matVec6(sigmaFused, etaTotal);
        Transform poseFused = ref.times(exp(xiFused));

        return new FusionResult(poseFused, sigmaFused, accepted.size(), maxInnovation);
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
            double s = 0.0;
            for (int c = 0; c < 6; c++) s += m[r * 6 + c] * v[c];
            out[r] = s;
        }
        return out;
    }

    public static double mahalanobisDistSq(double[] v, double[] invCov) {
        double sum = 0.0;
        for (int r = 0; r < 6; r++) {
            double rowSum = 0.0;
            for (int c = 0; c < 6; c++) rowSum += invCov[r * 6 + c] * v[c];
            sum += v[r] * rowSum;
        }
        return sum;
    }

    public static double norm6(double[] v) {
        double s = 0.0;
        for (double x : v) s += x * x;
        return Math.sqrt(s);
    }

    private static double[] matMul3x3(double[] a, double[] b) {
        double[] c = new double[9];
        for (int r = 0; r < 3; r++) {
            for (int col = 0; col < 3; col++) {
                c[r * 3 + col] = a[r * 3] * b[col] + a[r * 3 + 1] * b[3 + col] + a[r * 3 + 2] * b[6 + col];
            }
        }
        return c;
    }
}
