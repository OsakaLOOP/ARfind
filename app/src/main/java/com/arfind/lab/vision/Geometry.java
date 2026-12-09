package com.arfind.lab.vision;

import com.arfind.lab.vision.model.*;
import com.arfind.lab.spatial.Transform;
import org.opencv.calib3d.Calib3d;
import org.opencv.core.*;
import java.util.*;

public final class Geometry {
    private static final double MIN_PARALLAX_COS = Math.cos(Math.toRadians(1.5));

    private Geometry() {}

    public static int triangulate(MapData.Keyframe a, MapData.Keyframe b, List<LightGlueEngine.Match> matches) {
        int mCount = matches.size();
        if (mCount < 8 || a.mapFromCamera.distanceSquared(b.mapFromCamera) < 0.06 * 0.06) return 0;
        Transform va = Transform.opticalFlip().times(a.mapFromCamera.inverse());
        Transform vb = Transform.opticalFlip().times(b.mapFromCamera.inverse());
        double[] vam = va.m, vbm = vb.m;
        double aTx = a.mapFromCamera.m[12], aTy = a.mapFromCamera.m[13], aTz = a.mapFromCamera.m[14];
        double bTx = b.mapFromCamera.m[12], bTy = b.mapFromCamera.m[13], bTz = b.mapFromCamera.m[14];
        double invAFx = 1.0 / a.fx, invAFy = 1.0 / a.fy;
        double invBFx = 1.0 / b.fx, invBFy = 1.0 / b.fy;

        try (Mats mats = new Mats()) {
            Mat pa = mats.add(projection(va)), pb = mats.add(projection(vb));
            Mat ka = mats.add(new Mat(2, mCount, CvType.CV_64F));
            Mat kb = mats.add(new Mat(2, mCount, CvType.CV_64F));
            // 批量写入 OpenCV Mat（将 4*N 次 JNI put 降为 2 次批量 JNI 调用）
            double[] kaBuf = new double[2 * mCount];
            double[] kbBuf = new double[2 * mCount];
            float[][] kptsA = a.features.keypoints, kptsB = b.features.keypoints;
            for (int i = 0; i < mCount; i++) {
                LightGlueEngine.Match match = matches.get(i);
                float[] x = kptsA[match.a], y = kptsB[match.b];
                kaBuf[i] = (x[0] - a.cx) * invAFx;
                kaBuf[mCount + i] = (x[1] - a.cy) * invAFy;
                kbBuf[i] = (y[0] - b.cx) * invBFx;
                kbBuf[mCount + i] = (y[1] - b.cy) * invBFy;
            }
            ka.put(0, 0, kaBuf);
            kb.put(0, 0, kbBuf);

            Mat homogeneous = mats.add(new Mat());
            Calib3d.triangulatePoints(pa, pb, ka, kb, homogeneous);
            // 单次批量 JNI get 读出全部 4xN 齐次坐标
            double[] homBuf = new double[4 * mCount];
            homogeneous.get(0, 0, homBuf);

            int added = 0;
            for (int i = 0; i < mCount; i++) {
                double w = homBuf[3 * mCount + i];
                if (Math.abs(w) < 1e-9) continue;
                double invW = 1.0 / w;
                double px = homBuf[i] * invW;
                double py = homBuf[mCount + i] * invW;
                double pz = homBuf[2 * mCount + i] * invW;
                if (!Double.isFinite(px) || !Double.isFinite(py) || !Double.isFinite(pz)) continue;

                double caz = vam[2] * px + vam[6] * py + vam[10] * pz + vam[14];
                double cbz = vbm[2] * px + vbm[6] * py + vbm[10] * pz + vbm[14];
                if (caz < 0.15 || cbz < 0.15 || caz > 12.0 || cbz > 12.0) continue;

                double cax = vam[0] * px + vam[4] * py + vam[8] * pz + vam[12];
                double cay = vam[1] * px + vam[5] * py + vam[9] * pz + vam[13];
                LightGlueEngine.Match match = matches.get(i);
                float[] kaPt = kptsA[match.a];
                if (errorSq(cax, cay, caz, a.fx, a.fy, a.cx, a.cy, kaPt[0], kaPt[1]) > 4.0) continue;

                double cbx = vbm[0] * px + vbm[4] * py + vbm[8] * pz + vbm[12];
                double cby = vbm[1] * px + vbm[5] * py + vbm[9] * pz + vbm[13];
                float[] kbPt = kptsB[match.b];
                if (errorSq(cbx, cby, cbz, b.fx, b.fy, b.cx, b.cy, kbPt[0], kbPt[1]) > 4.0) continue;

                double dax = px - aTx, day = py - aTy, daz = pz - aTz;
                double dbx = px - bTx, dby = py - bTy, dbz = pz - bTz;
                double dot = dax * dbx + day * dby + daz * dbz;
                double denomSq = (dax * dax + day * day + daz * daz) * (dbx * dbx + dby * dby + dbz * dbz);
                if (denomSq <= 1e-18 || dot / Math.sqrt(denomSq) > MIN_PARALLAX_COS) continue;

                if (a.points[match.a] == null) { a.points[match.a] = new double[]{px, py, pz}; added++; }
                if (b.points[match.b] == null) { b.points[match.b] = new double[]{px, py, pz}; added++; }
            }
            return added;
        }
    }

    public static Solution solve(List<double[]> points, List<float[]> pixels, Observation observation) {
        int totalPts = points.size();
        if (totalPts < 12) return null;
        try (Mats mats = new Mats()) {
            Point3[] world = new Point3[totalPts];
            Point[] screen = new Point[totalPts];
            for (int i = 0; i < totalPts; i++) {
                double[] p = points.get(i);
                float[] k = pixels.get(i);
                world[i] = new Point3(p[0], p[1], p[2]);
                screen[i] = new Point(k[0], k[1]);
            }
            MatOfPoint3f object = mats.add(new MatOfPoint3f(world));
            MatOfPoint2f image = mats.add(new MatOfPoint2f(screen));
            Mat camera = mats.add(Mat.eye(3, 3, CvType.CV_64F));
            camera.put(0, 0, new double[]{
                observation.fx, 0, observation.cx,
                0, observation.fy, observation.cy,
                0, 0, 1
            });
            MatOfDouble distortion = mats.add(new MatOfDouble(0, 0, 0, 0));
            Mat rvec = mats.add(new Mat()), tvec = mats.add(new Mat()), inliers = mats.add(new Mat());
            boolean found = Calib3d.solvePnPRansac(object, image, camera, distortion, rvec, tvec,
                    false, 300, 3f, 0.999, inliers, Calib3d.SOLVEPNP_EPNP);
            int n = inliers.rows();
            if (!found || n < 12 || n < totalPts * 0.35) return null;

            int[] inlierIdx = new int[n];
            inliers.get(0, 0, inlierIdx);
            Point3[] iw = new Point3[n];
            Point[] ip = new Point[n];
            double minX = Double.POSITIVE_INFINITY, maxX = 0, minY = Double.POSITIVE_INFINITY, maxY = 0;
            for (int i = 0; i < n; i++) {
                int idx = inlierIdx[i];
                iw[i] = world[idx];
                ip[i] = screen[idx];
                double sx = ip[i].x, sy = ip[i].y;
                if (sx < minX) minX = sx;
                if (sx > maxX) maxX = sx;
                if (sy < minY) minY = sy;
                if (sy > maxY) maxY = sy;
            }
            double coverage = (maxX - minX) * (maxY - minY) / (observation.width * observation.height);
            if (coverage < 0.03) return null;

            MatOfPoint3f iwMat = mats.add(new MatOfPoint3f(iw));
            MatOfPoint2f ipMat = mats.add(new MatOfPoint2f(ip));
            Calib3d.solvePnPRefineLM(iwMat, ipMat, camera, distortion, rvec, tvec);

            Mat rotation = mats.add(new Mat());
            Calib3d.Rodrigues(rvec, rotation);
            double[] rotBuf = new double[9];
            double[] tBuf = new double[3];
            rotation.get(0, 0, rotBuf);
            tvec.get(0, 0, tBuf);
            double[] matrix = new double[]{
                rotBuf[0], rotBuf[3], rotBuf[6], 0.0,
                rotBuf[1], rotBuf[4], rotBuf[7], 0.0,
                rotBuf[2], rotBuf[5], rotBuf[8], 0.0,
                tBuf[0],   tBuf[1],   tBuf[2],   1.0
            };
            Transform opticalFromMap = Transform.ofTrusted(matrix);

            // 单趟合并：同步计算重投影误差、中位深度、三维点展宽与像素角统计（消除双循环与逐点数组分配）
            double[] errSqs = new double[n];
            double[] depths = new double[n];
            double sumErrSq = 0.0;
            double minWkX = Double.POSITIVE_INFINITY, maxWkX = Double.NEGATIVE_INFINITY;
            double minWkY = Double.POSITIVE_INFINITY, maxWkY = Double.NEGATIVE_INFINITY;
            double minWkZ = Double.POSITIVE_INFINITY, maxWkZ = Double.NEGATIVE_INFINITY;
            double sumU = 0.0, sumV = 0.0;
            double invFx = 1.0 / observation.fx, invFy = 1.0 / observation.fy;

            for (int i = 0; i < n; i++) {
                double wx = iw[i].x, wy = iw[i].y, wz = iw[i].z;
                double pz = matrix[2] * wx + matrix[6] * wy + matrix[10] * wz + matrix[14];
                if (pz <= 0.0) return null;
                double px = matrix[0] * wx + matrix[4] * wy + matrix[8] * wz + matrix[12];
                double py = matrix[1] * wx + matrix[5] * wy + matrix[9] * wz + matrix[13];
                double esq = errorSq(px, py, pz, observation.fx, observation.fy, observation.cx, observation.cy,
                        ip[i].x, ip[i].y);
                errSqs[i] = esq;
                sumErrSq += esq;
                depths[i] = pz;

                if (wx < minWkX) minWkX = wx; if (wx > maxWkX) maxWkX = wx;
                if (wy < minWkY) minWkY = wy; if (wy > maxWkY) maxWkY = wy;
                if (wz < minWkZ) minWkZ = wz; if (wz > maxWkZ) maxWkZ = wz;
                sumU += (ip[i].x - observation.cx) * invFx;
                sumV += (ip[i].y - observation.cy) * invFy;
            }

            Arrays.sort(errSqs);
            double rms = Math.sqrt(sumErrSq / n);
            if (!Double.isFinite(rms) || rms > 2.5 || errSqs[(int) Math.floor((n - 1) * 0.9)] > 16.0) {
                return null;
            }

            Arrays.sort(depths);
            double medianDepth = Math.max(0.15, depths[n / 2]);
            double meanU = sumU / n, meanV = sumV / n;
            double varU = 0.0, varV = 0.0;
            for (int i = 0; i < n; i++) {
                double u = (ip[i].x - observation.cx) * invFx - meanU;
                double v = (ip[i].y - observation.cy) * invFy - meanV;
                varU += u * u;
                varV += v * v;
            }
            double angularSpreadSq = Math.max(0.005, (varU + varV) / n);
            double outlierRatio = Math.max(0.0, 1.0 - (double) n / totalPts);

            double dx = Math.max(0.05, maxWkX - minWkX);
            double dy = Math.max(0.05, maxWkY - minWkY);
            double dz = Math.max(0.05, maxWkZ - minWkZ);
            double dMean = (dx + dy + dz) / 3.0;
            double scaleX = Math.max(0.2, Math.min(5.0, dMean / dx));
            double scaleY = Math.max(0.2, Math.min(5.0, dMean / dy));
            double scaleZ = Math.max(0.2, Math.min(5.0, dMean / dz));

            double pixelAngleVar = (rms * rms) * invFx * invFy;
            double penalty = 1.0 + 2.0 * outlierRatio;
            double translationVar = Math.max(1e-7, pixelAngleVar * medianDepth * medianDepth / Math.max(1, n) / Math.max(0.03, coverage) * penalty);
            double rotationVar = Math.max(1e-7, pixelAngleVar / (Math.max(1, n) * angularSpreadSq) * penalty);

            double[] covariance = new double[36];
            covariance[0] = translationVar * scaleX;
            covariance[7] = translationVar * scaleY;
            covariance[14] = translationVar * scaleZ;
            covariance[21] = rotationVar;
            covariance[28] = rotationVar;
            covariance[35] = rotationVar;
            return new Solution(opticalFromMap.inverse().times(Transform.opticalFlip()),
                    totalPts, n, rms, coverage, covariance);
        } catch (CvException | IllegalArgumentException e) {
            return null;
        }
    }

    private static Mat projection(Transform pose) {
        Mat matrix = new Mat(3, 4, CvType.CV_64F);
        double[] m = pose.m;
        matrix.put(0, 0, new double[]{
            m[0], m[4], m[8],  m[12],
            m[1], m[5], m[9],  m[13],
            m[2], m[6], m[10], m[14]
        });
        return matrix;
    }

    private static double errorSq(double px, double py, double pz,
                                  double fx, double fy, double cx, double cy,
                                  double kx, double ky) {
        double invZ = 1.0 / pz;
        double ex = fx * px * invZ + cx - kx;
        double ey = fy * py * invZ + cy - ky;
        return ex * ex + ey * ey;
    }

    public static final class Solution {
        public final Transform mapFromCamera;
        public final int matches, inliers;
        public final double reprojectionRms, coverage;
        public final double[] covariance6x6;
        public Solution(Transform pose, int matches, int inliers, double rms, double coverage) {
            this(pose, matches, inliers, rms, coverage, identityCovariance());
        }
        public Solution(Transform pose, int matches, int inliers, double rms, double coverage, double[] covariance) {
            mapFromCamera = pose;
            this.matches = matches;
            this.inliers = inliers;
            reprojectionRms = rms;
            this.coverage = coverage;
            covariance6x6 = covariance.clone();
        }
        private static double[] identityCovariance() {
            double[] c = new double[36];
            for (int i = 0; i < 6; i++) c[i * 6 + i] = 1;
            return c;
        }
    }

    private static final class Mats implements AutoCloseable {
        private final List<Mat> values = new ArrayList<>();
        <T extends Mat> T add(T mat) { values.add(mat); return mat; }
        public void close() { for (Mat mat : values) mat.release(); }
    }
}
