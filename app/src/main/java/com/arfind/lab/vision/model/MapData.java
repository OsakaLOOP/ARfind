package com.arfind.lab.vision.model;

import com.arfind.lab.spatial.Transform;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class MapData {
    public String id = UUID.randomUUID().toString();
    public String sessionId = "";
    public long createdWallMs;
    public String cloudAnchorId = "";
    public final List<Keyframe> frames = new ArrayList<>();

    public int pointCount() {
        int count = 0;
        for (int i = 0, n = frames.size(); i < n; i++) {
            Keyframe frame = frames.get(i);
            if (frame.pointsPrecomputed) {
                count += frame.validPointCount;
            } else {
                for (double[] p : frame.points) if (p != null) count++;
            }
        }
        return count;
    }

    public void precomputeAll() {
        for (int i = 0, n = frames.size(); i < n; i++) {
            frames.get(i).precompute();
        }
    }

    public static final class Keyframe {
        public final Features features;
        public final Transform mapFromCamera;
        public final double fx, fy, cx, cy;
        public final long timestampNs;
        public final double[][] points;

        public float[] meanDescriptor;
        public float[] direction;
        public float[] pointBoundsMin;
        public float[] pointBoundsMax;
        public int validPointCount;
        private boolean pointsPrecomputed;

        public Keyframe(Features features, Transform pose, double fx, double fy, double cx, double cy, long timestampNs) {
            this(features, pose, fx, fy, cx, cy, timestampNs, null);
        }

        /** 支持传入已解码的三维点数组，避免构造后再次全量重算 meanDescriptor。 */
        public Keyframe(Features features, Transform pose, double fx, double fy, double cx, double cy,
                        long timestampNs, double[][] initialPoints) {
            this.features = features;
            this.mapFromCamera = pose;
            this.fx = fx;
            this.fy = fy;
            this.cx = cx;
            this.cy = cy;
            this.timestampNs = timestampNs;
            if (initialPoints != null && initialPoints.length == features.keypoints.length) {
                this.points = initialPoints;
            } else {
                this.points = new double[features.keypoints.length][];
            }
            precomputeFeatures();
            precomputePoints();
        }

        /** 仅在尚未计算时计算均值描述子与光轴朝向，始终刷新三维点统计。 */
        public void precompute() {
            if (meanDescriptor == null || direction == null) {
                precomputeFeatures();
            }
            precomputePoints();
        }

        /** 仅计算不变的特征均值描述子与光轴方向（4 路展开累加，单次 invNorm 乘法）。 */
        public void precomputeFeatures() {
            if (features != null && features.descriptors != null && features.descriptors.length > 0) {
                float[][] descs = features.descriptors;
                int n = descs.length;
                float[] mean = new float[256];
                for (int i = 0; i < n; i++) {
                    float[] d = descs[i];
                    for (int j = 0; j < 256; j += 4) {
                        mean[j]     += d[j];
                        mean[j + 1] += d[j + 1];
                        mean[j + 2] += d[j + 2];
                        mean[j + 3] += d[j + 3];
                    }
                }
                float invN = 1.0f / n;
                double normSq = 0.0;
                for (int j = 0; j < 256; j++) {
                    float v = mean[j] * invN;
                    mean[j] = v;
                    normSq += v * v;
                }
                if (normSq > 1e-24) {
                    float invNorm = (float) (1.0 / Math.sqrt(normSq));
                    for (int j = 0; j < 256; j += 4) {
                        mean[j]     *= invNorm;
                        mean[j + 1] *= invNorm;
                        mean[j + 2] *= invNorm;
                        mean[j + 3] *= invNorm;
                    }
                }
                meanDescriptor = mean;
            } else {
                meanDescriptor = new float[256];
            }
            direction = new float[]{(float) mapFromCamera.m[8], (float) mapFromCamera.m[9], (float) mapFromCamera.m[10]};
        }

        /** 三角化更新 points 后仅刷新有效三维点计数与包围盒，不重复计算 512x256 均值描述子。 */
        public void precomputePoints() {
            int count = 0;
            float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
            for (int i = 0, len = points.length; i < len; i++) {
                double[] p = points[i];
                if (p != null) {
                    count++;
                    float px = (float) p[0], py = (float) p[1], pz = (float) p[2];
                    if (px < minX) minX = px;
                    if (px > maxX) maxX = px;
                    if (py < minY) minY = py;
                    if (py > maxY) maxY = py;
                    if (pz < minZ) minZ = pz;
                    if (pz > maxZ) maxZ = pz;
                }
            }
            validPointCount = count;
            if (count > 0) {
                pointBoundsMin = new float[]{minX, minY, minZ};
                pointBoundsMax = new float[]{maxX, maxY, maxZ};
            } else {
                float tx = (float) mapFromCamera.m[12], ty = (float) mapFromCamera.m[13], tz = (float) mapFromCamera.m[14];
                pointBoundsMin = new float[]{tx, ty, tz};
                pointBoundsMax = new float[]{tx, ty, tz};
            }
            pointsPrecomputed = true;
        }
    }
}
