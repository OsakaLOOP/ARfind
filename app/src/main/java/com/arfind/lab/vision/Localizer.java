package com.arfind.lab.vision;

import com.arfind.lab.vision.model.*;
import com.arfind.lab.spatial.Transform;
import com.arfind.lab.spatial.AbsolutePoseService;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class Localizer implements AutoCloseable {
    private final LightGlueEngine engine;
    private final ExecutorService matchPool = Executors.newFixedThreadPool(2, r -> new Thread(r, "arfind-match"));
    private final Map<FeaturePair, List<LightGlueEngine.Match>> mappingMatches = new HashMap<>();
    private String matchingMapId = "";

    public Localizer(LightGlueEngine engine) {
        this.engine = engine;
    }

    public MapData refine(MapData source, List<Transform> updatedPoses, Consumer<ComputeProgress> progress) throws Exception {
        if (source.frames.size() != updatedPoses.size()) throw new IllegalArgumentException("关键帧锚点数量不一致");
        MapData refined = new MapData();
        refined.id = source.id; refined.sessionId = source.sessionId;
        refined.createdWallMs = source.createdWallMs; refined.cloudAnchorId = source.cloudAnchorId;
        for (int i = 0; i < source.frames.size(); i++) {
            long started = System.nanoTime();
            progress.accept(new ComputeProgress("地图复算", i, source.frames.size(), 0, -1, -1, -1, -1, Double.NaN, Double.NaN));
            MapData.Keyframe previous = source.frames.get(i);
            MapData.Keyframe frame = new MapData.Keyframe(previous.features, updatedPoses.get(i), previous.fx, previous.fy, previous.cx, previous.cy, previous.timestampNs);
            matchNeighbors(refined, frame, progress);
            refined.frames.add(frame);
            progress.accept(new ComputeProgress("地图复算", i + 1, source.frames.size(), millis(started), -1, -1, -1, -1, Double.NaN, Double.NaN));
        }
        refined.precomputeAll();
        return refined;
    }

    public MapData.Keyframe addKeyframe(MapData map, Observation observation, Transform mapFromCamera, Consumer<ComputeProgress> progress) throws Exception {
        long start = System.nanoTime();
        progress.accept(new ComputeProgress("特征提取", 0, 1, 0, -1, -1, -1, -1, Double.NaN, Double.NaN));
        Features features = engine.extract(observation);
        progress.accept(new ComputeProgress("特征提取", 1, 1, millis(start), features.keypoints.length, -1, -1, -1, Double.NaN, Double.NaN));
        MapData.Keyframe frame = new MapData.Keyframe(features, mapFromCamera, observation.fx, observation.fy, observation.cx, observation.cy, observation.timestampNs);
        matchNeighbors(map, frame, progress);
        frame.precompute();
        map.frames.add(frame);
        return frame;
    }

    /**
     * 图拓扑最优邻居选择：兼顾 2 个局部近邻 (<0.5m) 和 1 个远基线邻居 (>=0.5m)，避免盲目固定偏移。
     */
    private void matchNeighbors(MapData map, MapData.Keyframe frame, Consumer<ComputeProgress> progress) throws Exception {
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
            // 基线与视角差异综合评分，更有利于稳健三角化
            double score = baseline * Math.min(1.0, angleDeg / 15.0 + 0.1);
            scored.add(new ScoredNeighbor(i, baseline, score));
        }
        scored.sort(Comparator.comparingDouble(ScoredNeighbor::score).reversed());

        Set<Integer> selected = new LinkedHashSet<>();
        int localCount = 0, farCount = 0;
        for (ScoredNeighbor n : scored) {
            if (n.baseline < 0.5 && localCount < 2) {
                selected.add(n.index);
                localCount++;
            } else if (n.baseline >= 0.5 && farCount < 1) {
                selected.add(n.index);
                farCount++;
            }
            if (selected.size() >= 3) break;
        }
        for (ScoredNeighbor n : scored) {
            if (selected.size() >= 3) break;
            selected.add(n.index);
        }
        // 若没有满足评分的邻居，回退至最近一个帧
        if (selected.isEmpty() && !map.frames.isEmpty()) {
            int lastIdx = map.frames.size() - 1;
            if (map.frames.get(lastIdx).mapFromCamera.distance(frame.mapFromCamera) >= 0.05) {
                selected.add(lastIdx);
            }
        }

        for (int index : selected) {
            MapData.Keyframe previous = map.frames.get(index);
            long start = System.nanoTime();
            progress.accept(new ComputeProgress("建图匹配 · 关键帧 " + (index + 1), 0, 1, 0, -1, -1, -1, -1, Double.NaN, Double.NaN));
            FeaturePair pair = new FeaturePair(previous.features, frame.features);
            List<LightGlueEngine.Match> matches = mappingMatches.get(pair);
            if (matches == null) {
                matches = List.copyOf(engine.match(previous.features, frame.features));
                mappingMatches.put(pair, matches);
            }
            Geometry.triangulate(previous, frame, matches);
            previous.precompute();
            progress.accept(new ComputeProgress("建图匹配 · 关键帧 " + (index + 1), 1, 1, millis(start),
                Math.min(previous.features.keypoints.length, frame.features.keypoints.length), matches.size(), -1, -1, Double.NaN, Double.NaN));
        }
    }

    public Geometry.Solution locate(MapData map, Observation observation, BooleanSupplier cancelled, Consumer<ComputeProgress> progress) throws Exception {
        return locate(map, observation, null, cancelled, progress);
    }

    /**
     * 单帧定位主入口：
     * 1. 均值描述子余弦粗排 + ARCore 位姿先验空间加权
     * 2. 4/8/16/40 级联扩展与质量门限提早终止
     * 3. 2 线程并发 LightGlue 匹配
     * 4. 多候选 SE(3) 切空间信息矩阵融合
     */
    public Geometry.Solution locate(MapData map, Observation observation, AbsolutePoseService.Snapshot prior,
                                   BooleanSupplier cancelled, Consumer<ComputeProgress> progress) throws Exception {
        if (cancelled.getAsBoolean()) return null;
        long start = System.nanoTime();
        progress.accept(new ComputeProgress("SuperPoint 特征提取", 0, 1, 0, -1, -1, -1, -1, Double.NaN, Double.NaN));
        Features query = engine.extract(observation);
        progress.accept(new ComputeProgress("SuperPoint 特征提取", 1, 1, millis(start), query.keypoints.length, -1, -1, -1, Double.NaN, Double.NaN));

        start = System.nanoTime();
        progress.accept(new ComputeProgress("候选筛选", 0, map.frames.size(), 0, -1, -1, -1, -1, Double.NaN, Double.NaN));
        List<MapData.Keyframe> ranked = rank(map, query, prior, cancelled);
        progress.accept(new ComputeProgress("候选筛选", map.frames.size(), map.frames.size(), millis(start), -1, -1, -1, -1, Double.NaN, Double.NaN));

        List<Candidate> candidates = new ArrayList<>();
        int[] tiers = {4, 8, 16, 40};
        int searchedCount = 0;

        for (int tier : tiers) {
            if (cancelled.getAsBoolean()) return null;
            int limit = Math.min(tier, ranked.size());
            if (searchedCount >= limit) break;

            List<Future<Candidate>> futures = new ArrayList<>();
            for (int i = searchedCount; i < limit; i++) {
                MapData.Keyframe frame = ranked.get(i);
                if (cancelled.getAsBoolean()) break;
                if (frame.validPointCount < 12) {
                    continue;
                }

                futures.add(matchPool.submit(() -> {
                    if (cancelled.getAsBoolean()) return null;
                    List<LightGlueEngine.Match> matches = engine.match(frame.features, query);
                    List<double[]> points = new ArrayList<>();
                    List<float[]> pixels = new ArrayList<>();
                    for (LightGlueEngine.Match match : matches) {
                        if (frame.points[match.a] != null) {
                            points.add(frame.points[match.a]);
                            pixels.add(query.keypoints[match.b]);
                        }
                    }
                    Geometry.Solution solution = Geometry.solve(points, pixels, observation);
                    return solution != null ? new Candidate(solution, frame, matches) : null;
                }));
            }

            for (Future<Candidate> future : futures) {
                try {
                    Candidate c = future.get();
                    if (c != null) candidates.add(c);
                } catch (Exception ignored) {}
            }
            searchedCount = limit;

            progress.accept(new ComputeProgress("级联候选检索 · 层级 " + limit, searchedCount, ranked.size(), 0,
                query.keypoints.length, -1, -1, candidates.size(), Double.NaN, Double.NaN));

            // 质量门限：高质量或多候选一致时提前终止搜索
            if (satisfiesQualityGate(candidates)) {
                break;
            }
        }

        if (candidates.isEmpty()) return null;
        candidates.sort(Comparator.<Candidate>comparingInt(c -> c.solution.inliers).reversed()
            .thenComparingDouble(c -> c.solution.reprojectionRms));

        // 收集候选执行 SE(3) 切空间信息融合
        List<SE3Fusion.CandidatePose> poseCandidates = new ArrayList<>();
        for (Candidate c : candidates) {
            poseCandidates.add(new SE3Fusion.CandidatePose(c.solution.mapFromCamera, c.solution.covariance6x6, c.solution.inliers));
        }

        SE3Fusion.FusionResult fused = SE3Fusion.fuse(poseCandidates, 9.49);
        Geometry.Solution best = candidates.get(0).solution;
        Geometry.Solution result;
        if (fused != null && fused.contributingCount() >= 2) {
            result = new Geometry.Solution(fused.pose(), best.matches, best.inliers, best.reprojectionRms, best.coverage, fused.covariance6x6());
        } else {
            result = best;
        }

        progress.accept(new ComputeProgress("位姿求解完成", map.frames.size(), map.frames.size(), 0,
            query.keypoints.length, result.matches, result.matches, result.inliers, result.reprojectionRms, result.coverage));
        return result;
    }

    private static boolean satisfiesQualityGate(List<Candidate> candidates) {
        if (candidates.isEmpty()) return false;
        Candidate best = Collections.max(candidates, Comparator.comparingInt(c -> c.solution.inliers));
        if (best.solution.inliers < 20 || best.solution.reprojectionRms > 2.0 || best.solution.coverage < 0.05) {
            return false;
        }
        if (best.solution.inliers >= 40) return true;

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

    /**
     * 关键帧均值描述子余弦粗排 + ARCore 预测位姿空间加权。
     */
    public List<MapData.Keyframe> rank(MapData map, Features query, AbsolutePoseService.Snapshot prior, BooleanSupplier cancelled) {
        if (map.frames.isEmpty()) return List.of();

        // 1. 计算查询帧均值描述子 (256 维 L2 归一化)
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
                for (int j = 0; j < 256; j++) queryMean[j] = (float)(queryMean[j] / norm);
            }
        }

        boolean hasPrior = prior != null && prior.mapFromCamera() != null && prior.confidence() > 0.2;
        Transform priorPose = hasPrior ? new Transform(prior.mapFromCamera()) : null;
        float[] priorDir = hasPrior
            ? new float[]{(float)priorPose.m[8], (float)priorPose.m[9], (float)priorPose.m[10]}
            : null;

        List<Ranked> ranked = new ArrayList<>(map.frames.size());
        for (MapData.Keyframe frame : map.frames) {
            if (cancelled.getAsBoolean()) break;
            if (frame.meanDescriptor == null) {
                frame.precompute();
            }

            // 描述子余弦相似度
            float dot = 0.0f;
            for (int j = 0; j < 256; j++) {
                dot += queryMean[j] * frame.meanDescriptor[j];
            }
            double descSim = Math.max(0.0, dot);
            double score = descSim;

            if (hasPrior) {
                // 空间平移衰减
                double dist = frame.mapFromCamera.distance(priorPose);
                double sSpatial = Math.exp(-dist / 1.5);

                // 相机朝向夹角余弦
                double cosAngle = frame.direction[0] * priorDir[0]
                                + frame.direction[1] * priorDir[1]
                                + frame.direction[2] * priorDir[2];
                double sAngle = Math.max(0.0, cosAngle);

                // 综合加权评分 (描述子 0.45 + 空间平移 0.35 + 视角朝向 0.20)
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
        matchPool.shutdown();
    }
}
