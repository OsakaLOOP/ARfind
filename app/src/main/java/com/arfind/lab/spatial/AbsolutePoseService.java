package com.arfind.lab.spatial;

import com.arfind.lab.vision.SE3Fusion;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 绝对空间位姿服务：
 * - 原生数组环形缓冲（零 Long 装箱、零 TreeMap 节点分配、O(1) 写入与 O(log N) 二分检索）；
 * - 内部 Snapshot 零冗余 clone 构造（对外仍保持防御性拷贝语义不变）；
 * - 单步 SE(3) 时间对齐与切空间信息矩阵多源融合（消除重复对数映射与协方差求逆）；
 * - 连续一致离群自愈机制（防止误锁或大幅漂移导致永久拒收）；
 * - 按运动位移/转角与置信度驱动自适应视觉校验，兼顾 60fps 流畅度与低功耗。
 */
public final class AbsolutePoseService {
    public static final int ARCORE = 1, VISUAL = 2, CLOUD = 4;

    public enum SignalLevel { NONE, SEARCHING, GOOD, EXCELLENT }

    private static final long MAX_INTERP_GAP_NS = 500_000_000L;
    private static final long MAX_NEAREST_GAP_NS = 250_000_000L;
    private static final long WORLD_RETENTION_NS = 30_000_000_000L;
    private static final long STALE_OBSERVATION_NS = 10_000_000_000L;
    private static final long OUTLIER_RECOVERY_WINDOW_NS = 5_000_000_000L;
    private static final long STEADY_REFRESH_INTERVAL_NS = 4_000_000_000L;
    private static final double REFRESH_DIST_SQ = 0.60 * 0.60;
    private static final double OUTLIER_DIST_SQ = 0.25 * 0.25;

    private static final int WORLD_CAP = 2048;
    private static final int WORLD_MASK = WORLD_CAP - 1;
    private static final int HISTORY_CAP = 600;

    /**
     * 位姿快照（与原 record 完全保持一致的 API 与对外防御性拷贝语义，但内部发布免除双倍数组 clone）。
     */
    public static final class Snapshot {
        private final long timestampNs;
        final double[] mapFromCamera;
        final double[] covariance6x6;
        private final int sourceMask;
        private final double confidence;
        private final long referenceVersion;
        private final double innovation;
        private final String status;
        private final String mapId;

        public Snapshot(long timestampNs, double[] mapFromCamera, double[] covariance6x6,
                        int sourceMask, double confidence, long referenceVersion,
                        double innovation, String status, String mapId) {
            this(true, timestampNs, mapFromCamera.clone(), covariance6x6.clone(),
                    sourceMask, confidence, referenceVersion, innovation, status, mapId);
        }

        private Snapshot(boolean trusted, long timestampNs, double[] mapFromCamera, double[] covariance6x6,
                         int sourceMask, double confidence, long referenceVersion,
                         double innovation, String status, String mapId) {
            this.timestampNs = timestampNs;
            this.mapFromCamera = mapFromCamera;
            this.covariance6x6 = covariance6x6;
            this.sourceMask = sourceMask;
            this.confidence = confidence;
            this.referenceVersion = referenceVersion;
            this.innovation = innovation;
            this.status = status;
            this.mapId = mapId;
        }

        static Snapshot ofTrusted(long timestampNs, double[] mapFromCamera, double[] covariance6x6,
                                  int sourceMask, double confidence, long referenceVersion,
                                  double innovation, String status, String mapId) {
            return new Snapshot(true, timestampNs, mapFromCamera, covariance6x6,
                    sourceMask, confidence, referenceVersion, innovation, status, mapId);
        }

        public long timestampNs() { return timestampNs; }
        public double[] mapFromCamera() { return mapFromCamera.clone(); }
        public double[] covariance6x6() { return covariance6x6.clone(); }
        public int sourceMask() { return sourceMask; }
        public double confidence() { return confidence; }
        public long referenceVersion() { return referenceVersion; }
        public double innovation() { return innovation; }
        public String status() { return status; }
        public String mapId() { return mapId; }
    }

    private final long[] worldTs = new long[WORLD_CAP];
    private final Transform[] worldPoses = new Transform[WORLD_CAP];
    private int worldHead, worldSize;

    private final long[] histTs = new long[HISTORY_CAP];
    private final Snapshot[] histSnaps = new Snapshot[HISTORY_CAP];
    private int histHead, histSize;

    private final List<Consumer<Snapshot>> listeners = new CopyOnWriteArrayList<>();
    private final double[] xiScratch = new double[6];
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

    public synchronized boolean needsVisualRefresh(long nowNs, Transform currentWorldPose) {
        if (!running || mapFromWorld == null || latest == null) return true;
        if (latest.confidence() < 0.72) return true;
        if (lastAbsolute == 0 || (nowNs - lastAbsolute) >= STEADY_REFRESH_INTERVAL_NS) return true;
        if (lastAbsoluteWorldPose != null && currentWorldPose != null) {
            if (lastAbsoluteWorldPose.distanceSquared(currentWorldPose) >= REFRESH_DIST_SQ
                    || !lastAbsoluteWorldPose.isRotationLessThanDegrees(currentWorldPose, 25.0)) {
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
        if (worldSize > 0) {
            int lastIdx = (worldHead + worldSize - 1) & WORLD_MASK;
            if (timestampNs <= worldTs[lastIdx]) return;
        }
        Transform world = new Transform(pose);
        appendWorld(timestampNs, world);
        if (mapFromWorld == null || mapId == null) return;
        double age = lastAbsolute == 0 ? 0.0 : Math.max(0.0, (timestampNs - lastAbsolute) * 1e-9);
        double[] currentPose = Transform.timesRaw(mapFromWorld.m, world.m);
        double[] inflated = age == 0.0 ? covariance : inflateCovariance(covariance, age);
        publish(Snapshot.ofTrusted(timestampNs, currentPose, inflated,
                source | ARCORE, Math.max(0.2, 0.95 - age * 0.015), version, 0.0, "TRACKING", mapId));
    }

    public synchronized boolean submitAbsoluteObservation(long timestampNs, double[] pose, double[] uncertainty,
                                                          int sourceMask, double innovation) {
        if (!running || timestampNs < lastAbsolute) return false;
        if (mapId == null) mapId = "default";
        Transform absolute = new Transform(pose);
        Transform world = worldPoseAt(timestampNs);
        if (world == null) return false;

        double[] checked;
        if (uncertainty == null) {
            checked = diagonal(0.01);
        } else {
            if (uncertainty.length != 36) throw new IllegalArgumentException("协方差必须为 6x6");
            for (int i = 0; i < 36; i++) {
                if (!Double.isFinite(uncertainty[i])) throw new IllegalArgumentException("协方差包含无效数值");
            }
            checked = uncertainty.clone();
        }
        if (!Double.isFinite(innovation)) return false;

        Transform candidateAlignment = absolute.timesInverse(world);
        double effectiveInnovation = innovation;

        if (mapFromWorld != null) {
            double ageSec = lastAbsolute == 0 ? 0.0 : Math.max(0.0, (timestampNs - lastAbsolute) * 1e-9);
            double[] priorCov = ageSec == 0.0 ? covariance : inflateCovariance(covariance, ageSec);
            Transform predicted = mapFromWorld.times(world);
            SE3Fusion.logRelativeInto(predicted, absolute, xiScratch);
            double computedD2 = SE3Fusion.mahalanobisDistSqSum(xiScratch, priorCov, checked);
            if (effectiveInnovation <= 0.0) {
                effectiveInnovation = computedD2;
            }
            boolean isStale = lastAbsolute > 0 && (timestampNs - lastAbsolute) > STALE_OBSERVATION_NS;
            if (!isStale && effectiveInnovation > 16.0) {
                if (pendingOutlierAlignment != null
                        && (timestampNs - pendingOutlierNs) <= OUTLIER_RECOVERY_WINDOW_NS
                        && pendingOutlierAlignment.distanceSquared(candidateAlignment) < OUTLIER_DIST_SQ
                        && pendingOutlierAlignment.isRotationLessThanDegrees(candidateAlignment, 10.0)) {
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
                SE3Fusion.FusionResult fused = SE3Fusion.fusePair(
                        candidateAlignment, checked, mapFromWorld, priorCov, 16.0);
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
        long outputTimestamp;
        double[] outputPose;
        if (worldSize == 0) {
            outputTimestamp = timestampNs;
            outputPose = mapFromWorld.m;
        } else {
            int lastIdx = (worldHead + worldSize - 1) & WORLD_MASK;
            outputTimestamp = worldTs[lastIdx];
            outputPose = Transform.timesRaw(mapFromWorld.m, worldPoses[lastIdx].m);
        }
        double confidence = Math.max(0.5, Math.min(0.99, 0.96 - Math.min(0.35, effectiveInnovation * 0.02)));
        publish(Snapshot.ofTrusted(outputTimestamp, outputPose, covariance,
                source | ARCORE, confidence, version, effectiveInnovation, "LOCALIZED", mapId));
        return true;
    }

    public synchronized Snapshot latest() { return latest; }

    public synchronized Snapshot at(long timestampNs) {
        if (histSize == 0) return null;
        int lo = 0, hi = histSize - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int idx = (histHead + mid) % HISTORY_CAP;
            long t = histTs[idx];
            if (t == timestampNs) return histSnaps[idx];
            if (t < timestampNs) lo = mid + 1;
            else hi = mid - 1;
        }
        if (hi < 0) return null;
        Snapshot floorSnap = histSnaps[(histHead + hi) % HISTORY_CAP];
        long floorT = histTs[(histHead + hi) % HISTORY_CAP];
        if (lo < histSize) {
            Snapshot ceilSnap = histSnaps[(histHead + lo) % HISTORY_CAP];
            long ceilT = histTs[(histHead + lo) % HISTORY_CAP];
            long span = ceilT - floorT;
            if (span > 0 && span <= MAX_INTERP_GAP_NS
                    && Objects.equals(floorSnap.mapId, ceilSnap.mapId)
                    && floorSnap.referenceVersion == ceilSnap.referenceVersion) {
                double alpha = (double) (timestampNs - floorT) / span;
                Transform interp = Transform.interpolate(
                        Transform.ofTrusted(floorSnap.mapFromCamera),
                        Transform.ofTrusted(ceilSnap.mapFromCamera), alpha);
                return Snapshot.ofTrusted(timestampNs, interp.m, floorSnap.covariance6x6,
                        floorSnap.sourceMask, floorSnap.confidence, floorSnap.referenceVersion,
                        floorSnap.innovation, floorSnap.status, floorSnap.mapId);
            }
        }
        return floorSnap;
    }

    public void subscribe(Consumer<Snapshot> listener) {
        listeners.add(Objects.requireNonNull(listener));
        Snapshot value = latest();
        if (value != null) listener.accept(value);
    }

    public void unsubscribe(Consumer<Snapshot> listener) { listeners.remove(listener); }
    public synchronized void resetReference() { clearReference(); }
    public synchronized void trackingLost() { latest = null; clearHistory(); }

    private void appendWorld(long timestampNs, Transform pose) {
        if (worldSize == WORLD_CAP) {
            worldPoses[worldHead] = null;
            worldHead = (worldHead + 1) & WORLD_MASK;
            worldSize--;
        }
        int tail = (worldHead + worldSize) & WORLD_MASK;
        worldTs[tail] = timestampNs;
        worldPoses[tail] = pose;
        worldSize++;

        long cutoff = timestampNs - WORLD_RETENTION_NS;
        while (worldSize > 1 && worldTs[worldHead] < cutoff) {
            worldPoses[worldHead] = null;
            worldHead = (worldHead + 1) & WORLD_MASK;
            worldSize--;
        }
    }

    private Transform worldPoseAt(long timestampNs) {
        if (worldSize == 0) return Transform.identity();
        int lo = 0, hi = worldSize - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int idx = (worldHead + mid) & WORLD_MASK;
            long t = worldTs[idx];
            if (t == timestampNs) return worldPoses[idx];
            if (t < timestampNs) lo = mid + 1;
            else hi = mid - 1;
        }
        if (hi >= 0 && lo < worldSize) {
            int fIdx = (worldHead + hi) & WORLD_MASK;
            int cIdx = (worldHead + lo) & WORLD_MASK;
            long span = worldTs[cIdx] - worldTs[fIdx];
            if (span > 0 && span <= MAX_INTERP_GAP_NS) {
                double alpha = (double) (timestampNs - worldTs[fIdx]) / span;
                return Transform.interpolate(worldPoses[fIdx], worldPoses[cIdx], alpha);
            }
        }
        if (hi >= 0) {
            int fIdx = (worldHead + hi) & WORLD_MASK;
            if (Math.abs(timestampNs - worldTs[fIdx]) <= MAX_NEAREST_GAP_NS) {
                return worldPoses[fIdx];
            }
        }
        if (lo < worldSize) {
            int cIdx = (worldHead + lo) & WORLD_MASK;
            if (Math.abs(worldTs[cIdx] - timestampNs) <= MAX_NEAREST_GAP_NS) {
                return worldPoses[cIdx];
            }
        }
        return null;
    }

    private static double[] inflateCovariance(double[] base, double ageSeconds) {
        double[] out = base.clone();
        if (ageSeconds > 0.0) {
            double driftTrans = ageSeconds * 0.0004;
            double driftRot = ageSeconds * 0.0001;
            out[0] += driftTrans; out[7] += driftTrans; out[14] += driftTrans;
            out[21] += driftRot; out[28] += driftRot; out[35] += driftRot;
        }
        return out;
    }

    private void clearHistory() {
        Arrays.fill(histSnaps, null);
        histHead = 0;
        histSize = 0;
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
        Arrays.fill(worldPoses, null);
        worldHead = 0;
        worldSize = 0;
        clearHistory();
    }

    private void publish(Snapshot value) {
        latest = value;
        long ts = value.timestampNs;
        if (histSize > 0) {
            int lastIdx = (histHead + histSize - 1) % HISTORY_CAP;
            if (histTs[lastIdx] == ts) {
                histSnaps[lastIdx] = value;
            } else {
                appendHistory(ts, value);
            }
        } else {
            appendHistory(ts, value);
        }
        if (!listeners.isEmpty()) {
            for (Consumer<Snapshot> listener : listeners) listener.accept(value);
        }
    }

    private void appendHistory(long ts, Snapshot value) {
        if (histSize == HISTORY_CAP) {
            histSnaps[histHead] = value;
            histTs[histHead] = ts;
            histHead = (histHead + 1) % HISTORY_CAP;
        } else {
            int tail = (histHead + histSize) % HISTORY_CAP;
            histTs[tail] = ts;
            histSnaps[tail] = value;
            histSize++;
        }
    }

    public static double[] diagonal(double variance) {
        double[] matrix = new double[36];
        matrix[0] = variance;
        matrix[7] = variance;
        matrix[14] = variance;
        matrix[21] = variance;
        matrix[28] = variance;
        matrix[35] = variance;
        return matrix;
    }
}
