package com.arfind.lab.spatial;

import com.arfind.lab.vision.SE3Fusion;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 绝对空间位姿服务：
 * - 时间对齐与 SE(3) 切空间信息矩阵多源融合；
 * - 连续一致离群自愈机制（防止误锁或大幅漂移导致永久拒收）；
 * - 按运动位移/转角与置信度驱动自适应视觉校验，兼顾 60fps 流畅度与低功耗。
 */
public final class AbsolutePoseService {
    public static final int ARCORE = 1, VISUAL = 2, CLOUD = 4;

    public enum SignalLevel { NONE, SEARCHING, GOOD, EXCELLENT }

    private static final long MAX_INTERP_GAP_NS = 500_000_000L;
    private static final long MAX_NEAREST_GAP_NS = 250_000_000L;
    private static final long STALE_OBSERVATION_NS = 10_000_000_000L;
    private static final long OUTLIER_RECOVERY_WINDOW_NS = 5_000_000_000L;
    private static final long STEADY_REFRESH_INTERVAL_NS = 4_000_000_000L;

    public record Snapshot(long timestampNs, double[] mapFromCamera, double[] covariance6x6,
                           int sourceMask, double confidence, long referenceVersion,
                           double innovation, String status, String mapId) {
        public Snapshot {
            mapFromCamera = mapFromCamera.clone();
            covariance6x6 = covariance6x6.clone();
        }
        @Override public double[] mapFromCamera() { return mapFromCamera.clone(); }
        @Override public double[] covariance6x6() { return covariance6x6.clone(); }
    }

    private final NavigableMap<Long, Transform> worldHistory = new TreeMap<>();
    private final NavigableMap<Long, Snapshot> history = new TreeMap<>();
    private final List<Consumer<Snapshot>> listeners = new CopyOnWriteArrayList<>();
    private Snapshot latest;
    private boolean running;
    private String mapId;
    private long version = 1L, lastAbsolute;
    private Transform mapFromWorld;
    private Transform lastAbsoluteWorldPose;
    private Transform pendingOutlierAlignment;
    private long pendingOutlierNs;
    private double[] covariance = diagonal(0.01);
    private int source;

    public synchronized void start() { running = true; }
    public synchronized void stop() { running = false; clearReference(); }
    public synchronized boolean isRunning() { return running; }

    public synchronized void selectMap(String id, long coordinateVersion) {
        if (id == null || id.isBlank() || coordinateVersion < 1) {
            throw new IllegalArgumentException("地图标识或版本无效");
        }
        mapId = id;
        version = coordinateVersion;
        clearReference();
    }

    public synchronized String selectedMapId() { return mapId; }
    public synchronized long selectedVersion() { return version; }

    public synchronized SignalLevel signalLevel() {
        if (!running || mapId == null) return SignalLevel.NONE;
        if (latest == null) return SignalLevel.SEARCHING;
        if (latest.confidence() >= 0.80) return SignalLevel.EXCELLENT;
        if (latest.confidence() >= 0.50) return SignalLevel.GOOD;
        return SignalLevel.SEARCHING;
    }

    /**
     * 自适应视觉校验判定：未定位时立即请求；已定位稳态下仅在移动 ≥ 0.6m、转向 ≥ 25°、
     * 置信度衰减或超过 4 秒时才触发轻量视觉校正，避免无效高频推理造成卡顿发热。
     */
    public synchronized boolean needsVisualRefresh(long nowNs, Transform currentWorldPose) {
        if (!running || mapFromWorld == null || latest == null) return true;
        if (latest.confidence() < 0.72) return true;
        if (lastAbsolute == 0 || (nowNs - lastAbsolute) >= STEADY_REFRESH_INTERVAL_NS) return true;
        if (lastAbsoluteWorldPose != null && currentWorldPose != null) {
            if (lastAbsoluteWorldPose.distance(currentWorldPose) >= 0.60
                    || lastAbsoluteWorldPose.rotationDegrees(currentWorldPose) >= 25.0) {
                return true;
            }
        }
        return false;
    }

    public synchronized void setWorldReference(double[] transform, int sourceMask) {
        mapFromWorld = new Transform(transform);
        source = sourceMask;
        pendingOutlierAlignment = null;
    }

    public synchronized void submitArFrame(long timestampNs, double[] pose) {
        if (!running) return;
        Transform world = new Transform(pose);
        if (!worldHistory.isEmpty() && timestampNs <= worldHistory.lastKey()) return;
        worldHistory.put(timestampNs, world);
        worldHistory.headMap(timestampNs - 30_000_000_000L, false).clear();
        if (mapFromWorld == null || mapId == null) return;
        double age = lastAbsolute == 0 ? 0 : Math.max(0, (timestampNs - lastAbsolute) / 1e9);
        publish(new Snapshot(timestampNs, mapFromWorld.times(world).m, inflateCovariance(covariance, age),
                source | ARCORE, Math.max(0.2, 0.95 - age * 0.015), version, 0, "TRACKING", mapId));
    }

    /**
     * 提交来自视觉地图或云锚点的绝对观测，结合时间戳在 worldHistory 中对齐并执行马氏门控与信息融合；
     * 若连续两次观测均偏离旧参考但彼此空间一致，自动触发重锚定自愈。
     */
    public synchronized boolean submitAbsoluteObservation(long timestampNs, double[] pose, double[] uncertainty,
                                                          int sourceMask, double innovation) {
        if (!running || timestampNs < lastAbsolute) return false;
        if (mapId == null) mapId = "default";
        Transform absolute = new Transform(pose);
        Transform world = worldPoseAt(timestampNs);
        if (world == null) return false;

        double[] checked = uncertainty == null ? diagonal(0.01) : uncertainty.clone();
        if (checked.length != 36) throw new IllegalArgumentException("协方差必须为 6x6");
        for (double v : checked) if (!Double.isFinite(v)) throw new IllegalArgumentException("协方差包含无效数值");
        if (!Double.isFinite(innovation)) return false;

        Transform candidateAlignment = absolute.times(world.inverse());
        double effectiveInnovation = innovation;

        if (mapFromWorld != null) {
            double ageSec = lastAbsolute == 0 ? 0 : Math.max(0, (timestampNs - lastAbsolute) / 1e9);
            double[] priorCov = inflateCovariance(covariance, ageSec);
            Transform predicted = mapFromWorld.times(world);
            double[] xi = SE3Fusion.log(predicted.inverse().times(absolute));
            double[] covSum = SE3Fusion.add6x6(priorCov, checked);
            double computedD2 = SE3Fusion.mahalanobisDistSq(xi, SE3Fusion.invert6x6(covSum));
            if (effectiveInnovation <= 0) {
                effectiveInnovation = computedD2;
            }
            boolean isStale = lastAbsolute > 0 && (timestampNs - lastAbsolute) > STALE_OBSERVATION_NS;
            if (!isStale && effectiveInnovation > 16.0) {
                // 连续一致离群自愈：若连续两次观测在 5 秒内彼此一致（< 0.25m 且 < 10°），认为旧参考已漂移并自动重锚定
                if (pendingOutlierAlignment != null
                        && (timestampNs - pendingOutlierNs) <= OUTLIER_RECOVERY_WINDOW_NS
                        && pendingOutlierAlignment.distance(candidateAlignment) < 0.25
                        && pendingOutlierAlignment.rotationDegrees(candidateAlignment) < 10.0) {
                    mapFromWorld = candidateAlignment;
                    covariance = checked;
                    source = sourceMask;
                    pendingOutlierAlignment = null;
                    effectiveInnovation = 0.0;
                } else {
                    pendingOutlierAlignment = candidateAlignment;
                    pendingOutlierNs = timestampNs;
                    return false;
                }
            } else if (isStale) {
                mapFromWorld = candidateAlignment;
                covariance = checked;
                pendingOutlierAlignment = null;
                source = source | sourceMask;
            } else {
                pendingOutlierAlignment = null;
                List<SE3Fusion.CandidatePose> pair = List.of(
                        new SE3Fusion.CandidatePose(candidateAlignment, checked, 1),
                        new SE3Fusion.CandidatePose(mapFromWorld, priorCov, 1));
                SE3Fusion.FusionResult fused = SE3Fusion.fuse(pair, 16.0);
                if (fused != null && fused.contributingCount() >= 2) {
                    mapFromWorld = fused.pose();
                    covariance = fused.covariance6x6();
                } else {
                    mapFromWorld = candidateAlignment;
                    covariance = checked;
                }
                source = source | sourceMask;
            }
        } else {
            if (effectiveInnovation > 16.0) return false;
            mapFromWorld = candidateAlignment;
            covariance = checked;
            source = sourceMask;
            pendingOutlierAlignment = null;
        }

        lastAbsolute = timestampNs;
        lastAbsoluteWorldPose = world;
        var newest = worldHistory.lastEntry();
        long outputTimestamp = newest == null ? timestampNs : newest.getKey();
        Transform outputWorld = newest == null ? Transform.identity() : newest.getValue();
        double confidence = Math.max(0.5, Math.min(0.99, 0.96 - Math.min(0.35, effectiveInnovation * 0.02)));
        publish(new Snapshot(outputTimestamp, mapFromWorld.times(outputWorld).m, covariance,
                source | ARCORE, confidence, version, effectiveInnovation, "LOCALIZED", mapId));
        return true;
    }

    public synchronized Snapshot latest() { return latest; }

    /** 按时间戳查询地图坐标快照：支持前后帧 SE(3) 插值时间对齐，超出插值窗回退至最近有效帧。 */
    public synchronized Snapshot at(long timestampNs) {
        Snapshot exact = history.get(timestampNs);
        if (exact != null) return exact;
        var floor = history.floorEntry(timestampNs);
        var ceil = history.ceilingEntry(timestampNs);
        if (floor != null && ceil != null) {
            long span = ceil.getKey() - floor.getKey();
            if (span > 0 && span <= MAX_INTERP_GAP_NS
                    && Objects.equals(floor.getValue().mapId(), ceil.getValue().mapId())
                    && floor.getValue().referenceVersion() == ceil.getValue().referenceVersion()) {
                double alpha = (double) (timestampNs - floor.getKey()) / span;
                Transform interp = Transform.interpolate(
                        new Transform(floor.getValue().mapFromCamera()),
                        new Transform(ceil.getValue().mapFromCamera()), alpha);
                Snapshot base = floor.getValue();
                return new Snapshot(timestampNs, interp.m, base.covariance6x6(),
                        base.sourceMask(), base.confidence(), base.referenceVersion(),
                        base.innovation(), base.status(), base.mapId());
            }
        }
        return floor == null ? null : floor.getValue();
    }

    public void subscribe(Consumer<Snapshot> listener) {
        listeners.add(Objects.requireNonNull(listener));
        Snapshot value = latest();
        if (value != null) listener.accept(value);
    }

    public void unsubscribe(Consumer<Snapshot> listener) { listeners.remove(listener); }
    public synchronized void resetReference() { clearReference(); }
    public synchronized void trackingLost() { latest = null; history.clear(); }

    private Transform worldPoseAt(long timestampNs) {
        if (worldHistory.isEmpty()) return Transform.identity();
        Transform exact = worldHistory.get(timestampNs);
        if (exact != null) return exact;
        var floor = worldHistory.floorEntry(timestampNs);
        var ceil = worldHistory.ceilingEntry(timestampNs);
        if (floor != null && ceil != null) {
            long span = ceil.getKey() - floor.getKey();
            if (span > 0 && span <= MAX_INTERP_GAP_NS) {
                double alpha = (double) (timestampNs - floor.getKey()) / span;
                return Transform.interpolate(floor.getValue(), ceil.getValue(), alpha);
            }
        }
        if (floor != null && Math.abs(timestampNs - floor.getKey()) <= MAX_NEAREST_GAP_NS) {
            return floor.getValue();
        }
        if (ceil != null && Math.abs(ceil.getKey() - timestampNs) <= MAX_NEAREST_GAP_NS) {
            return ceil.getValue();
        }
        return null;
    }

    private static double[] inflateCovariance(double[] base, double ageSeconds) {
        double[] out = base.clone();
        double driftTrans = ageSeconds * 0.0004;
        double driftRot = ageSeconds * 0.0001;
        out[0] += driftTrans; out[7] += driftTrans; out[14] += driftTrans;
        out[21] += driftRot; out[28] += driftRot; out[35] += driftRot;
        return out;
    }

    private void clearReference() {
        latest = null;
        mapFromWorld = null;
        lastAbsolute = 0;
        lastAbsoluteWorldPose = null;
        pendingOutlierAlignment = null;
        pendingOutlierNs = 0;
        source = 0;
        covariance = diagonal(0.01);
        worldHistory.clear();
        history.clear();
    }

    private void publish(Snapshot value) {
        latest = value;
        history.put(value.timestampNs(), value);
        while (history.size() > 600) history.pollFirstEntry();
        for (Consumer<Snapshot> listener : listeners) listener.accept(value);
    }

    public static double[] diagonal(double variance) {
        double[] matrix = new double[36];
        for (int i = 0; i < 6; i++) matrix[i * 6 + i] = variance;
        return matrix;
    }
}
