package com.arfind.lab.vision;

import com.arfind.lab.vision.model.*;
import com.arfind.lab.spatial.Transform;
import com.arfind.lab.spatial.AbsolutePoseService;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 端侧视觉定位与增量空间建图引擎：
 * - 时间预算级联定位（杜绝长尾多秒阻塞）；
 * - 先验引导邻域剪枝（已定位稳态下仅匹配局部邻域关键帧）；
 * - 平移 + 旋转联合关键帧多样性门控（零开方/零 acos 快速判定）；
 * - 对称 FeaturePair LRU 缓存（消除 (A,B)/(B,A) 重复 LightGlue 推理）；
 * - 增量点云预计算（三角化后仅刷新包围盒，不重复计算 512x256 描述子均值）。
 */
public final class Localizer implements AutoCloseable {
    public static final long DEFAULT_RELOCALIZE_BUDGET_MS = 750L;
    public static final long STEADY_VERIFY_BUDGET_MS = 350L;
    private static final int MAX_CACHED_MATCH_PAIRS = 256;

    public record LocateOutcome(Geometry.Solution solution, Features queryFeatures) {}

    private final LightGlueEngine engine;
    private final Map<FeaturePair, List<LightGlueEngine.Match>> mappingMatches =
            Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<FeaturePair, List<LightGlueEngine.Match>> eldest) {
                    return size() > MAX_CACHED_MATCH_PAIRS;
                }
            });
    private volatile String matchingMapId = "";

    public Localizer(LightGlueEngine engine) {
        this.engine = engine;
    }

    /**
     * 关键帧多样性与运动门控：
     * - 允许平移 ≥ 0.12 m 或 视角旋转 ≥ 12°（支持原地转头扫描书架/抽屉）；
     * - 同时与地图中所有已有关键帧去重（若与任意已有帧距离 < 0.09 m 且转角 < 9° 则跳过）。
     */
    public static boolean shouldAcceptKeyframe(MapData map, Transform candidatePose) {
        if (map == null || candidatePose == null) return false;
        if (map.frames.isEmpty()) return true;
        if (map.frames.size() >= MapCodec.MAX_KEYFRAMES) return false;

        MapData.Keyframe last = map.frames.get(map.frames.size() - 1);
        if (last.mapFromCamera.distanceSquared(candidatePose) < 0.12 * 0.12
                && last.mapFromCamera.isRotationLessThanDegrees(candidatePose, 12.0)) {
            return false;
        }
        return isNovelViewpoint(map, candidatePose, 0.09, 9.0);
    }

    /** 检查候选视角是否与地图中所有已有关键帧保持足够空间或视角差异（先判平方距离再判旋转迹，零开方零 acos）。 */
    public static boolean isNovelViewpoint(MapData map, Transform candidatePose,
                                           double minDistMeters, double minRotDegrees) {
        if (map == null || candidatePose == null) return false;
        double minDistSq = minDistMeters * minDistMeters;
        double minCos = Math.cos(Math.toRadians(minRotDegrees));
        List<MapData.Keyframe> frames = map.frames;
        for (int i = 0, n = frames.size(); i < n; i++) {
            Transform existing = frames.get(i).mapFromCamera;
            if (existing.distanceSquared(candidatePose) < minDistSq
                    && (existing.rotationTrace(candidatePose) - 1.0) * 0.5 > minCos) {
                return false;
            }
        }
        return true;
    }

    public MapData refine(MapData source, List<Transform> updatedPoses, Consumer<ComputeProgress> progress) throws Exception {
        if (source.frames.size() != updatedPoses.size()) throw new IllegalArgumentException("关键帧锚点数量不一致");
        MapData refined = new MapData();
        refined.id = source.id;
        refined.sessionId = source.sessionId;
        refined.createdWallMs = source.createdWallMs;
        refined.cloudAnchorId = source.cloudAnchorId;
        int total = source.frames.size();
        for (int i = 0; i < total; i++) {
            long started = System.nanoTime();
            progress.accept(new ComputeProgress("优化空间模型", i, total, 0, -1, -1, -1, -1, Double.NaN, Double.NaN));
            MapData.Keyframe previous = source.frames.get(i);
            MapData.Keyframe frame = new MapData.Keyframe(previous.features, updatedPoses.get(i),
                    previous.fx, previous.fy, previous.cx, previous.cy, previous.timestampNs);
            matchNeighbors(refined, frame, 3, progress);
            frame.precomputePoints();
            refined.frames.add(frame);
            progress.accept(new ComputeProgress("优化空间模型", i + 1, total, millis(started), -1, -1, -1, -1, Double.NaN, Double.NaN));
        }
        return refined;
    }

    public MapData.Keyframe addKeyframe(MapData map, Observation observation, Transform mapFromCamera,
                                        Consumer<ComputeProgress> progress) throws Exception {
        long start = System.nanoTime();
        progress.accept(new ComputeProgress("特征提取", 0, 1, 0, -1, -1, -1, -1, Double.NaN, Double.NaN));
        Features features = engine.extract(observation);
        progress.accept(new ComputeProgress("特征提取", 1, 1, millis(start), features.keypoints.length, -1, -1, -1, Double.NaN, Double.NaN));
        MapData.Keyframe frame = new MapData.Keyframe(features, mapFromCamera,
                observation.fx, observation.fy, observation.cx, observation.cy, observation.timestampNs);
        matchNeighbors(map, frame, 3, progress);
        frame.precomputePoints();
        map.frames.add(frame);
        return frame;
    }

    /**
     * 在线增量空间记忆扩充：在高精度定位稳态下，若当前视角在地图中覆盖稀疏且画面优质，
     * 复用已提取的查询特征将其融入地图，使空间记忆随使用自动适应新视角与不同时段光照。
     */
    public boolean tryEnrichMap(MapData map, Observation observation, Features queryFeatures,
                                Geometry.Solution solution) throws Exception {
        if (map == null || observation == null || queryFeatures == null || solution == null) return false;
        if (map.frames.size() >= MapCodec.MAX_KEYFRAMES) return false;
        if (solution.inliers < 32 || solution.reprojectionRms > 1.6 || solution.coverage < 0.08) return false;
        if (!isNovelViewpoint(map, solution.mapFromCamera, 0.35, 22.0)) return false;

        MapData.Keyframe frame = new MapData.Keyframe(queryFeatures, solution.mapFromCamera,
                observation.fx, observation.fy, observation.cx, observation.cy, observation.timestampNs);
        matchNeighbors(map, frame, 2, p -> {});
        frame.precomputePoints();
        if (frame.validPointCount < 16) return false;
        map.frames.add(frame);
        return true;
    }

    private void matchNeighbors(MapData map, MapData.Keyframe frame, int maxNeighbors,
                                Consumer<ComputeProgress> progress) throws Exception {
        if (!map.id.equals(matchingMapId)) {
            mappingMatches.clear();
            matchingMapId = map.id;
        }
        if (map.frames.isEmpty()) return;

        List<ScoredNeighbor> scored = new ArrayList<>();
        for (int i = 0, n = map.frames.size(); i < n; i++) {
            MapData.Keyframe other = map.frames.get(i);
            double d2 = other.mapFromCamera.distanceSquared(frame.mapFromCamera);
            if (d2 < 0.06 * 0.06 || d2 > 3.0 * 3.0) continue;
            double baseline = Math.sqrt(d2);
            double angleDeg = other.mapFromCamera.rotationDegrees(frame.mapFromCamera);
            double score = baseline * Math.min(1.0, angleDeg / 15.0 + 0.1);
            scored.add(new ScoredNeighbor(i, baseline, score));
        }
        scored.sort(Comparator.comparingDouble(ScoredNeighbor::score).reversed());

        Set<Integer> selected = new LinkedHashSet<>();
        int localCount = 0, farCount = 0;
        for (ScoredNeighbor n : scored) {
            if (n.baseline < 0.5 && localCount < Math.max(1, maxNeighbors - 1)) {
                selected.add(n.index);
                localCount++;
            } else if (n.baseline >= 0.5 && farCount < 1) {
                selected.add(n.index);
                farCount++;
            }
            if (selected.size() >= maxNeighbors) break;
        }
        for (ScoredNeighbor n : scored) {
            if (selected.size() >= maxNeighbors) break;
            selected.add(n.index);
        }
        if (selected.isEmpty()) {
            int lastIdx = map.frames.size() - 1;
            if (map.frames.get(lastIdx).mapFromCamera.distanceSquared(frame.mapFromCamera) >= 0.05 * 0.05) {
                selected.add(lastIdx);
            }
        }

        for (int index : selected) {
            MapData.Keyframe previous = map.frames.get(index);
            long start = System.nanoTime();
            List<LightGlueEngine.Match> matches = getOrComputeMatches(previous.features, frame.features);
            Geometry.triangulate(previous, frame, matches);
            previous.precomputePoints();
            progress.accept(new ComputeProgress("空间融合", 1, 1, millis(start),
                    Math.min(previous.features.keypoints.length, frame.features.keypoints.length),
                    matches.size(), -1, -1, Double.NaN, Double.NaN));
        }
    }

    /** 对称缓存查询：若缓存命中反向对 (b, a) 则直接翻转索引复用，避免重复 LightGlue ONNX 推理。 */
    private List<LightGlueEngine.Match> getOrComputeMatches(Features a, Features b) throws Exception {
        FeaturePair direct = new FeaturePair(a, b);
        List<LightGlueEngine.Match> cached = mappingMatches.get(direct);
        if (cached != null) return cached;

        FeaturePair reverse = new FeaturePair(b, a);
        List<LightGlueEngine.Match> revCached = mappingMatches.get(reverse);
        if (revCached != null) {
            List<LightGlueEngine.Match> flipped = new ArrayList<>(revCached.size());
            for (int i = 0, n = revCached.size(); i < n; i++) {
                LightGlueEngine.Match m = revCached.get(i);
                flipped.add(new LightGlueEngine.Match(m.b, m.a, m.score));
            }
            return flipped;
        }

        List<LightGlueEngine.Match> computed = List.copyOf(engine.match(a, b));
        mappingMatches.put(direct, computed);
        return computed;
    }

    public Geometry.Solution locate(MapData map, Observation observation, BooleanSupplier cancelled,
                                    Consumer<ComputeProgress> progress) throws Exception {
        return locate(map, observation, null, DEFAULT_RELOCALIZE_BUDGET_MS, cancelled, progress);
    }

    public Geometry.Solution locate(MapData map, Observation observation, AbsolutePoseService.Snapshot prior,
                                    BooleanSupplier cancelled, Consumer<ComputeProgress> progress) throws Exception {
        long budget = (prior != null && prior.confidence() >= 0.55)
                ? STEADY_VERIFY_BUDGET_MS
                : DEFAULT_RELOCALIZE_BUDGET_MS;
        return locate(map, observation, prior, budget, cancelled, progress);
    }

    public Geometry.Solution locate(MapData map, Observation observation, AbsolutePoseService.Snapshot prior,
                                    long timeBudgetMs, BooleanSupplier cancelled,
                                    Consumer<ComputeProgress> progress) throws Exception {
        LocateOutcome outcome = locateWithFeatures(map, observation, prior, timeBudgetMs, cancelled, progress);
        return outcome == null ? null : outcome.solution();
    }

    /**
     * 时间预算单帧定位：返回位姿解与已提取的查询特征（便于稳态下复用做增量地图扩充）。
     */
    public LocateOutcome locateWithFeatures(MapData map, Observation observation,
                                            AbsolutePoseService.Snapshot prior, long timeBudgetMs,
                                            BooleanSupplier cancelled, Consumer<ComputeProgress> progress) throws Exception {
        if (cancelled.getAsBoolean() || map == null || map.frames.isEmpty()) return null;
        long startNs = System.nanoTime();
        long deadlineNs = startNs + Math.max(150L, timeBudgetMs) * 1_000_000L;

        Features query = engine.extract(observation);
        if (cancelled.getAsBoolean() || query.keypoints.length < 16) return null;

        List<MapData.Keyframe> ranked = rank(map, query, prior, cancelled);
        if (cancelled.getAsBoolean() || ranked.isEmpty()) return null;

        boolean strongPrior = prior != null && prior.mapFromCamera() != null && prior.confidence() >= 0.55;
        int maxCandidates = strongPrior ? Math.min(6, ranked.size()) : Math.min(16, ranked.size());

        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < maxCandidates; i++) {
            if (cancelled.getAsBoolean()) return null;
            if (i >= 2 && System.nanoTime() >= deadlineNs) break;

            MapData.Keyframe frame = ranked.get(i);
            if (frame.validPointCount < 12) continue;

            List<LightGlueEngine.Match> matches = engine.match(frame.features, query);
            if (matches.size() < 12) continue;

            List<double[]> points = new ArrayList<>(matches.size());
            List<float[]> pixels = new ArrayList<>(matches.size());
            for (LightGlueEngine.Match match : matches) {
                if (frame.points[match.a] != null) {
                    points.add(frame.points[match.a]);
                    pixels.add(query.keypoints[match.b]);
                }
            }
            Geometry.Solution solution = Geometry.solve(points, pixels, observation);
            if (solution != null) {
                candidates.add(new Candidate(solution, frame, matches));
                if (satisfiesQualityGate(candidates)) {
                    break;
                }
            }
        }

        if (candidates.isEmpty()) return null;
        candidates.sort(Comparator.<Candidate>comparingInt(c -> c.solution.inliers).reversed()
                .thenComparingDouble(c -> c.solution.reprojectionRms));

        List<SE3Fusion.CandidatePose> poseCandidates = new ArrayList<>(candidates.size());
        for (Candidate c : candidates) {
            poseCandidates.add(new SE3Fusion.CandidatePose(
                    c.solution.mapFromCamera, c.solution.covariance6x6, c.solution.inliers));
        }

        SE3Fusion.FusionResult fused = SE3Fusion.fuse(poseCandidates, 9.49);
        Geometry.Solution best = candidates.get(0).solution;
        Geometry.Solution result;
        if (fused != null && fused.contributingCount() >= 2) {
            result = new Geometry.Solution(fused.pose(), best.matches, best.inliers,
                    best.reprojectionRms, best.coverage, fused.covariance6x6());
        } else {
            result = best;
        }

        progress.accept(new ComputeProgress("位姿求解完成", map.frames.size(), map.frames.size(), millis(startNs),
                query.keypoints.length, result.matches, result.matches, result.inliers,
                result.reprojectionRms, result.coverage));
        return new LocateOutcome(result, query);
    }

    private static boolean satisfiesQualityGate(List<Candidate> candidates) {
        if (candidates.isEmpty()) return false;
        Candidate best = candidates.get(0);
        for (int i = 1, n = candidates.size(); i < n; i++) {
            if (candidates.get(i).solution.inliers > best.solution.inliers) {
                best = candidates.get(i);
            }
        }
        if (best.solution.inliers < 20 || best.solution.reprojectionRms > 2.0 || best.solution.coverage < 0.05) {
            return false;
        }
        if (best.solution.inliers >= 36) return true;

        int consistentCount = 0;
        for (int i = 0, n = candidates.size(); i < n; i++) {
            Transform candPose = candidates.get(i).solution.mapFromCamera;
            if (best.solution.mapFromCamera.distanceSquared(candPose) < 0.10 * 0.10
                    && best.solution.mapFromCamera.isRotationLessThanDegrees(candPose, 5.0)) {
                consistentCount++;
            }
        }
        return consistentCount >= 2;
    }

    private static double millis(long start) {
        return (System.nanoTime() - start) / 1e6;
    }

    /** 关键帧均值描述子余弦粗排 + 空间位姿先验加权（4 路展开点积，零多余 Transform 分配）。 */
    public List<MapData.Keyframe> rank(MapData map, Features query, AbsolutePoseService.Snapshot prior,
                                       BooleanSupplier cancelled) {
        int frameCount = map.frames.size();
        if (frameCount == 0) return List.of();

        float[] queryMean = new float[256];
        if (query.descriptors != null && query.descriptors.length > 0) {
            float[][] descs = query.descriptors;
            int n = descs.length;
            for (int i = 0; i < n; i++) {
                float[] d = descs[i];
                for (int j = 0; j < 256; j += 4) {
                    queryMean[j]     += d[j];
                    queryMean[j + 1] += d[j + 1];
                    queryMean[j + 2] += d[j + 2];
                    queryMean[j + 3] += d[j + 3];
                }
            }
            float invN = 1.0f / n;
            double normSq = 0.0;
            for (int j = 0; j < 256; j++) {
                float v = queryMean[j] * invN;
                queryMean[j] = v;
                normSq += v * v;
            }
            if (normSq > 1e-24) {
                float invNorm = (float) (1.0 / Math.sqrt(normSq));
                for (int j = 0; j < 256; j += 4) {
                    queryMean[j]     *= invNorm;
                    queryMean[j + 1] *= invNorm;
                    queryMean[j + 2] *= invNorm;
                    queryMean[j + 3] *= invNorm;
                }
            }
        }

        double[] priorMat = (prior != null && prior.confidence() > 0.25) ? prior.mapFromCamera() : null;
        boolean hasPrior = priorMat != null;
        double pTx = hasPrior ? priorMat[12] : 0.0;
        double pTy = hasPrior ? priorMat[13] : 0.0;
        double pTz = hasPrior ? priorMat[14] : 0.0;
        float pDirX = hasPrior ? (float) priorMat[8] : 0f;
        float pDirY = hasPrior ? (float) priorMat[9] : 0f;
        float pDirZ = hasPrior ? (float) priorMat[10] : 0f;

        List<Ranked> ranked = new ArrayList<>(frameCount);
        for (int i = 0; i < frameCount; i++) {
            if (cancelled.getAsBoolean()) break;
            MapData.Keyframe frame = map.frames.get(i);
            if (frame.meanDescriptor == null) frame.precomputeFeatures();

            float[] fm = frame.meanDescriptor;
            float s0 = 0f, s1 = 0f, s2 = 0f, s3 = 0f;
            for (int j = 0; j < 256; j += 4) {
                s0 += queryMean[j]     * fm[j];
                s1 += queryMean[j + 1] * fm[j + 1];
                s2 += queryMean[j + 2] * fm[j + 2];
                s3 += queryMean[j + 3] * fm[j + 3];
            }
            double descSim = Math.max(0.0, s0 + s1 + s2 + s3);
            double score = descSim;

            if (hasPrior) {
                double[] fmMat = frame.mapFromCamera.m;
                double dx = fmMat[12] - pTx, dy = fmMat[13] - pTy, dz = fmMat[14] - pTz;
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                double sSpatial = Math.exp(-dist * (1.0 / 1.5));
                float[] dir = frame.direction;
                double cosAngle = dir[0] * pDirX + dir[1] * pDirY + dir[2] * pDirZ;
                double sAngle = cosAngle > 0.0 ? cosAngle : 0.0;
                score = 0.45 * descSim + 0.35 * sSpatial + 0.20 * sAngle;
            }
            ranked.add(new Ranked(frame, score));
        }

        ranked.sort(Comparator.comparingDouble(Ranked::score).reversed());
        List<MapData.Keyframe> ordered = new ArrayList<>(ranked.size());
        for (int i = 0, n = ranked.size(); i < n; i++) ordered.add(ranked.get(i).frame);
        return ordered;
    }

    private record Ranked(MapData.Keyframe frame, double score) {}
    private record Candidate(Geometry.Solution solution, MapData.Keyframe frame, List<LightGlueEngine.Match> matches) {}
    private record FeaturePair(Features a, Features b) {}
    private record ScoredNeighbor(int index, double baseline, double score) {}

    public void clearDescriptorCache() {
        mappingMatches.clear();
    }

    @Override
    public void close() {
        clearDescriptorCache();
    }
}
