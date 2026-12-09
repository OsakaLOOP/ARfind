package com.arfind.lab.feature;

import android.content.Context;
import com.arfind.lab.data.AppPreferences;
import com.arfind.lab.data.VisualMapStore;
import com.arfind.lab.domain.SpatialMap;
import com.arfind.lab.spatial.*;
import com.arfind.lab.vision.*;
import com.arfind.lab.vision.model.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.opencv.android.OpenCVLoader;

/**
 * 视觉空间记忆协调器：
 * - 后台静默预热模型引擎，消除首次识别冷启动卡顿；
 * - 接入帧质量门控，自动过滤暗光与运动模糊帧并给出自然语言引导；
 * - 面向用户输出“空间覆盖度（0–100%）与行动指引”，绝不暴露帧数、点数、RMS 等内部实现指标；
 * - 稳态高精度定位时静默增量扩充新视角关键帧，越用越准。
 */
public final class VisualCoordinator implements AutoCloseable {
    public record ScanGuidance(int coveragePercent, boolean readyToFinish, String hint) {}

    private static final long ENRICH_COOLDOWN_MS = 15_000L;

    private final Context context;
    private final VisualMapStore store;
    private final AbsolutePoseService poses;
    private final AppPreferences prefs;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "arfind-vision");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile long generation;
    private volatile boolean closed, scanning;
    private volatile String status = "尚未选择房间空间";
    private volatile int frameCount, pointCount;
    private volatile int coveragePercent;
    private volatile boolean readyToFinish;
    private volatile String targetMapName = "我的房间";
    private volatile String activeMapId;
    private volatile String performanceMode;
    private volatile LightGlueEngine.Backend backend = LightGlueEngine.Backend.AUTO;
    private long lastEnrichWallMs;
    private MapData map;
    private int version = 1;
    private LightGlueEngine engine;
    private Localizer localizer;

    public VisualCoordinator(Context context, VisualMapStore store, AbsolutePoseService poses) {
        this.context = context.getApplicationContext();
        this.store = store;
        this.poses = poses;
        this.prefs = new AppPreferences(this.context);
        this.performanceMode = prefs.performanceMode();
    }

    /** 后台静默预热视觉模型，避免用户首次进入 AR 时冷启动卡顿。 */
    public void warmUp() {
        if (closed) return;
        worker.execute(() -> {
            try {
                initialize();
            } catch (Exception ignored) {}
        });
    }

    public String status() { return status; }
    public int frameCount() { return frameCount; }
    public int pointCount() { return pointCount; }
    public boolean scanning() { return scanning; }
    public boolean busy() { return busy.get(); }
    public LightGlueEngine.Backend backend() { return backend; }
    public String performanceMode() { return performanceMode; }
    public String activeMapName() { return targetMapName; }
    public String activeMapId() { return activeMapId; }
    public boolean hasActiveMap() { return activeMapId != null && frameCount > 0; }
    public boolean ready() { return !closed && !busy.get() && (scanning || frameCount > 0); }
    public void cancelPending() { generation++; }

    public ScanGuidance scanGuidance() {
        return new ScanGuidance(coveragePercent, readyToFinish, status);
    }

    public void select(SpatialMap selected) {
        if (selected == null) return;
        long token = ++generation;
        scanning = false;
        frameCount = 0;
        pointCount = 0;
        coveragePercent = 0;
        readyToFinish = false;
        activeMapId = selected.id();
        targetMapName = selected.name();
        prefs.setLastActiveMapId(selected.id());
        poses.selectMap(selected.id(), selected.coordinateVersion());
        status = "正在载入“" + selected.name() + "”…";
        worker.execute(() -> {
            try {
                if (selected.assetPath() == null || selected.assetPath().isBlank()) {
                    throw new IllegalStateException("该房间尚未建立空间记忆");
                }
                MapData loaded = store.load(selected.assetPath());
                if (!loaded.id.equals(selected.id())) throw new IllegalStateException("房间记忆数据不匹配");
                if (token != generation) return;
                map = loaded;
                version = selected.coordinateVersion();
                frameCount = map.frames.size();
                pointCount = map.pointCount();
                status = "请缓慢环顾“" + selected.name() + "”完成识别";
            } catch (Exception e) {
                if (token == generation) status = "无法载入该房间，建议重新扫描";
            }
        });
    }

    public void begin() {
        begin(null, "我的房间");
    }

    /** 开始新房间扫描或对已有房间更新空间记忆。 */
    public void begin(SpatialMap existingOrNull, String mapName) {
        long token = ++generation;
        scanning = true;
        frameCount = 0;
        pointCount = 0;
        coveragePercent = 0;
        readyToFinish = false;
        poses.resetReference();
        String resolvedName = (mapName != null && !mapName.isBlank())
                ? mapName.trim()
                : (existingOrNull != null ? existingOrNull.name() : "我的房间");
        targetMapName = resolvedName;
        status = "请缓慢移动并环顾“" + resolvedName + "”";
        worker.execute(() -> {
            if (token != generation) return;
            map = new MapData();
            if (existingOrNull != null) {
                map.id = existingOrNull.id();
                version = existingOrNull.coordinateVersion() + 1;
            } else {
                version = 1;
            }
            activeMapId = map.id;
            map.createdWallMs = System.currentTimeMillis();
        });
    }

    public void cancelScan() {
        generation++;
        scanning = false;
        frameCount = 0;
        pointCount = 0;
        coveragePercent = 0;
        readyToFinish = false;
        status = "已取消扫描";
    }

    public void setPerformanceMode(String mode) {
        generation++;
        performanceMode = mode == null ? AppPreferences.MODE_AUTO : mode;
        prefs.setPerformanceMode(performanceMode);
        worker.execute(() -> {
            closeEngine();
            try {
                initialize();
            } catch (Exception ignored) {}
        });
    }

    public void setBackend(LightGlueEngine.Backend value) {
        generation++;
        backend = value == null ? LightGlueEngine.Backend.AUTO : value;
        worker.execute(this::closeEngine);
    }

    private void initialize() throws Exception {
        if (engine != null) return;
        if (!OpenCVLoader.initLocal()) throw new IllegalStateException("视觉组件初始化失败");
        LightGlueEngine.Configuration cfg = (backend != LightGlueEngine.Backend.AUTO)
                ? LightGlueEngine.defaultConfiguration(backend)
                : LightGlueEngine.forPerformanceMode(performanceMode);
        engine = new LightGlueEngine(context, cfg, null);
        localizer = new Localizer(engine);
    }

    public void submit(Observation observation, Consumer<Boolean> captured) {
        if (closed || !busy.compareAndSet(false, true)) {
            captured.accept(false);
            return;
        }
        long token = generation;
        worker.execute(() -> {
            boolean accepted = false;
            try {
                if (token != generation || map == null) return;
                FrameQualityAnalyzer.Assessment quality = FrameQualityAnalyzer.assess(observation);
                if (!quality.usable()) {
                    if (scanning && !quality.userHint().isEmpty()) {
                        status = quality.userHint();
                    }
                    return;
                }

                initialize();
                if (scanning) {
                    if (map.frames.size() >= MapCodec.MAX_KEYFRAMES) {
                        coveragePercent = 100;
                        readyToFinish = true;
                        status = "空间记忆已覆盖充分，点击“完成建立”即可使用";
                        return;
                    }
                    if (!Localizer.shouldAcceptKeyframe(map, observation.worldFromCamera)) {
                        status = readyToFinish
                                ? "已覆盖良好，可继续环顾其他角落或点击完成"
                                : "请继续缓慢移动或转动镜头，覆盖更多区域";
                        return;
                    }
                    localizer.addKeyframe(map, observation, observation.worldFromCamera, p -> {});
                    accepted = true;
                    frameCount = map.frames.size();
                    pointCount = map.pointCount();
                    updateScanProgress();
                } else {
                    AbsolutePoseService.Snapshot prior = poses.latest();
                    long budget = (prior != null && prior.confidence() >= 0.55)
                            ? Localizer.STEADY_VERIFY_BUDGET_MS
                            : Localizer.DEFAULT_RELOCALIZE_BUDGET_MS;
                    Localizer.LocateOutcome outcome = localizer.locateWithFeatures(
                            map, observation, prior, budget, () -> token != generation, p -> {});
                    if (token == generation) {
                        Geometry.Solution result = outcome == null ? null : outcome.solution();
                        boolean ok = result != null && poses.submitAbsoluteObservation(
                                observation.timestampNs, result.mapFromCamera.m,
                                result.covariance6x6, AbsolutePoseService.VISUAL, 0);
                        if (ok) {
                            status = "已精准识别当前房间";
                            // 稳态增量学习：在高精度定位时静默补充新视角，越用越准
                            long now = System.currentTimeMillis();
                            if (now - lastEnrichWallMs >= ENRICH_COOLDOWN_MS
                                    && localizer.tryEnrichMap(map, observation, outcome.queryFeatures(), result)) {
                                lastEnrichWallMs = now;
                                frameCount = map.frames.size();
                                pointCount = map.pointCount();
                                try {
                                    store.save(map, version);
                                } catch (Exception ignored) {}
                            }
                        } else if (poses.latest() == null) {
                            status = "正在识别“" + targetMapName + "”，请缓慢环顾四周";
                        }
                    }
                }
            } catch (Exception e) {
                if (token == generation && scanning) {
                    status = "画面处理中，请保持手机稳定";
                }
            } finally {
                captured.accept(accepted && token == generation);
                busy.set(false);
            }
        });
    }

    private void updateScanProgress() {
        double frameRatio = Math.min(1.0, frameCount / 10.0);
        double pointRatio = Math.min(1.0, pointCount / 220.0);
        coveragePercent = (int) Math.min(100, Math.round((frameRatio * 0.55 + pointRatio * 0.45) * 100));
        readyToFinish = frameCount >= 3 && pointCount >= 30;
        if (coveragePercent >= 85) {
            status = "覆盖很充分，点击“完成建立”即可开始标注";
        } else if (readyToFinish) {
            status = "已可完成建立，也可以继续环顾收纳区提升准确度";
        } else {
            status = "正在记住空间结构，请缓慢移动并扫过周围收纳区";
        }
    }

    public void finish(List<Transform> anchorPoses, Consumer<SpatialMap> saved) {
        finish(anchorPoses, null, saved, err -> {});
    }

    public void finish(List<Transform> anchorPoses, String cloudAnchorId,
                       Consumer<SpatialMap> saved, Consumer<String> onError) {
        if (!scanning || !busy.compareAndSet(false, true)) {
            onError.accept("正在处理当前画面，请稍等片刻再试");
            return;
        }
        long token = generation;
        worker.execute(() -> {
            try {
                initialize();
                if (map == null || map.frames.size() < 3) {
                    throw new IllegalStateException("记录范围还不够充分，请再缓慢移动拍几处不同角度");
                }
                List<Transform> resolvedPoses;
                if (anchorPoses != null && anchorPoses.size() == map.frames.size()) {
                    resolvedPoses = anchorPoses;
                } else {
                    resolvedPoses = new ArrayList<>(map.frames.size());
                    for (MapData.Keyframe kf : map.frames) {
                        resolvedPoses.add(kf.mapFromCamera);
                    }
                }
                MapData refined = localizer.refine(map, resolvedPoses, p -> {});
                if (refined.pointCount() < 30) {
                    throw new IllegalStateException("环境特征还不够丰富，请多扫几处有纹理的家具或柜体");
                }
                if (cloudAnchorId != null && !cloudAnchorId.isBlank()) {
                    refined.cloudAnchorId = cloudAnchorId.trim();
                }
                String asset = store.save(refined, version);
                if (token != generation) return;
                map = refined;
                scanning = false;
                frameCount = map.frames.size();
                pointCount = map.pointCount();
                coveragePercent = 100;
                readyToFinish = true;
                double quality = Math.min(1.0, pointCount / 300.0) * Math.min(1.0, frameCount / 6.0);
                SpatialMap record = new SpatialMap(map.id, targetMapName, version, frameCount, pointCount,
                        quality, asset,
                        (refined.cloudAnchorId == null || refined.cloudAnchorId.isBlank()) ? null : refined.cloudAnchorId,
                        map.createdWallMs, System.currentTimeMillis());
                prefs.setLastActiveMapId(record.id());
                poses.selectMap(record.id(), record.coordinateVersion());
                status = "“" + record.name() + "”空间记忆已建立";
                saved.accept(record);
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "空间记忆保存失败，请重试" : e.getMessage();
                if (token == generation) status = msg;
                onError.accept(msg);
            } finally {
                busy.set(false);
            }
        });
    }

    private void closeEngine() {
        if (localizer != null) localizer.close();
        if (engine != null) try { engine.close(); } catch (Exception ignored) {}
        localizer = null;
        engine = null;
    }

    @Override
    public void close() {
        closed = true;
        generation++;
        worker.execute(this::closeEngine);
        worker.shutdown();
    }
}
