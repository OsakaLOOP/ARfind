package com.arfind.lab.feature;

import android.content.Context;
import com.arfind.lab.data.VisualMapStore;
import com.arfind.lab.domain.SpatialMap;
import com.arfind.lab.spatial.*;
import com.arfind.lab.vision.*;
import com.arfind.lab.vision.model.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.opencv.android.OpenCVLoader;

/** 单次在途推理与代次校验，地图切换、暂停后丢弃过期结果。 */
public final class VisualCoordinator implements AutoCloseable {
    private final Context context;
    private final VisualMapStore store;
    private final AbsolutePoseService poses;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy=new AtomicBoolean();
    private volatile long generation;
    private volatile boolean closed, scanning;
    private volatile String status="请选择地图或开始扫描";
    private volatile int frameCount, pointCount;
    private MapData map;
    private int version=1;
    private LightGlueEngine engine;
    private Localizer localizer;
    private volatile LightGlueEngine.Backend backend=LightGlueEngine.Backend.CPU;
    public VisualCoordinator(Context context, VisualMapStore store, AbsolutePoseService poses) {
        this.context=context.getApplicationContext(); this.store=store; this.poses=poses;
    }
    public String status() { return status; }
    public int frameCount() { return frameCount; }
    public boolean scanning() { return scanning; }
    public boolean busy() { return busy.get(); }
    public boolean ready() { return !closed && !busy.get() && (scanning || frameCount>0); }
    public void cancelPending() { generation++; }
    public void select(SpatialMap selected) {
        long token=++generation; scanning=false; frameCount=0; poses.selectMap(selected.id(),selected.coordinateVersion());
        worker.execute(() -> {
            try {
                MapData loaded=store.load(selected.assetPath());
                if(!loaded.id.equals(selected.id())) throw new IllegalStateException("地图文件标识不一致");
                if(token!=generation) return;
                map=loaded; version=selected.coordinateVersion(); frameCount=map.frames.size(); pointCount=map.pointCount();
                status="地图已加载，请扫描原收纳区域";
            } catch(Exception e) { if(token==generation) status="地图加载失败："+e.getMessage(); }
        });
    }
    public void begin() {
        long token=++generation; scanning=true; frameCount=0; pointCount=0; poses.resetReference();
        worker.execute(() -> {
            if(token!=generation) return;
            map=new MapData(); map.createdWallMs=System.currentTimeMillis(); version=1;
            status="缓慢横向移动，采集至少三个视角";
        });
    }
    public void setBackend(LightGlueEngine.Backend value) {
        generation++; backend=value;
        worker.execute(() -> {
            closeEngine(); status="推理后端："+value;
        });
    }
    private void initialize() throws Exception {
        if(engine!=null) return;
        if(!OpenCVLoader.initLocal()) throw new IllegalStateException("OpenCV 初始化失败");
        engine=new LightGlueEngine(context,backend); localizer=new Localizer(engine);
    }
    public void submit(Observation observation, Consumer<Boolean> captured) {
        if(!busy.compareAndSet(false,true)) { captured.accept(false); return; }
        long token=generation;
        worker.execute(() -> {
            boolean accepted=false;
            try {
                if(token!=generation || map==null) return;
                initialize();
                if(scanning) {
                    if(map.frames.size()>=80) { status="已达 80 帧，请保存地图"; return; }
                    if(!map.frames.isEmpty() && map.frames.get(map.frames.size()-1).mapFromCamera.distance(observation.worldFromCamera)<0.08) {
                        status="请横向移动至少 8 厘米"; return;
                    }
                    localizer.addKeyframe(map,observation,observation.worldFromCamera,p -> {});
                    accepted=true; frameCount=map.frames.size(); pointCount=map.pointCount();
                    status="已采集 "+frameCount+" 帧 · "+pointCount+" 个空间点";
                } else {
                    var result=localizer.locate(map,observation,() -> token!=generation,p -> {});
                    if(token==generation) {
                        boolean ok=result!=null && poses.submitAbsoluteObservation(observation.timestampNs,result.mapFromCamera.m,
                                result.covariance6x6,AbsolutePoseService.VISUAL,0);
                        status=ok ? "视觉定位成功" : "尚未匹配，请换一个视角";
                    }
                }
            } catch(Exception e) { if(token==generation) status="视觉处理失败："+e.getMessage(); }
            finally { captured.accept(accepted && token==generation); busy.set(false); }
        });
    }
    public void finish(List<Transform> anchorPoses, Consumer<SpatialMap> saved) {
        if(!scanning || !busy.compareAndSet(false,true)) return;
        long token=generation;
        worker.execute(() -> {
            try {
                initialize();
                if(map==null || map.frames.size()<3) throw new IllegalStateException("请至少采集三个视角");
                MapData refined=localizer.refine(map,anchorPoses,p -> {});
                if(refined.pointCount()<30) throw new IllegalStateException("空间点不足，请增加重叠视角");
                String asset=store.save(refined,version);
                if(token!=generation) return;
                map=refined; scanning=false; pointCount=map.pointCount();
                double quality=Math.min(1,pointCount/300.0)*Math.min(1,frameCount/6.0);
                SpatialMap record=new SpatialMap(map.id,"室内地图",version,frameCount,pointCount,quality,asset,
                        null,map.createdWallMs,System.currentTimeMillis());
                status="地图已生成，正在保存";
                saved.accept(record);
            } catch(Exception e) { if(token==generation) status="保存失败："+e.getMessage(); }
            finally { busy.set(false); }
        });
    }
    private void closeEngine() {
        if(localizer!=null) localizer.close();
        if(engine!=null) try { engine.close(); } catch(Exception ignored) { }
        localizer=null; engine=null;
    }
    @Override public void close() { closed=true; generation++; worker.execute(this::closeEngine); worker.shutdown(); }
}
