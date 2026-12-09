package com.arfind.lab.feature;

import android.content.Context;
import android.content.SharedPreferences;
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

/** 单次在途推理与代次校验，支持先验加速定位、地图新建/版本升级扫描与后端持久化。 */
public final class VisualCoordinator implements AutoCloseable {
    private static final String PREF_NAME = "arfind";
    private static final String KEY_BACKEND = "inference_backend";

    private final Context context;
    private final VisualMapStore store;
    private final AbsolutePoseService poses;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile long generation;
    private volatile boolean closed, scanning;
    private volatile String status = "请选择地图或开始扫描";
    private volatile int frameCount, pointCount;
    private volatile String targetMapName = "室内地图";
    private volatile String activeMapId;
    private MapData map;
    private int version = 1;
    private LightGlueEngine engine;
    private Localizer localizer;
    private volatile LightGlueEngine.Backend backend;

    public VisualCoordinator(Context context, VisualMapStore store, AbsolutePoseService poses) {
        this.context = context.getApplicationContext();
        this.store = store;
        this.poses = poses;
        this.backend = loadSavedBackend(this.context);
    }

    private static LightGlueEngine.Backend loadSavedBackend(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String saved = prefs.getString(KEY_BACKEND, LightGlueEngine.Backend.CPU.name());
            return LightGlueEngine.Backend.valueOf(saved);
        } catch (Exception ignored) {
            return LightGlueEngine.Backend.CPU;
        }
    }

    public String status() { return status; }
    public int frameCount() { return frameCount; }
    public int pointCount() { return pointCount; }
    public boolean scanning() { return scanning; }
    public boolean busy() { return busy.get(); }
    public LightGlueEngine.Backend backend() { return backend; }
    public String activeMapName() { return targetMapName; }
    public String activeMapId() { return activeMapId; }
    public boolean ready() { return !closed && !busy.get() && (scanning || frameCount > 0); }
    public void cancelPending() { generation++; }

    public void select(SpatialMap selected) {
        long token = ++generation;
        scanning = false;
        frameCount = 0;
        pointCount = 0;
        activeMapId = selected.id();
        targetMapName = selected.name();
        poses.selectMap(selected.id(), selected.coordinateVersion());
        worker.execute(() -> {
            try {
                if (selected.assetPath() == null || selected.assetPath().isBlank()) {
                    throw new IllegalStateException("该地图尚未绑定本地视觉资产文件");
                }
                MapData loaded = store.load(selected.assetPath());
                if (!loaded.id.equals(selected.id())) throw new IllegalStateException("地图文件标识不一致");
                if (token != generation) return;
                map = loaded;
                version = selected.coordinateVersion();
                frameCount = map.frames.size();
                pointCount = map.pointCount();
                status = "地图“" + selected.name() + "”已加载，请对准原收纳区域";
            } catch (Exception e) {
                if (token == generation) status = "地图加载失败：" + e.getMessage();
            }
        });
    }

    public void begin() {
        begin(null, "室内地图");
    }

    /** 开始新地图扫描或对已有地图重扫升级坐标版本（递增 coordinateVersion）。 */
    public void begin(SpatialMap existingOrNull, String mapName) {
        long token = ++generation;
        scanning = true;
        frameCount = 0;
        pointCount = 0;
        poses.resetReference();
        String resolvedName = (mapName != null && !mapName.isBlank())
                ? mapName.trim()
                : (existingOrNull != null ? existingOrNull.name() : "室内地图");
        targetMapName = resolvedName;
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
            status = "扫描“" + resolvedName + "”(v" + version + ")：请缓慢横向移动，至少采集 3 帧";
        });
    }

    public void cancelScan() {
        generation++;
        scanning = false;
        frameCount = 0;
        pointCount = 0;
        status = "已取消扫描";
    }

    public void setBackend(LightGlueEngine.Backend value) {
        generation++;
        backend = value;
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_BACKEND, value.name()).apply();
        worker.execute(() -> {
            closeEngine();
            status = "推理后端已切换：" + value.name();
        });
    }

    private void initialize() throws Exception {
        if (engine != null) return;
        if (!OpenCVLoader.initLocal()) throw new IllegalStateException("OpenCV 初始化失败");
        engine = new LightGlueEngine(context, backend);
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
                initialize();
                if (scanning) {
                    if (map.frames.size() >= MapCodec.MAX_KEYFRAMES) {
                        status = "已达 " + MapCodec.MAX_KEYFRAMES + " 帧上限，请点击完成保存地图";
                        return;
                    }
                    if (!map.frames.isEmpty()
                            && map.frames.get(map.frames.size() - 1).mapFromCamera.distance(observation.worldFromCamera) < 0.08) {
                        status = "请缓慢横向移动至少 8 厘米（当前 " + frameCount + " 帧）";
                        return;
                    }
                    localizer.addKeyframe(map, observation, observation.worldFromCamera, p -> {});
                    accepted = true;
                    frameCount = map.frames.size();
                    pointCount = map.pointCount();
                    status = "已采集 " + frameCount + " 帧 · " + pointCount + " 个空间点";
                } else {
                    AbsolutePoseService.Snapshot prior = poses.latest();
                    var result = localizer.locate(map, observation, prior, () -> token != generation, p -> {});
                    if (token == generation) {
                        boolean ok = result != null && poses.submitAbsoluteObservation(
                                observation.timestampNs, result.mapFromCamera.m,
                                result.covariance6x6, AbsolutePoseService.VISUAL, 0);
                        status = ok
                                ? "视觉定位成功 · 内点 " + result.inliers + " · RMS " + String.format(java.util.Locale.US, "%.2f px", result.reprojectionRms)
                                : "尚未匹配，请缓慢移动对准收纳区";
                    }
                }
            } catch (Exception e) {
                if (token == generation) status = "视觉处理失败：" + e.getMessage();
            } finally {
                captured.accept(accepted && token == generation);
                busy.set(false);
            }
        });
    }

    public void finish(List<Transform> anchorPoses, Consumer<SpatialMap> saved) {
        finish(anchorPoses, null, saved, err -> {});
    }

    public void finish(List<Transform> anchorPoses, String cloudAnchorId,
                       Consumer<SpatialMap> saved, Consumer<String> onError) {
        if (!scanning || !busy.compareAndSet(false, true)) {
            onError.accept("当前没有正在进行的扫描，或正在处理上一帧");
            return;
        }
        long token = generation;
        worker.execute(() -> {
            try {
                initialize();
                if (map == null || map.frames.size() < 3) {
                    throw new IllegalStateException("请至少采集 3 个不同视角（当前 " + (map == null ? 0 : map.frames.size()) + " 帧）");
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
                    throw new IllegalStateException("空间点不足（" + refined.pointCount() + "/30），请增加重叠视角后重试");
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
                double quality = Math.min(1.0, pointCount / 300.0) * Math.min(1.0, frameCount / 6.0);
                SpatialMap record = new SpatialMap(map.id, targetMapName, version, frameCount, pointCount,
                        quality, asset,
                        (refined.cloudAnchorId == null || refined.cloudAnchorId.isBlank()) ? null : refined.cloudAnchorId,
                        map.createdWallMs, System.currentTimeMillis());
                poses.selectMap(record.id(), record.coordinateVersion());
                status = "地图“" + record.name() + "”(v" + record.coordinateVersion() + ") 已保存";
                saved.accept(record);
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "地图保存失败" : e.getMessage();
                if (token == generation) status = "保存失败：" + msg;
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
