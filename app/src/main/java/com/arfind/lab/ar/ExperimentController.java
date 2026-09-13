package com.arfind.lab.ar;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import com.arfind.lab.BuildConfig;
import com.arfind.lab.core.*;
import com.arfind.lab.io.*;
import com.arfind.lab.vision.*;
import com.google.ar.core.*;
import com.google.ar.core.exceptions.NotYetAvailableException;
import org.json.*;
import org.opencv.android.OpenCVLoader;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** 会话与命令在 GL 线程串行执行；推理及文件操作在单独工作线程串行执行。 */
public final class ExperimentController implements CameraRenderer.Listener {
    public enum State { LOADING, IDLE, MAPPING, FINALIZING, RECOVERING_REFERENCE, REFERENCE, RECALL, PROCESSING, HOSTING, EXPORTING, CLOSED }
    public interface Ui { void update(Snapshot snapshot); void message(String text); int rotation(); }
    public record Snapshot(String state,String detail,String metrics,String tracking,int keyframes,int points,
                           boolean ready,boolean idle,boolean mapping,boolean referenceAvailable,boolean cloudConfigured,
                           long remainingGapMs,float progress,boolean canReference,boolean canHost,
                           String performance,String computation,String geometry,boolean cameraPaused,boolean canPauseCamera) {}
    private final Context context;
    private final Ui ui;
    private final PerformanceMonitor performance;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->new Thread(r,"arfind-inference"));
    private final ExecutorService historyWorker=Executors.newSingleThreadExecutor(r->new Thread(r,"arfind-history"));
    private final ConcurrentLinkedQueue<Runnable> callbacks=new ConcurrentLinkedQueue<>();
    private final AtomicBoolean cancelled=new AtomicBoolean();
    private volatile boolean closed;
    private Session session;
    private Anchor origin,resolved;
    private HostCloudAnchorFuture hosting;
    private ResolveCloudAnchorFuture resolving;
    private MapData map;
    private JSONObject reference;
    private LightGlueEngine engine;
    private Localizer localizer;
    private volatile ExperimentStore store;
    private State state=State.LOADING;
    private boolean ready,workerBusy,finishMap,cloudMode;
    private String sessionId=UUID.randomUUID().toString(),originSession="";
    private String detail="正在加载模型与地图",metrics="",tracking="等待相机";
    private String cloudState="未请求",featureQuality="未知";
    private int keyframes,points,bootCount,trackingLost,unavailableImages,pointCloudCount;
    private long lastUiNs,lastFrameNs,lastCaptureNs,lastMapSampleNs,windowStartNs,operationStartNs;
    private long windowStartWall,windowEndWall,windowEndElapsed;
    private double fps;
    private Frame latestFrame;
    private Transform lastMapPose;
    private String trialId;
    private JSONObject trial;
    private JSONArray trace;
    private final List<Observation> observations=new ArrayList<>();
    private final List<TimedPose> cloudPoses=new ArrayList<>();
    private final List<Anchor> keyframeAnchors=new ArrayList<>();
    private Transform lastReferencePose;
    private ReferenceFrame referenceFrame;
    private boolean cameraPaused,finalGeometryFrozen;
    private String phase="初始化",geometryHud="",workUnit="";
    private int phaseCompleted,phaseTotal;
    private long phaseStarted=SystemClock.elapsedRealtime(),computeStarted;
    private JSONObject recoveryGeometry;
    private String referenceRequestId;
    public ExperimentController(Context context,Ui ui) {
        this.context=context.getApplicationContext(); this.ui=ui;
        performance=new PerformanceMonitor(this.context);
        bootCount=Settings.Global.getInt(context.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
        worker.execute(()->{
            try {
                if(!OpenCVLoader.initLocal()) throw new IOException("OpenCV 初始化失败");
                store=new ExperimentStore(context); recoverTrials();
                MapData loaded=store.loadMap(); JSONObject ref=loaded==null?null:store.loadReference(loaded.id);
                engine=new LightGlueEngine(context); localizer=new Localizer(engine);
                post(()->{ map=loaded; reference=ref; refreshCounts(); ready=true; state=State.IDLE; detail=map==null?"可以开始建图":"地图已加载"; });
            } catch(Exception e) { post(()->{ state=State.IDLE; detail="初始化失败："+error(e); ui.message(detail); }); }
        });
    }
    private void recoverTrials() throws Exception {
        File folder=new File(store.root,"trials"); File[] dirs=folder.listFiles(); if(dirs==null) return;
        for(File dir:dirs) {
            File result=new File(dir,"result.json"); if(!result.exists()) continue;
            JSONObject value=ExperimentStore.readJson(result);
            if(Set.of("capturing","processing","recovering_reference").contains(value.optString("status"))) {
                value.put("status","interrupted_process"); value.put("recovered_wall_ms",System.currentTimeMillis()); ExperimentStore.writeJson(result,value);
            }
        }
    }
    public void attachSession(Session newSession) { session=newSession; sessionId=UUID.randomUUID().toString(); latestFrame=null; tracking="等待跟踪"; }
    public Session session() { return session; }
    public boolean cameraActive() { return !cameraPaused; }
    public int rotation() { return ui.rotation(); }
    public void setCloudMode(boolean value) { if(state==State.IDLE) { cloudMode=value; detail=value?"Cloud Anchors 模式":"端侧 LightGlue 模式"; } }
    public boolean idle() { return state==State.IDLE; }
    /** 每次点击代表一轮独立实验；首轮建立基准，后续轮次执行跨时间召回。 */
    public void startExperiment() { if(reference==null) startReference(); else startRecall(); }
    public void startMap() {
        if(!requireIdleTracking()) return;
        performance.begin("mapping"); resetProgress("等待关键帧");
        detachOrigin(); reference=null; map=new MapData(); map.sessionId=sessionId; map.createdWallMs=System.currentTimeMillis();
        origin=session.createAnchor(latestFrame.getCamera().getPose()); originSession=sessionId;
        keyframes=0; points=0; lastMapPose=null; lastMapSampleNs=0; finishMap=false; cancelled.set(false);
        operationStartNs=SystemClock.elapsedRealtimeNanos(); state=State.MAPPING; detail="建图采集中"; metrics="";
    }
    public void stopMap() {
        if(state!=State.MAPPING) return;
        state=State.FINALIZING; finishMap=true; detail="正在完成地图";
        finalGeometryFrozen=false; computeStarted=SystemClock.elapsedRealtime(); resetProgress(workerBusy?"等待当前关键帧完成":"准备地图复算");
        if(!workerBusy) persistMap();
    }
    private void persistMap() {
        workerBusy=true; MapData saved=map;
        List<Transform> updatedPoses=new ArrayList<>();
        if(finishMap&&origin!=null&&origin.getTrackingState()==TrackingState.TRACKING&&keyframeAnchors.size()==map.frames.size()) {
            Transform mapFromWorld=FrameCapture.pose(origin.getPose()).inverse();
            for(Anchor anchor:keyframeAnchors) {
                if(anchor.getTrackingState()!=TrackingState.TRACKING) { updatedPoses.clear(); break; }
                updatedPoses.add(mapFromWorld.times(FrameCapture.pose(anchor.getPose())));
            }
        }
        detachKeyframeAnchors();
        finalGeometryFrozen=true;
        onProgress(new ComputeProgress("准备地图复算",0,saved.frames.size(),0,-1,-1,-1,-1,Double.NaN,Double.NaN));
        worker.execute(()->{
            try {
                MapData finalMap=updatedPoses.isEmpty()?saved:localizer.refine(saved,updatedPoses,this::onProgress);
                onProgress(new ComputeProgress("地图文件写入",0,1,0,-1,-1,-1,-1,Double.NaN,Double.NaN));
                long saveStart=SystemClock.elapsedRealtime();
                store.saveMap(finalMap);
                onProgress(new ComputeProgress("地图文件写入",1,1,SystemClock.elapsedRealtime()-saveStart,-1,-1,-1,-1,Double.NaN,Double.NaN));
                ExperimentStore.writeJson(new File(store.root,"maps/"+finalMap.id+"/performance.json"),performance.snapshot(true));
                post(()->{ map=finalMap; workerBusy=false; finishMap=false; refreshCounts(); state=State.IDLE; detail=points>=24?"地图已保存":"地图已保存，有效三维点不足"; completeProgress(); });
            }
            catch(Exception e) { post(()->{ workerBusy=false; finishMap=false; state=State.IDLE; detail="地图保存失败："+error(e); }); }
        });
    }
    public void startReference() {
        if(!requireIdleTracking()) return;
        if(map==null||points<24) { ui.message("地图有效三维点不足，请先完成建图"); return; }
        performance.begin("reference"); resetProgress("准备参考坐标"); recoveryGeometry=null;
        referenceRequestId=UUID.randomUUID().toString();
        referenceFrame=null;
        if(origin!=null&&originSession.equals(sessionId)&&origin.getTrackingState()==TrackingState.TRACKING) {
            referenceFrame=new ReferenceFrame(FrameCapture.pose(origin.getPose()).inverse());
            geometryHud="ARCore 参考 · 未执行几何匹配";
            beginWindow(State.REFERENCE); return;
        }
        try {
            Observation observation=FrameCapture.copy(latestFrame); state=State.RECOVERING_REFERENCE; detail="正在用已加载地图恢复参考位置"; workerBusy=true;
            cancelled.set(false);
            computeStarted=SystemClock.elapsedRealtime(); resetProgress("SuperPoint 特征提取");
            MapData recoveringMap=map; String recoveringSession=sessionId;
            String requestId=referenceRequestId; long requestWall=System.currentTimeMillis();
            worker.execute(()->{
                try {
                    saveRecovery(requestId,recoveringMap.id,recoveringSession,requestWall,"recovering_reference",false,null);
                    Geometry.Solution solution=localizer.locate(recoveringMap,observation,cancelled::get,this::onProgress);
                    JSONObject recovered=solution==null?new JSONObject().put("status","failed"):solutionMetrics(solution);
                    recovered.put("recovery_ms",SystemClock.elapsedRealtime()-computeStarted);
                    if(cancelled.get()||solution==null) saveRecovery(requestId,recoveringMap.id,recoveringSession,requestWall,cancelled.get()?"cancelled":"reference_recovery_failed",true,recovered);
                    post(()->{
                        workerBusy=false;
                        if(cancelled.get()||state!=State.RECOVERING_REFERENCE||!recoveringSession.equals(sessionId)) {
                            if(state==State.RECOVERING_REFERENCE) { state=State.IDLE; detail="参考恢复已取消"; }
                            return;
                        }
                        if(solution==null) { state=State.IDLE; detail="参考位置恢复失败，请移动相机并保持纹理可见"; return; }
                        recoveryGeometry=recovered;
                        referenceFrame=ReferenceFrame.fromLocalization(solution.mapFromCamera,observation.worldFromCamera);
                        beginWindow(State.REFERENCE);
                    });
                } catch(Exception e) {
                    try { saveRecovery(requestId,recoveringMap.id,recoveringSession,requestWall,"reference_recovery_error",true,new JSONObject().put("error",error(e))); }
                    catch(Exception saveError) { android.util.Log.e("ARfind","参考恢复记录失败",saveError); }
                    post(()->{ workerBusy=false; state=State.IDLE; detail="参考位置恢复失败："+error(e); });
                }
            });
        } catch(Exception e) { failure(e); }
    }
    public void startRecall() {
        if(!requireIdleTracking()) return;
        if(reference==null||map==null) { ui.message("请先完成参考测量"); return; }
        if(!ExperimentPolicy.recallAllowed(gapMs())) { ui.message("参考结束后需间隔超过 60 秒"); return; }
        if(cloudMode&&(!BuildConfig.CLOUD_CONFIGURED||map.cloudAnchorId.isEmpty())) { ui.message("请配置 API Key 并完成云端托管"); return; }
        performance.begin("recall"); resetProgress("准备召回采集"); geometryHud=cloudMode?"Cloud Anchors · 服务未提供内点数据":"等待图像匹配";
        beginWindow(State.RECALL);
    }
    private void beginWindow(State target) {
        try {
            if(target==State.REFERENCE&&referenceFrame==null) throw new IllegalStateException("参考坐标尚未恢复");
            trialId=target==State.REFERENCE&&referenceRequestId!=null?referenceRequestId:UUID.randomUUID().toString(); referenceRequestId=null;
            observations.clear(); cloudPoses.clear(); trace=new JSONArray();
            trackingLost=0; unavailableImages=0; lastCaptureNs=0; lastReferencePose=null; windowStartNs=0;
            operationStartNs=SystemClock.elapsedRealtimeNanos(); cancelled.set(false); cloudState="未请求";
            trial=new JSONObject().put("schema_version",1).put("trial_id",trialId).put("map_id",map.id)
                .put("session_id",sessionId).put("map_session_id",map.sessionId).put("kind",target==State.REFERENCE?"reference":"recall")
                .put("mode",target==State.REFERENCE?"arcore_reference":cloudMode?"cloud_anchor":"lightglue")
                .put("status","capturing").put("device",Build.MANUFACTURER+" "+Build.MODEL).put("android",Build.VERSION.RELEASE)
                .put("sdk",Build.VERSION.SDK_INT).put("boot_count",bootCount).put("app_version",BuildConfig.VERSION_NAME)
                .put("created_wall_ms",System.currentTimeMillis()).put("map_created_wall_ms",map.createdWallMs)
                .put("model_manifest",new JSONArray(readAsset("models/manifest.json"))).put("ground_truth",JSONObject.NULL)
                .put("map_keyframes",keyframes).put("map_points",points).put("inference_provider","CPU").put("inference_threads",3)
                .put("cloud_anchor_id",map.cloudAnchorId);
            if(target==State.REFERENCE) trial.put("reference_map_from_world",ExperimentStore.pose(referenceFrame.mapFromWorld));
            if(target==State.REFERENCE) trial.put("reference_geometry",recoveryGeometry==null?new JSONObject().put("source","arcore").put("match_rate",JSONObject.NULL).put("inlier_ratio",JSONObject.NULL):recoveryGeometry);
            if(reference!=null) trial.put("previous_trial_id",reference.optString("trial_id"));
            persistCheckpoint(); state=target; detail=target==State.REFERENCE?"准备参考测量":"准备召回测量"; metrics=""; resetProgress("等待首个跟踪帧");
        } catch(Exception e) { state=State.IDLE; failure(e); }
    }
    private String readAsset(String name) throws IOException { try(InputStream in=context.getAssets().open(name)) { return new String(IoUtil.readAll(in),java.nio.charset.StandardCharsets.UTF_8); } }
    private void saveRecovery(String id,String mapId,String session,long wall,String status,boolean finished,JSONObject geometry) throws Exception {
        store.saveTrial(id,new JSONObject().put("schema_version",1).put("trial_id",id).put("map_id",mapId).put("session_id",session)
            .put("kind","reference").put("mode","lightglue_reference_recovery").put("status",status).put("created_wall_ms",wall)
            .put("reference_geometry",geometry==null?JSONObject.NULL:geometry).put("performance",performance.snapshot(finished)));
    }
    private void persistCheckpoint() throws JSONException {
        JSONObject value=new JSONObject(trial.toString()); String id=trialId;
        worker.execute(()->{ try { store.saveTrial(id,value); } catch(Exception e) { post(()->ui.message("实验检查点保存失败："+error(e))); } });
    }
    public void hostCloud() {
        if(!requireIdleTracking()) return;
        if(!BuildConfig.CLOUD_CONFIGURED) { ui.message("请在 secrets.properties 配置 API Key 后编译"); return; }
        if(origin==null||map==null||!originSession.equals(sessionId)) { ui.message("请在建图会话内托管"); return; }
        try {
            featureQuality=session.estimateFeatureMapQualityForHosting(latestFrame.getCamera().getPose()).name();
            state=State.HOSTING; operationStartNs=SystemClock.elapsedRealtimeNanos(); detail="云端托管中 · "+featureQuality;
            MapData hostedMap=map;
            hosting=session.hostCloudAnchorAsync(origin,1,(id,status)->post(()->{
                if(state!=State.HOSTING||hostedMap!=map) return;
                hosting=null; cloudState=status.name();
                if(status==Anchor.CloudAnchorState.SUCCESS) { map.cloudAnchorId=id; state=State.FINALIZING; persistMap(); }
                else { state=State.IDLE; detail="托管失败："+status.name(); }
            }));
        } catch(Exception e) { state=State.IDLE; failure(e); }
    }
    @Override public void tick() {
        Runnable callback; while((callback=callbacks.poll())!=null) callback.run();
        long now=SystemClock.elapsedRealtimeNanos();
        if((state==State.REFERENCE||state==State.RECALL)&&windowStartNs!=0&&ExperimentPolicy.windowEnded(windowStartNs,now)) finishWindow();
        else if((state==State.REFERENCE||state==State.RECALL)&&windowStartNs==0&&now-operationStartNs>10_000_000_000L) abort("tracking_start_timeout");
        if(state==State.HOSTING&&now-operationStartNs>120_000_000_000L) { if(hosting!=null) hosting.cancel(); hosting=null; state=State.IDLE; detail="云端托管超时"; }
        if(now-lastUiNs>=200_000_000L) { lastUiNs=now; publish(now); }
    }
    @Override public void frame(Frame frame) {
        latestFrame=frame;
        long timestamp=frame.getTimestamp(); if(timestamp==lastFrameNs) return;
        if(lastFrameNs!=0&&timestamp>lastFrameNs) fps=0.9*fps+0.1*1e9/(timestamp-lastFrameNs);
        lastFrameNs=timestamp;
        Camera camera=frame.getCamera(); tracking=camera.getTrackingState().name();
        if(camera.getTrackingState()!=TrackingState.TRACKING) {
            tracking+=" · "+camera.getTrackingFailureReason().name();
            if(state==State.REFERENCE||state==State.RECALL) trackingLost++;
            return;
        }
        if(state==State.MAPPING) captureMap(frame);
        else if(state==State.REFERENCE||state==State.RECALL) captureWindow(frame);
    }
    private void captureMap(Frame frame) {
        if(workerBusy||finishMap||origin==null||origin.getTrackingState()!=TrackingState.TRACKING) return;
        long now=SystemClock.elapsedRealtimeNanos(); if(now-lastMapSampleNs<500_000_000L) return;
        Transform pose=FrameCapture.pose(origin.getPose()).inverse().times(FrameCapture.pose(frame.getCamera().getPose()));
        if(lastMapPose!=null&&pose.distance(lastMapPose)<0.08&&pose.rotationDegrees(lastMapPose)<12) return;
        try {
            Observation observation=FrameCapture.copy(frame); lastMapSampleNs=now;
            try(PointCloud cloud=frame.acquirePointCloud()) { pointCloudCount=cloud.getPoints().remaining()/4; }
            Anchor keyframeAnchor=session.createAnchor(frame.getCamera().getPose());
            workerBusy=true; MapData building=map;
            worker.execute(()->{
                try {
                    localizer.addKeyframe(building,observation,pose,this::onProgress);
                    store.saveImage(new File(store.root,"maps/"+building.id+"/keyframes"),String.format(Locale.ROOT,"%03d",building.frames.size()-1),observation);
                    // 每个完成的关键帧写入检查点，进程中断后可恢复已完成地图。
                    store.saveMap(building);
                    post(()->{ keyframeAnchors.add(keyframeAnchor); workerBusy=false; lastMapPose=pose; refreshCounts(); detail="建图采集中";
                        if(keyframes>=ExperimentPolicy.MAX_KEYFRAMES&&state==State.MAPPING) stopMap(); else if(finishMap) persistMap(); });
                } catch(Exception e) { post(()->{ keyframeAnchor.detach(); workerBusy=false; detail="关键帧失败："+error(e); if(finishMap) persistMap(); }); }
            });
        } catch(NotYetAvailableException e) { unavailableImages++; }
        catch(Exception e) { detail="图像采集失败："+error(e); }
    }
    private void captureWindow(Frame frame) {
        try {
            long now=SystemClock.elapsedRealtimeNanos();
            if(windowStartNs==0) {
                windowStartNs=now; windowStartWall=System.currentTimeMillis();
                resetProgress(state==State.REFERENCE?"参考采集":"召回采集");
                trial.put("capture_start_wall_ms",windowStartWall).put("capture_start_elapsed_ns",windowStartNs).put("capture_start_camera_ns",frame.getTimestamp());
                if(state==State.RECALL) {
                    trial.put("gap_ms",gapMs()).put("gap_clock",reference.getInt("boot_count")==bootCount?"elapsed_realtime":"wall_clock_after_boot")
                        .put("map_age_ms",windowStartWall-map.createdWallMs);
                    if(cloudMode) {
                        cloudState="解析中"; String currentTrial=trialId;
                        resolving=session.resolveCloudAnchorAsync(map.cloudAnchorId,(anchor,status)->post(()->{
                            if(state!=State.RECALL||!Objects.equals(currentTrial,trialId)) { if(anchor!=null) anchor.detach(); return; }
                            cloudState=status.name(); resolving=null;
                            if(status==Anchor.CloudAnchorState.SUCCESS) resolved=anchor;
                            try { trial.put("cloud_resolve_ms",(SystemClock.elapsedRealtimeNanos()-windowStartNs)/1e6).put("cloud_state",cloudState); }
                            catch(JSONException e) { failure(e); }
                        }));
                    }
                }
                persistCheckpoint();
            }
            if(now-windowStartNs>=ExperimentPolicy.WINDOW_NS) return;
            Transform worldFromCamera=FrameCapture.pose(frame.getCamera().getPose());
            JSONObject row=new JSONObject().put("camera_timestamp_ns",frame.getTimestamp()).put("elapsed_ns",now).put("world_from_camera",ExperimentStore.pose(worldFromCamera));
            if(state==State.REFERENCE) {
                lastReferencePose=referenceFrame.cameraPose(worldFromCamera);
                row.put("map_from_camera",ExperimentStore.pose(lastReferencePose));
            } else if(state==State.RECALL&&cloudMode&&resolved!=null&&resolved.getTrackingState()==TrackingState.TRACKING) {
                Transform pose=FrameCapture.pose(resolved.getPose()).inverse().times(worldFromCamera);
                cloudPoses.add(new TimedPose(frame.getTimestamp(),pose,worldFromCamera,null)); row.put("map_from_camera",ExperimentStore.pose(pose));
            }
            trace.put(row);
            if(frame.getTimestamp()-lastCaptureNs>=95_000_000L&&observations.size()<32) {
                try { observations.add(FrameCapture.copy(frame)); lastCaptureNs=frame.getTimestamp(); }
                catch(NotYetAvailableException e) { unavailableImages++; }
            }
        } catch(Exception e) {
            android.util.Log.e("ARfind","观测采集失败，试次 "+trialId,e);
            try { trial.put("exception_stack",android.util.Log.getStackTraceString(e)); }
            catch(JSONException logError) { android.util.Log.e("ARfind","异常记录失败",logError); }
            abort("capture_error: "+error(e));
        }
    }
    private void finishWindow() {
        State kind=state; windowEndWall=System.currentTimeMillis(); windowEndElapsed=SystemClock.elapsedRealtime();
        cancelResolve(); state=State.PROCESSING; detail="采集完成，正在计算与保存";
        computeStarted=SystemClock.elapsedRealtime(); resetProgress("准备处理观测");
        List<Observation> captured=new ArrayList<>(observations); List<TimedPose> cloudResults=new ArrayList<>(cloudPoses);
        Transform referencePose=lastReferencePose; String id=trialId; JSONObject record=trial;
        JSONArray traceCopy=trace; boolean useCloud=cloudMode; MapData savedMap=map; JSONObject ref=reference;
        long endWall=windowEndWall,endElapsed=windowEndElapsed;
        try {
            record.put("status","processing").put("capture_end_wall_ms",endWall).put("capture_end_elapsed_ms",endElapsed)
                .put("capture_duration_ms",(SystemClock.elapsedRealtimeNanos()-windowStartNs)/1e6).put("requested_capture_ms",3000)
                .put("tracking_lost_frames",trackingLost).put("unavailable_images",unavailableImages).put("captured_images",captured.size())
                .put("trace",traceCopy).put("cloud_state",cloudState);
            persistCheckpoint();
        } catch(JSONException e) { failure(e); }
        boolean complete=captured.size()>=20&&captured.get(captured.size()-1).timestampNs-captured.get(0).timestampNs>=2_500_000_000L&&trackingLost==0;
        workerBusy=true;
        worker.execute(()->{
            long computationStart=SystemClock.elapsedRealtimeNanos();
            try {
                File directory=store.trialDirectory(id); JSONArray results=new JSONArray(); List<TimedPose> poses=new ArrayList<>();
                if(kind==State.RECALL&&complete) {
                    if(useCloud) poses.addAll(cloudResults);
                    else {
                        List<Observation> selected=selectQueries(captured);
                        for(int i=0;i<selected.size()&&!cancelled.get();i++) {
                            int queryIndex=i+1; post(()->workUnit="观测 "+queryIndex+"/"+selected.size());
                            performance.event("query_begin",new JSONObject().put("index",i).put("timestamp_ns",selected.get(i).timestampNs));
                            Observation observation=selected.get(i); long start=SystemClock.elapsedRealtimeNanos();
                            Geometry.Solution solution=localizer.locate(savedMap,observation,cancelled::get,this::onProgress);
                            JSONObject item=new JSONObject().put("camera_timestamp_ns",observation.timestampNs).put("inference_ms",(SystemClock.elapsedRealtimeNanos()-start)/1e6)
                                .put("status",solution==null?"no_geometric_solution":"localized");
                            if(solution!=null) { TimedPose p=new TimedPose(observation.timestampNs,solution.mapFromCamera,observation.worldFromCamera,solution); poses.add(p); item.put("pose",poseResult(p)).put("geometry",solutionMetrics(solution)); }
                            results.put(item); store.saveImage(directory,"query-"+i,observation);
                            int done=i+1; post(()->detail="正在定位 · "+done+" / "+selected.size());
                        }
                    }
                }
                record.put("frames",results).put("computation_ms",(SystemClock.elapsedRealtimeNanos()-computationStart)/1e6);
                JSONObject newReference=null; String display;
                if(cancelled.get()) { record.put("status","cancelled"); display="测量已取消"; }
                else if(!complete) { record.put("status","incomplete_observation"); display="观测不完整，请查看采集记录"; }
                else if(kind==State.REFERENCE&&referencePose!=null) {
                    newReference=new JSONObject().put("schema_version",1).put("trial_id",id).put("map_id",savedMap.id).put("session_id",sessionId)
                        .put("boot_count",bootCount).put("end_wall_ms",endWall).put("end_elapsed_ms",endElapsed).put("map_from_camera",ExperimentStore.pose(referencePose));
                    record.put("status","reference_saved").put("reference",newReference); store.saveReference(newReference); display="参考已保存 · 等待超过 60 秒后召回";
                } else if(poses.isEmpty()) { record.put("status",useCloud?"cloud_window_timeout":"localization_failed"); display="召回失败 · "+(useCloud?cloudState:"有效几何对应不足"); }
                else {
                    List<TimedPose> consistent=consistentPoses(poses); record.put("successful_pose_count",poses.size()).put("consistent_pose_count",consistent.size());
                    JSONArray allPoses=new JSONArray(); for(TimedPose p:poses) allPoses.put(poseResult(p)); record.put("poses",allPoses);
                    if(consistent.size()<2) { record.put("status","insufficient_consensus"); display="定位观测缺少多帧一致性"; }
                    else {
                        TimedPose result=consistent.get(consistent.size()-1); Transform refPose=ExperimentStore.readPose(ref.getJSONObject("map_from_camera"));
                        Transform delta=refPose.inverse().times(result.mapFromCamera);
                        double maxT=0,maxR=0; Transform alignment=result.mapFromCamera.times(result.worldFromCamera.inverse());
                        for(TimedPose p:consistent) { Transform a=p.mapFromCamera.times(p.worldFromCamera.inverse()); maxT=Math.max(maxT,a.distance(alignment)); maxR=Math.max(maxR,a.rotationDegrees(alignment)); }
                        record.put("status","localized").put("result",poseResult(result)).put("reference_from_camera",ExperimentStore.pose(delta))
                            .put("displacement_m",delta.distance(Transform.identity())).put("rotation_deg",delta.rotationDegrees(Transform.identity()))
                            .put("alignment_max_translation_m",maxT).put("alignment_max_rotation_deg",maxR);
                        display=String.format(Locale.CHINA,"位移 %.2f cm   旋转 %.2f°\nXYZ  %.2f  %.2f  %.2f cm\n一致观测 %d/%d   对齐差 %.2f cm / %.2f°",delta.distance(Transform.identity())*100,delta.rotationDegrees(Transform.identity()),delta.m[12]*100,delta.m[13]*100,delta.m[14]*100,consistent.size(),poses.size(),maxT*100,maxR);
                        if(result.solution!=null) display+=String.format(Locale.CHINA,"\n内点 %d/%d   重投影 %.2f px",result.solution.inliers,result.solution.matches,result.solution.reprojectionRms);
                        newReference=new JSONObject().put("schema_version",1).put("trial_id",id).put("map_id",savedMap.id).put("session_id",sessionId)
                            .put("boot_count",bootCount).put("end_wall_ms",endWall).put("end_elapsed_ms",endElapsed)
                            .put("map_from_camera",ExperimentStore.pose(result.mapFromCamera));
                        record.put("next_round_reference",newReference);
                        store.saveReference(newReference);
                    }
                }
                JSONArray images=new JSONArray();
                for(Observation o:captured) images.put(new JSONObject().put("timestamp_ns",o.timestampNs).put("width",o.width).put("height",o.height).put("fx",o.fx).put("fy",o.fy).put("cx",o.cx).put("cy",o.cy).put("world_from_camera",ExperimentStore.pose(o.worldFromCamera)));
                record.put("images",images);
                onProgress(new ComputeProgress("观测视频编码",0,1,0,-1,-1,-1,-1,Double.NaN,Double.NaN));
                long videoStart=SystemClock.elapsedRealtime();
                try { VideoWriter.write(new File(directory,"observation.mp4"),captured); record.put("video","observation.mp4"); }
                catch(Exception e) { record.put("video_error",error(e)); }
                record.put("video_encoding_ms",SystemClock.elapsedRealtime()-videoStart);
                onProgress(new ComputeProgress("记录写入",0,1,0,-1,-1,-1,-1,Double.NaN,Double.NaN));
                record.put("performance",performance.snapshot(true));
                record.put("total_processing_ms",(SystemClock.elapsedRealtimeNanos()-computationStart)/1e6); store.saveTrial(id,record);
                JSONObject finalReference=newReference; String finalDisplay=display;
                post(()->{ workerBusy=false; if(finalReference!=null) reference=finalReference; state=State.IDLE; detail="试次 "+id.substring(0,8)+" 已保存"; metrics=finalDisplay; completeProgress(); });
            } catch(Exception e) {
                try { record.put("status","processing_error").put("error",error(e)).put("performance",performance.snapshot(true)); store.saveTrial(id,record); }
                catch(Exception saveError) { post(()->ui.message("错误记录保存失败："+error(saveError))); }
                post(()->{ workerBusy=false; state=State.IDLE; detail="处理失败："+error(e); });
            }
        });
    }
    private static List<Observation> selectQueries(List<Observation> frames) {
        List<Observation> selected=new ArrayList<>(); int n=Math.min(ExperimentPolicy.MAX_QUERY_FRAMES,frames.size());
        for(int i=0;i<n;i++) selected.add(frames.get(n==1?0:(int)Math.round((double)i*(frames.size()-1)/(n-1)))); return selected;
    }
    private static List<TimedPose> consistentPoses(List<TimedPose> poses) {
        List<TimedPose> best=new ArrayList<>();
        for(TimedPose seed:poses) {
            Transform a=seed.mapFromCamera.times(seed.worldFromCamera.inverse()); List<TimedPose> group=new ArrayList<>();
            for(TimedPose p:poses) { Transform b=p.mapFromCamera.times(p.worldFromCamera.inverse()); if(a.distance(b)<=0.08&&a.rotationDegrees(b)<=4) group.add(p); }
            if(group.size()>best.size()) best=group;
        }
        best.sort(Comparator.comparingLong(p->p.timestampNs)); return best;
    }
    private static JSONObject poseResult(TimedPose p) throws JSONException {
        JSONObject value=new JSONObject().put("camera_timestamp_ns",p.timestampNs).put("map_from_camera",ExperimentStore.pose(p.mapFromCamera))
            .put("map_from_world",ExperimentStore.pose(p.mapFromCamera.times(p.worldFromCamera.inverse())));
        if(p.solution!=null) value.put("matches",p.solution.matches).put("inliers",p.solution.inliers).put("inlier_ratio",(double)p.solution.inliers/p.solution.matches).put("reprojection_rms_px",p.solution.reprojectionRms).put("inlier_coverage",p.solution.coverage);
        return value;
    }
    public void abort(String reason) {
        if(state==State.RECOVERING_REFERENCE) { cancelled.set(true); detail="正在取消参考恢复"; return; }
        if(state==State.MAPPING) { stopMap(); return; }
        if(state==State.HOSTING) { if(hosting!=null) hosting.cancel(); hosting=null; state=State.IDLE; detail="托管已取消"; return; }
        if(state==State.PROCESSING) { cancelled.set(true); detail="正在取消，等待当前推理结束"; return; }
        if(state!=State.REFERENCE&&state!=State.RECALL) return;
        cancelResolve();
        try { trial.put("status",reason).put("trace",trace).put("captured_images",observations.size()).put("performance",performance.snapshot(true)); persistCheckpoint(); }
        catch(JSONException e) { ui.message(error(e)); }
        observations.clear(); state=State.IDLE; detail="测量已中断："+reason;
    }
    public void pause() {
        abort("interrupted_background");
        if(session!=null&&!cameraPaused) session.pause(); latestFrame=null; tracking="相机已暂停";
    }
    public void resume() throws Exception { if(session!=null&&!cameraPaused) session.resume(); }
    public void resetSession() {
        if(state!=State.IDLE) { ui.message("请等待操作结束"); return; }
        detachOrigin(); cancelResolve(); if(session!=null) { session.pause(); session.close(); session=null; }
        latestFrame=null; lastFrameNs=0; cameraPaused=false; sessionId=UUID.randomUUID().toString(); detail="会话已关闭";
    }
    public void export(OutputStream output) {
        if(state!=State.IDLE||store==null) { try { output.close(); } catch(IOException ignored) {} ui.message("请等待当前操作完成"); return; }
        state=State.EXPORTING; worker.execute(()->{
            try { store.export(output); post(()->{ state=State.IDLE; detail="实验 ZIP 已导出"; }); }
            catch(Exception e) { post(()->{ state=State.IDLE; detail="导出失败："+error(e); }); }
        });
    }
    public void history(java.util.function.Consumer<JSONArray> consumer) {
        historyWorker.execute(()->{
            JSONArray rows=new JSONArray();
            try {
                if(store!=null) {
                    File[] folders=new File(store.root,"trials").listFiles();
                    if(folders!=null) {
                        Arrays.sort(folders,Comparator.comparingLong(File::lastModified).reversed());
                        for(File folder:folders) {
                            File file=new File(folder,"result.json"); if(!file.exists()) continue;
                            JSONObject value;
                            synchronized(store) { value=ExperimentStore.readJson(file); }
                            String date=new java.text.SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA).format(new Date(value.optLong("created_wall_ms")));
                            String mapId=value.optString("map_id");
                            String label=date+"  "+value.optString("mode")+"\n地图 "+mapId.substring(0,Math.min(8,mapId.length()))+" · "+value.optString("status");
                            if(value.has("displacement_m")) label+=String.format(Locale.CHINA," · %.2f cm / %.2f°",value.optDouble("displacement_m")*100,value.optDouble("rotation_deg"));
                            if(value.has("total_processing_ms")) label+=String.format(Locale.CHINA,"\n处理 %.2f s",value.optDouble("total_processing_ms")/1000);
                            JSONObject concise=new JSONObject(value.toString()); concise.remove("trace"); concise.remove("images");
                            JSONObject perf=concise.optJSONObject("performance");
                            if(perf!=null) { perf.remove("samples"); perf.remove("events"); }
                            rows.put(new JSONObject().put("id",folder.getName().substring(0,8)).put("label",label).put("detail",concise.toString(2)));
                        }
                    }
                }
            } catch(Exception e) { post(()->ui.message("记录读取失败："+error(e))); }
            consumer.accept(rows);
        });
    }
    public void close() {
        abort("interrupted_destroy"); closed=true; state=State.CLOSED; cancelled.set(true);
        performance.close();
        historyWorker.shutdown();
        detachOrigin(); cancelResolve(); if(hosting!=null) hosting.cancel();
        if(session!=null) { session.close(); session=null; }
        worker.execute(()->{ if(engine!=null) try { engine.close(); } catch(Exception ignored) {} }); worker.shutdown();
    }
    private void detachKeyframeAnchors() { for(Anchor anchor:keyframeAnchors) anchor.detach(); keyframeAnchors.clear(); }
    private void detachOrigin() { detachKeyframeAnchors(); if(origin!=null) origin.detach(); origin=null; originSession=""; }
    private void cancelResolve() { if(resolving!=null) resolving.cancel(); resolving=null; if(resolved!=null) resolved.detach(); resolved=null; }
    private void refreshCounts() { keyframes=map==null?0:map.frames.size(); points=map==null?0:map.pointCount(); }
    private long gapMs() {
        if(reference==null) return 0;
        return ExperimentPolicy.gapMs(reference.optLong("end_wall_ms"),reference.optLong("end_elapsed_ms"),reference.optInt("boot_count"),System.currentTimeMillis(),SystemClock.elapsedRealtime(),bootCount);
    }
    private boolean requireIdleTracking() {
        if(state!=State.IDLE||!ready) { ui.message("请等待当前操作完成"); return false; }
        if(cameraPaused) { ui.message("请先恢复相机"); return false; }
        if(session==null||latestFrame==null||latestFrame.getCamera().getTrackingState()!=TrackingState.TRACKING) { ui.message("请等待相机稳定跟踪"); return false; }
        return true;
    }
    private void publish(long now) {
        boolean capturing=state==State.REFERENCE||state==State.RECALL;
        float progress=capturing&&windowStartNs!=0?Math.min(1,(float)(now-windowStartNs)/ExperimentPolicy.WINDOW_NS):phaseTotal>0?(float)phaseCompleted/phaseTotal:0;
        String info=cameraPaused?"相机已暂停 · 后台计算继续":String.format(Locale.CHINA,"%s · %.1f fps · AR 点云 %d",tracking,fps,pointCloudCount);
        String computation=phase+(phaseTotal>0?" "+phaseCompleted+"/"+phaseTotal:"")
            +String.format(Locale.CHINA," · %.1f s",(SystemClock.elapsedRealtime()-phaseStarted)/1000.0);
        if(capturing&&windowStartNs!=0) computation=phase+String.format(Locale.CHINA," · %.1f / 3.0 s",Math.min(3,(now-windowStartNs)/1e9));
        else if(state==State.IDLE) computation=phase;
        if(!workUnit.isEmpty()) computation=workUnit+"\n"+computation;
        ui.update(new Snapshot(state.name(),detail,metrics,info,keyframes,points,ready,state==State.IDLE,state==State.MAPPING,reference!=null,BuildConfig.CLOUD_CONFIGURED,
            Math.max(0,60_001-gapMs()),progress,map!=null&&points>=24&&state==State.IDLE,map!=null&&origin!=null&&originSession.equals(sessionId)&&BuildConfig.CLOUD_CONFIGURED,
            performance.hud(),computation,geometryHud,cameraPaused,canPauseCamera()));
    }
    private boolean canPauseCamera() { return state==State.PROCESSING||(state==State.FINALIZING&&finalGeometryFrozen); }
    public void toggleCamera() {
        if(session==null) return;
        if(!cameraPaused&&!canPauseCamera()) { ui.message("图像采集完成或地图位姿固定后可暂停相机"); return; }
        try {
            if(cameraPaused) session.resume(); else session.pause();
            cameraPaused=!cameraPaused; latestFrame=null; lastFrameNs=0; fps=0;
            performance.event(cameraPaused?"camera_paused":"camera_resumed",new JSONObject());
            tracking=cameraPaused?"相机已暂停":"等待跟踪";
        } catch(Exception e) { failure(e); }
    }
    private void resetProgress(String label) {
        phase=label; phaseStarted=SystemClock.elapsedRealtime(); phaseCompleted=0; phaseTotal=0; workUnit="";
    }
    private void completeProgress() {
        phase=String.format(Locale.CHINA,"处理完成 · %.2f s",computeStarted>0?(SystemClock.elapsedRealtime()-computeStarted)/1000.0:0);
        phaseCompleted=1; phaseTotal=1; workUnit="";
    }
    private void onProgress(ComputeProgress value) {
        try { performance.event(value.stage(),value.json()); }
        catch(JSONException e) { android.util.Log.e("ARfind","阶段记录失败",e); }
        post(()->{
            if(value.stage().equals("地图复算")) workUnit="地图关键帧 "+value.completed()+"/"+value.total();
            if(!phase.equals(value.stage())||value.completed()==0) phaseStarted=SystemClock.elapsedRealtime();
            phase=value.stage(); phaseCompleted=value.completed(); phaseTotal=value.total();
            String quality=value.quality(); if(!quality.isEmpty()) geometryHud=quality;
        });
    }
    private static JSONObject solutionMetrics(Geometry.Solution solution) throws JSONException {
        return new JSONObject().put("source","lightglue_pnp").put("correspondences_3d_2d",solution.matches).put("inliers",solution.inliers)
            .put("inlier_ratio",(double)solution.inliers/solution.matches).put("reprojection_rms_px",solution.reprojectionRms).put("coverage",solution.coverage);
    }
    @Override public void failure(Exception e) {
        String message=error(e);
        if(!message.equals(detail)) android.util.Log.e("ARfind","状态 "+state+"，会话 "+sessionId,e);
        detail=message;
    }
    private void post(Runnable callback) { if(!closed) callbacks.add(callback); }
    private static String error(Exception e) { return e.getClass().getSimpleName()+": "+(e.getMessage()==null?"未知错误":e.getMessage()); }
    private record TimedPose(long timestampNs,Transform mapFromCamera,Transform worldFromCamera,Geometry.Solution solution) {}
}
