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
 * - 平移 + 旋转联合关键帧多样性门控（支持原地转头扫描柜体并防止来回走动重复采集）；
 * - 在线增量视觉记忆扩充（日常使用中静默补充新视角/新光照关键帧）；
 * - 有界 LRU 匹配缓存（防止 OOM 同时保持复算毫秒级）。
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
        double distFromLast = last.mapFromCamera.distance(candidatePose);
        double rotFromLast = last.mapFromCamera.rotationDegrees(candidatePose);
        if (distFromLast < 0.12 && rotFromLast < 12.0) {
            return false;
        }
        return isNovelViewpoint(map, candidatePose, 0.09, 9.0);
    }

    /** 检查候选视角是否与地图中所有已有关键帧保持足够空间或视角差异。 */
    public static boolean isNovelViewpoint(MapData map, Transform candidatePose,
                                           double minDistMeters, double minRotDegrees) {
        if (map == null || candidatePose == null) return false;
        for (MapData.Keyframe existing : map.frames) {
            double d = existing.mapFromCamera.distance(candidatePose);
            double r = existing.mapFromCamera.rotationDegrees(candidatePose);
            if (d < minDistMeters && r < minRotDegrees) {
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
        for (int i = 0; i < source.frames.size(); i++) {
            long started = System.nanoTime();
            progress.accept(new ComputeProgress("优化空间模型", i, source.frames.size(), 0, -1, -1, -1, -1, Double.NaN, Double.NaN));
            MapData.Keyframe previous = source.frames.get(i);
            MapData.Keyframe frame = new MapData.Keyframe(previous.features, updatedPoses.get(i),
                    previous.fx, previous.fy, previous.cx, previous.cy, previous.timestampNs);
            matchNeighbors(refined, frame, 3, progress);
            refined.frames.add(frame);
            progress.accept(new ComputeProgress("优化空间模型", i + 1, source.frames.size(), millis(started), -1, -1, -1, -1, Double.NaN, Double.NaN));
        }
        refined.precomputeAll();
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
        frame.precompute();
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
        frame.precompute();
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
        for (int i = 0; i < map.frames.size(); i++) {
            MapData.Keyframe other = map.frames.get(i);
            double baseline = other.mapFromCamera.distance(frame.mapFromCamera);
            if (baseline < 0.06 || baseline > 3.0) continue;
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
            if (map.frames.get(lastIdx).mapFromCamera.distance(frame.mapFromCamera) >= 0.05) {
                selected.add(lastIdx);
            }
        }

        for (int index : selected) {
            MapData.Keyframe previous = map.frames.get(index);
            long start = System.nanoTime();
            FeaturePair pair = new FeaturePair(previous.features, frame.features);
            List<LightGlueEngine.Match> matches = mappingMatches.get(pair);
            if (matches == null) {
                matches = List.copyOf(engine.match(previous.features, frame.features));
                mappingMatches.put(pair, matches);
            }
            Geometry.triangulate(previous, frame, matches);
            previous.precompute();
            progress.accept(new ComputeProgress("空间融合", 1, 1, millis(start),
                    Math.min(previous.features.keypoints.length, frame.features.keypoints.length),
                    matches.size(), -1, -1, Double.NaN, Double.NaN));
        }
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
            // 至少评估前 2 个最优候选后才触发时间预算提前结束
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
        Candidate best = Collections.max(candidates, Comparator.comparingInt(c -> c.solution.inliers));
        if (best.solution.inliers < 20 || best.solution.reprojectionRms > 2.0 || best.solution.coverage < 0.05) {
            return false;
        }
        if (best.solution.inliers >= 36) return true;

        int consistentCount = 0;
        for (Candidate c : candidates) {
            if (best.solution.mapFromCamera.distance(c.solution.mapFromCamera) < 0.10
                    && best.solution.mapFromCamera.rotationDegrees(c.solution.mapFromCamera) < 5.0) {
                consistentCount++;
            }
        }
        return consistentCount >= 2;
    }

    private static double millis(long start) {
        return (System.nanoTime() - start) / 1e6;
    }

    /** 关键帧均值描述子余弦粗排 + 空间位姿先验加权。 */
    public List<MapData.Keyframe> rank(MapData map, Features query, AbsolutePoseService.Snapshot prior,
                                       BooleanSupplier cancelled) {
        if (map.frames.isEmpty()) return List.of();

        float[] queryMean = new float[256];
        if (query.descriptors != null && query.descriptors.length > 0) {
            for (float[] d : query.descriptors) {
                for (int j = 0; j < 256; j++) queryMean[j] += d[j];
            }
            double norm = 0.0;
            for (int j = 0; j < 256; j++) {
                queryMean[j] /= query.descriptors.length;
                norm += queryMean[j] * queryMean[j];
            }
            norm = Math.sqrt(norm);
            if (norm > 1e-12) {
                for (int j = 0; j < 256; j++) queryMean[j] = (float) (queryMean[j] / norm);
            }
        }

        boolean hasPrior = prior != null && prior.mapFromCamera() != null && prior.confidence() > 0.25;
        Transform priorPose = hasPrior ? new Transform(prior.mapFromCamera()) : null;
        float[] priorDir = hasPrior
                ? new float[]{(float) priorPose.m[8], (float) priorPose.m[9], (float) priorPose.m[10]}
                : null;

        List<Ranked> ranked = new ArrayList<>(map.frames.size());
        for (MapData.Keyframe frame : map.frames) {
            if (cancelled.getAsBoolean()) break;
            if (frame.meanDescriptor == null) frame.precompute();

            float dot = 0.0f;
            for (int j = 0; j < 256; j++) {
                dot += queryMean[j] * frame.meanDescriptor[j];
            }
            double descSim = Math.max(0.0, dot);
            double score = descSim;

            if (hasPrior) {
                double dist = frame.mapFromCamera.distance(priorPose);
                double sSpatial = Math.exp(-dist / 1.5);
                double cosAngle = frame.direction[0] * priorDir[0]
                        + frame.direction[1] * priorDir[1]
                        + frame.direction[2] * priorDir[2];
                double sAngle = Math.max(0.0, cosAngle);
                score = 0.45 * descSim + 0.35 * sSpatial + 0.20 * sAngle;
            }
            ranked.add(new Ranked(frame, score));
        }

        ranked.sort(Comparator.comparingDouble(Ranked::score).reversed());
        List<MapData.Keyframe> ordered = new ArrayList<>(ranked.size());
        for (Ranked candidate : ranked) ordered.add(candidate.frame);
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
