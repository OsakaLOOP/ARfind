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
import com.arfind.lab.vision.InferenceBenchmark;
import java.util.Map;

/** 会话与命令在 GL 线程串行执行；推理及文件操作在单独工作线程串行执行。 */
public final class ExperimentController implements CameraRenderer.Listener {
    public enum State { LOADING, IDLE, MAPPING, FINALIZING, CAPTURING, RESOLVING, PROCESSING, HOSTING, EXPORTING, BENCHMARKING, CLOSED }
    public interface Ui { void update(Snapshot snapshot); void message(String text); void benchmarkResults(String text); int rotation(); }
    public record Snapshot(String state,String detail,String metrics,String tracking,int keyframes,int points,
                           boolean ready,boolean idle,boolean mapping,boolean referenceAvailable,boolean cloudConfigured,
                           long remainingGapMs,float progress,boolean canReference,boolean canHost,
                           String performance,String computation,String geometry,boolean cameraPaused,boolean canPauseCamera) {}
    private final Context context;
    private final Ui ui;
    private final PerformanceMonitor performance;
    /** 后台推理最多保留一个运行任务和一个待处理任务，避免建图时无界积压。 */
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(16),r->new Thread(r,"arfind-inference"),new ThreadPoolExecutor.AbortPolicy());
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
    private int nextRoundIndex=1;
    private LightGlueEngine engine;
    private Localizer localizer;
    private final AbsolutePoseProvider absolutePoseProvider=new AbsolutePoseProvider();
    private volatile ExperimentStore store;
    private State state=State.LOADING;
    private boolean ready,workerBusy,finishMap,cloudMode;
    private String sessionId=UUID.randomUUID().toString(),originSession="";
    private String detail="正在加载模型与地图",metrics="",tracking="等待相机";
    private String cloudState="未请求",featureQuality="未知";
    private int keyframes,points,bootCount,unavailableImages,pointCloudCount;
    private long lastUiNs,lastFrameNs,lastMapSampleNs,operationStartNs;
    private double fps;
    private Frame latestFrame;
    private Transform lastMapPose;
    private String trialId;
    private Anchor comparisonAnchor,pendingComparisonAnchor;
    private String comparisonAnchorTrial="";
    private int nonTrackingFramesSinceBaseline,pauseCountSinceBaseline;
    private int baselineNonTrackingFrames,baselinePauseCount;
    private long lastTrackingTimestamp,maxFrameGapNs;
    private final Set<String> trackingFailuresSinceBaseline=new LinkedHashSet<>();
    private String arAnchorTracking="无参考";
    private double arAnchorUpdateMeters=Double.NaN,arAnchorUpdateDegrees=Double.NaN;
    private long lastPointCloudSampleNs;
    private JSONObject trial;
    private final List<Anchor> keyframeAnchors=new ArrayList<>();
    private final ArrayBlockingQueue<MappingFrame> mappingQueue=new ArrayBlockingQueue<>(8);
    private record MappingFrame(Observation observation,Transform pose,Anchor anchor) {}
    private boolean cameraPaused,finalGeometryFrozen;
    private String phase="初始化",geometryHud="",workUnit="";
    private int phaseCompleted,phaseTotal;
    private long phaseStarted=SystemClock.elapsedRealtime(),computeStarted;
    public ExperimentController(Context context,Ui ui) {
        this.context=context.getApplicationContext(); this.ui=ui;
        performance=new PerformanceMonitor(this.context);
        bootCount=Settings.Global.getInt(context.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
        worker.execute(()->{
            try {
                if(!OpenCVLoader.initLocal()) throw new IOException("OpenCV 初始化失败");
                store=new ExperimentStore(context); recoverTrials();
                MapData loaded=store.loadMap(); if(loaded!=null) loaded.precomputeAll();
                JSONObject ref=loaded==null?null:store.latestSuccessfulRound(loaded.id);
                JSONObject last=loaded==null?null:store.latestRound(loaded.id);
                engine=createConfiguredEngine(); localizer=new Localizer(engine);
                post(()->{ map=loaded; reference=ref; nextRoundIndex=last==null?1:last.optInt("round_index",0)+1; refreshCounts(); ready=true; state=State.IDLE; detail=map==null?"可以开始建图":"地图已加载"; });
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
    public void attachSession(Session newSession) {
        session=newSession; sessionId=UUID.randomUUID().toString();
        detachComparisonAnchors(); resetTrackingDiagnostics();
        absolutePoseProvider.resetArReference(Transform.identity());
        latestFrame=null; tracking="等待跟踪";
    }
    public Session session() { return session; }
    public boolean cameraActive() { return !cameraPaused; }
    public int rotation() { return ui.rotation(); }
    public void setCloudMode(boolean value) { if(state==State.IDLE) { cloudMode=value; detail=value?"Cloud Anchors 模式":"端侧 LightGlue 模式"; } }
    public boolean idle() { return state==State.IDLE; }
    /** 每次命令只定位一个观测帧，所有轮次使用相同计算路径。 */
    public void startExperiment() {
        if(!requireIdleTracking()) return;
        if(map==null||(!cloudMode&&points<24)) { ui.message("请先建立有效地图"); return; }
        if(cloudMode&&(!BuildConfig.CLOUD_CONFIGURED||map.cloudAnchorId.isEmpty())) { ui.message("请先配置并托管 Cloud Anchor"); return; }
        try {
            performance.begin("single_frame_experiment");
            resetProgress(cloudMode?"等待云端定位":"采集当前帧");
            geometryHud=""; metrics=""; cancelled.set(false);
            operationStartNs=SystemClock.elapsedRealtimeNanos();
            trialId=UUID.randomUUID().toString();
            trial=new JSONObject().put("schema_version",2).put("trial_id",trialId).put("map_id",map.id)
                .put("round_index",nextRoundIndex++)
                .put("session_id",sessionId).put("map_session_id",map.sessionId)
                .put("kind","experiment").put("mode",cloudMode?"cloud_anchor":"lightglue")
                .put("status","capturing").put("created_wall_ms",System.currentTimeMillis())
                .put("previous_trial_id",reference==null?JSONObject.NULL:reference.optString("trial_id"))
                .put("comparison_policy","last_successful").put("baseline_round_index",reference==null?JSONObject.NULL:reference.optInt("round_index"))
                .put("map_keyframes",keyframes).put("map_points",points)
                .put("device",Build.MANUFACTURER+" "+Build.MODEL).put("sdk",Build.VERSION.SDK_INT)
                .put("boot_count",bootCount).put("app_version",BuildConfig.VERSION_NAME)
                .put("model_manifest",new JSONArray(readAsset("models/manifest.json")))
                .put("captured_images",0).put("ground_truth",JSONObject.NULL);
            persistCheckpoint();
            state=cloudMode?State.RESOLVING:State.CAPTURING;
            detail=cloudMode?"正在解析云端地图":"正在采集单帧";
            if(cloudMode) {
                String requestedTrial=trialId;
                resolving=session.resolveCloudAnchorAsync(map.cloudAnchorId,(anchor,status)->post(()->{
                    if(state!=State.RESOLVING||!requestedTrial.equals(trialId)) { if(anchor!=null) anchor.detach(); return; }
                    resolving=null; cloudState=status.name();
                    if(status==Anchor.CloudAnchorState.SUCCESS) { resolved=anchor; state=State.CAPTURING; detail="云端已定位，采集单帧"; }
                    else { if(anchor!=null) anchor.detach(); abort("cloud_error: "+status.name()); }
                }));
            }
        } catch(Exception e) { failure(e); if(state==State.CAPTURING||state==State.RESOLVING) abort("capture_error: "+error(e)); }
    }
    public void startMap() {
        if(!requireIdleTracking()) return;
        performance.begin("mapping"); resetProgress("等待关键帧");
        detachOrigin(); detachComparisonAnchors(); resetTrackingDiagnostics(); reference=null; nextRoundIndex=1;
        for(MappingFrame f:mappingQueue) f.anchor.detach();
        mappingQueue.clear();
        if(localizer!=null) localizer.clearDescriptorCache();
        map=new MapData(); map.sessionId=sessionId; map.createdWallMs=System.currentTimeMillis();
        origin=session.createAnchor(latestFrame.getCamera().getPose()); originSession=sessionId;
        keyframes=0; points=0; lastMapPose=null; lastMapSampleNs=0; finishMap=false; cancelled.set(false);
        operationStartNs=SystemClock.elapsedRealtimeNanos(); state=State.MAPPING; detail="建图采集中"; metrics="";
    }
    public void stopMap() {
        if(state!=State.MAPPING) return;
        state=State.FINALIZING; finishMap=true; detail="正在完成地图";
        finalGeometryFrozen=false; computeStarted=SystemClock.elapsedRealtime(); resetProgress((workerBusy||!mappingQueue.isEmpty())?"等待关键帧解算完成":"准备地图复算");
        if(!workerBusy&&mappingQueue.isEmpty()) persistMap();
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
    private String readAsset(String name) throws IOException { try(InputStream in=context.getAssets().open(name)) { return new String(IoUtil.readAll(in),java.nio.charset.StandardCharsets.UTF_8); } }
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
        if((state==State.CAPTURING||state==State.RESOLVING)&&now-operationStartNs>(cloudMode?30_000_000_000L:2_000_000_000L)) abort(cloudMode?"cloud_timeout":"capture_timeout");
        if(state==State.HOSTING&&now-operationStartNs>120_000_000_000L) { if(hosting!=null) hosting.cancel(); hosting=null; state=State.IDLE; detail="云端托管超时"; }
        if(now-lastUiNs>=200_000_000L) { lastUiNs=now; publish(now); }
    }
    @Override public void frame(Frame frame) {
        latestFrame=frame;
        long timestamp=frame.getTimestamp(); if(timestamp==lastFrameNs) return;
        if(lastFrameNs!=0&&timestamp>lastFrameNs) fps=0.9*fps+0.1*1e9/(timestamp-lastFrameNs);
        lastFrameNs=timestamp;
        Camera camera=frame.getCamera(); tracking=camera.getTrackingState().name();
        if(camera.getTrackingState()==TrackingState.TRACKING)
            absolutePoseProvider.submitArRelative(timestamp,FrameCapture.pose(camera.getPose()));
        if(lastTrackingTimestamp!=0&&timestamp>lastTrackingTimestamp) maxFrameGapNs=Math.max(maxFrameGapNs,timestamp-lastTrackingTimestamp);
        lastTrackingTimestamp=timestamp;
        arAnchorTracking=comparisonAnchor==null?"无参考":comparisonAnchor.getTrackingState().name();
        arAnchorUpdateMeters=Double.NaN; arAnchorUpdateDegrees=Double.NaN;
        if(comparisonAnchor!=null&&comparisonAnchor.getTrackingState()==TrackingState.TRACKING&&reference!=null) {
            try {
                Transform before=ExperimentStore.readPose(reference.getJSONObject("world_from_camera"));
                Transform updated=FrameCapture.pose(comparisonAnchor.getPose());
                arAnchorUpdateMeters=before.distance(updated); arAnchorUpdateDegrees=before.rotationDegrees(updated);
            } catch(JSONException ignored) {}
        }
        if(camera.getTrackingState()!=TrackingState.TRACKING) {
            pointCloudCount=0;
            nonTrackingFramesSinceBaseline++;
            trackingFailuresSinceBaseline.add(camera.getTrackingFailureReason().name());
            tracking+=" · "+camera.getTrackingFailureReason().name();
            return;
        }
        if(timestamp-lastPointCloudSampleNs>=200_000_000L) {
            lastPointCloudSampleNs=timestamp;
            try(PointCloud cloud=frame.acquirePointCloud()) { pointCloudCount=cloud.getPoints().remaining()/4; }
        }
        if(state==State.MAPPING) captureMap(frame);
        else if(state==State.CAPTURING) captureSingle(frame);
    }
    private void captureMap(Frame frame) {
        if(finishMap||origin==null||origin.getTrackingState()!=TrackingState.TRACKING) return;
        long now=SystemClock.elapsedRealtimeNanos(); if(now-lastMapSampleNs<500_000_000L) return;
        Transform pose=FrameCapture.pose(origin.getPose()).inverse().times(FrameCapture.pose(frame.getCamera().getPose()));
        if(lastMapPose!=null&&pose.distance(lastMapPose)<0.08&&pose.rotationDegrees(lastMapPose)<12) return;
        try {
            Observation observation=FrameCapture.copy(frame); lastMapSampleNs=now;
            Anchor keyframeAnchor=session.createAnchor(frame.getCamera().getPose());
            MappingFrame entry=new MappingFrame(observation,pose,keyframeAnchor);
            if(!mappingQueue.offer(entry)) {
                MappingFrame redundant=findMostRedundant(mappingQueue,entry);
                if(redundant!=null) { mappingQueue.remove(redundant); redundant.anchor.detach(); }
                mappingQueue.offer(entry);
            }
            lastMapPose=pose;
            if(!workerBusy) {
                workerBusy=true;
                worker.execute(this::drainMappingQueue);
            }
        } catch(NotYetAvailableException e) { unavailableImages++; }
        catch(Exception e) { detail="图像采集失败："+error(e); }
    }
    private MappingFrame findMostRedundant(Queue<MappingFrame> queue, MappingFrame newItem) {
        MappingFrame closest=null; double minDistance=Double.POSITIVE_INFINITY;
        for(MappingFrame f:queue) {
            double d=f.pose.distance(newItem.pose);
            if(d<minDistance) { minDistance=d; closest=f; }
        }
        return closest;
    }
    private void drainMappingQueue() {
        while(true) {
            MappingFrame item=mappingQueue.poll();
            if(item==null) {
                post(()->{
                    workerBusy=false;
                    if(finishMap) persistMap();
                });
                break;
            }
            MapData building=map;
            if(building==null) { item.anchor.detach(); continue; }
            try {
                localizer.addKeyframe(building,item.observation,item.pose,this::onProgress);
                store.saveImage(new File(store.root,"maps/"+building.id+"/keyframes"),String.format(Locale.ROOT,"%03d",building.frames.size()-1),item.observation);
                store.saveMap(building);
                post(()->{
                    keyframeAnchors.add(item.anchor);
                    refreshCounts();
                    detail="建图采集中 ("+keyframes+"/"+ExperimentPolicy.MAX_KEYFRAMES+")";
                    if(keyframes>=ExperimentPolicy.MAX_KEYFRAMES&&state==State.MAPPING) stopMap();
                });
            } catch(Exception e) {
                post(()->{ item.anchor.detach(); detail="关键帧失败："+error(e); });
            }
        }
    }
    private void captureSingle(Frame frame) {
        try {
            if(cloudMode&&(resolved==null||resolved.getTrackingState()!=TrackingState.TRACKING)) return;
            Observation observation=FrameCapture.copy(frame);
            Transform cloudPose=cloudMode?FrameCapture.pose(resolved.getPose()).inverse().times(observation.worldFromCamera):null;
            long wall=System.currentTimeMillis(),elapsed=SystemClock.elapsedRealtime();
            trial.put("capture_wall_ms",wall).put("end_wall_ms",wall).put("end_elapsed_ms",elapsed)
                .put("camera_timestamp_ns",observation.timestampNs).put("captured_images",1)
                .put("capture_wait_ms",(SystemClock.elapsedRealtimeNanos()-operationStartNs)/1e6)
                .put("image","observation.jpg").put("image_width",observation.width).put("image_height",observation.height)
                .put("intrinsics",new JSONArray(new double[]{observation.fx,observation.fy,observation.cx,observation.cy}))
                .put("world_from_camera",ExperimentStore.pose(observation.worldFromCamera));
            trial.put("arcore_tracking_diagnostics",new JSONObject().put("non_tracking_frames_since_baseline",nonTrackingFramesSinceBaseline-baselineNonTrackingFrames)
                .put("pause_count_since_baseline",pauseCountSinceBaseline-baselinePauseCount).put("max_frame_gap_ms",maxFrameGapNs/1e6)
                .put("non_tracking_frames_total",nonTrackingFramesSinceBaseline).put("pause_count_total",pauseCountSinceBaseline)
                .put("failure_reasons_since_map_or_session",new JSONArray(trackingFailuresSinceBaseline)));
            if(comparisonAnchor!=null&&reference!=null&&comparisonAnchorTrial.equals(reference.optString("trial_id"))) {
                trial.put("arcore_baseline_anchor_tracking",comparisonAnchor.getTrackingState().name());
                if(comparisonAnchor.getTrackingState()==TrackingState.TRACKING)
                    trial.put("arcore_baseline_anchor_world_pose",ExperimentStore.pose(FrameCapture.pose(comparisonAnchor.getPose())));
            }
            try { pendingComparisonAnchor=session.createAnchor(frame.getCamera().getPose()); }
            catch(Exception e) { trial.put("arcore_anchor_creation_error",error(e)); }
            if(reference!=null) trial.put("gap_ms",ExperimentPolicy.gapMs(reference.optLong("end_wall_ms",reference.optLong("created_wall_ms")),
                reference.optLong("end_elapsed_ms"),reference.optInt("boot_count",-2),wall,elapsed,bootCount));
            cancelResolve(); state=State.PROCESSING; workerBusy=true;
            computeStarted=SystemClock.elapsedRealtime(); resetProgress("单帧定位");
            trial.put("status","processing"); persistCheckpoint();
            JSONObject record=trial,previous=reference; String id=trialId; MapData savedMap=map;
            worker.execute(()->processSingle(savedMap,observation,cloudPose,previous,id,record));
        } catch(NotYetAvailableException e) { unavailableImages++; }
        catch(Exception e) { android.util.Log.e("ARfind","单帧采集失败",e); abort("capture_error: "+error(e)); }
    }
    private void processSingle(MapData savedMap,Observation observation,Transform cloudPose,JSONObject previous,String id,JSONObject record) {
        long start=SystemClock.elapsedRealtime();
        try {
            record.put("inference_configuration",engine.configuration().id()).put("inference_threads",engine.threads())
                .put("extractor_backend",engine.configuration().extractor().name()).put("matcher_backend",engine.configuration().matcher().name());
            AbsolutePoseProvider.Snapshot prior=absolutePoseProvider.latest();
            Geometry.Solution solution=cloudPose==null?localizer.locate(savedMap,observation,prior,cancelled::get,this::onProgress):null;
            Transform pose=cloudPose!=null?cloudPose:solution==null?null:solution.mapFromCamera;
            if(pose!=null) absolutePoseProvider.submitAbsolute(observation.timestampNs,pose,
                solution==null?identityCovariance():solution.covariance6x6,
                cloudPose==null?AbsolutePoseProvider.SOURCE_VISUAL:AbsolutePoseProvider.SOURCE_CLOUD,0);
            record.put("computation_ms",SystemClock.elapsedRealtime()-start);
            if(cancelled.get()) record.put("status","cancelled");
            else if(pose==null) record.put("status","localization_failed");
            else {
                record.put("status","localized").put("map_from_camera",ExperimentStore.pose(pose))
                    .put("result",poseResult(new TimedPose(observation.timestampNs,pose,observation.worldFromCamera,solution)));
                if(solution!=null) record.put("geometry",solutionMetrics(solution));
                RoundRecord.compare(record,previous);
            }
            RoundRecord.compareArcore(record,previous);
            onProgress(new ComputeProgress("图像保存",0,1,0,-1,-1,-1,-1,Double.NaN,Double.NaN));
            store.saveImage(store.trialDirectory(id),"observation",observation);
        } catch(Exception e) {
            android.util.Log.e("ARfind","单帧实验失败",e);
            try { record.put("status","processing_error").put("error",error(e)).put("exception_stack",android.util.Log.getStackTraceString(e)); }
            catch(JSONException ignored) {}
        }
        finishRecord(id,record);
    }
    private void finishRecord(String id,JSONObject record) {
        try {
            onProgress(new ComputeProgress("记录写入",0,1,0,-1,-1,-1,-1,Double.NaN,Double.NaN));
            record.put("performance",performance.snapshot(true)).put("total_processing_ms",SystemClock.elapsedRealtime()-computeStarted);
            // 试次文件保留全部轮次，只有成功结果更新比较基准。
            store.saveTrial(id,record);
            String summary=RoundRecord.summary(record);
            post(()->{
                if("localized".equals(record.optString("status"))) {
                    reference=record;
                    if(comparisonAnchor!=null) comparisonAnchor.detach();
                    comparisonAnchor=pendingComparisonAnchor; pendingComparisonAnchor=null; comparisonAnchorTrial=id;
                    JSONObject diagnostics=record.optJSONObject("arcore_tracking_diagnostics");
                    if(diagnostics!=null) {
                        baselineNonTrackingFrames=diagnostics.optInt("non_tracking_frames_total");
                        baselinePauseCount=diagnostics.optInt("pause_count_total");
                    }
                }
                detachPendingComparisonAnchor();
                workerBusy=false; state=State.IDLE; detail="第 "+record.optInt("round_index")+" 次实验已保存"; metrics=summary; completeProgress();
            });
        } catch(Exception e) {
            post(()->{ detachPendingComparisonAnchor(); workerBusy=false; state=State.IDLE; detail="实验记录保存失败："+error(e); });
        }
    }
    private static JSONObject poseResult(TimedPose p) throws JSONException {
        JSONObject value=new JSONObject().put("camera_timestamp_ns",p.timestampNs).put("map_from_camera",ExperimentStore.pose(p.mapFromCamera))
            .put("map_from_world",ExperimentStore.pose(p.mapFromCamera.times(p.worldFromCamera.inverse())));
        if(p.solution!=null) value.put("matches",p.solution.matches).put("inliers",p.solution.inliers).put("inlier_ratio",(double)p.solution.inliers/p.solution.matches).put("reprojection_rms_px",p.solution.reprojectionRms).put("inlier_coverage",p.solution.coverage);
        return value;
    }
    public void abort(String reason) {
        if(state==State.MAPPING) { stopMap(); return; }
        if(state==State.HOSTING) { if(hosting!=null) hosting.cancel(); hosting=null; state=State.IDLE; detail="托管已取消"; return; }
        if(state==State.PROCESSING) { cancelled.set(true); detail="正在取消，等待当前推理结束"; return; }
        if(state!=State.CAPTURING&&state!=State.RESOLVING) return;
        cancelResolve();
        try {
            trial.put("status",reason).put("end_wall_ms",System.currentTimeMillis()).put("end_elapsed_ms",SystemClock.elapsedRealtime());
            JSONObject record=trial; String id=trialId;
            state=State.PROCESSING; workerBusy=true; computeStarted=SystemClock.elapsedRealtime();
            worker.execute(()->finishRecord(id,record));
        } catch(JSONException e) { state=State.IDLE; failure(e); }
    }
    public void pause() {
        pauseCountSinceBaseline++;
        abort("interrupted_background");
        if(session!=null&&!cameraPaused) session.pause(); latestFrame=null; tracking="相机已暂停";
    }
    public void resume() throws Exception { if(session!=null&&!cameraPaused) session.resume(); }
    public void resetSession() {
        if(state!=State.IDLE) { ui.message("请等待操作结束"); return; }
        detachOrigin(); detachComparisonAnchors(); cancelResolve(); if(session!=null) { session.pause(); session.close(); session=null; }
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
                    for(JSONObject value:store.readTrials()) rows.put(RoundRecord.presentation(value));
                }
            } catch(Exception e) { post(()->ui.message("记录读取失败："+error(e))); }
            consumer.accept(rows);
        });
    }
    public void benchmarkInference() {
        if (latestFrame==null || workerBusy || state!=State.IDLE || map==null) { ui.benchmarkResults("请在地图加载、相机跟踪稳定且任务空闲时测试"); return; }
        try {
            Observation sample=FrameCapture.copy(latestFrame); workerBusy=true; state=State.BENCHMARKING; detail="正在测试推理后端";
            session.pause(); cameraPaused=true; latestFrame=null;
            File folder=new File(store.root,"benchmarks/"+System.currentTimeMillis()); MapData savedMap=map;
            worker.execute(()->{
                try {
                    localizer.close(); engine.close(); engine=null;
                    JSONObject report=InferenceBenchmark.run(context,sample,savedMap,folder,status->ui.benchmarkResults(status));
                    String text=InferenceBenchmark.format(report);
                    context.getSharedPreferences("arfind",Context.MODE_PRIVATE).edit().putString("benchmark_report",text).putString("benchmark_json",report.toString()).apply();
                    ui.benchmarkResults(text);
                } catch(Exception e) { ui.benchmarkResults("推理基准失败："+error(e)); }
                finally {
                    try { if(!closed) { engine=createConfiguredEngine(); localizer=new Localizer(engine); } }
                    catch(Exception e) { ready=false; ui.benchmarkResults("模型恢复失败："+error(e)); }
                    post(()->{if(!closed) {workerBusy=false; state=State.IDLE; detail="基准结束，相机已暂停";}});
                }
            });
        } catch(Exception e) { workerBusy=false; state=State.IDLE; ui.benchmarkResults("样本采集失败："+error(e)); }
    }
    private LightGlueEngine createConfiguredEngine() throws Exception {
        var preferences=context.getSharedPreferences("arfind",Context.MODE_PRIVATE);
        String legacy=preferences.getString("inference_backend","CPU");
        String id=preferences.getString("inference_configuration","qnn_gpu_fp32");
        try { return new LightGlueEngine(context,InferenceBenchmark.configuration(id),null); }
        catch(Exception e) {
            android.util.Log.e("ARfind","所选推理配置初始化失败，采用 CPU",e);
            preferences.edit().putString("inference_configuration","cpu_3").apply();
            return new LightGlueEngine(context);
        }
    }
    public void close() {
        abort("interrupted_destroy"); closed=true; state=State.CLOSED; cancelled.set(true);
        performance.close();
        historyWorker.shutdown();
        detachOrigin(); detachComparisonAnchors(); cancelResolve(); if(hosting!=null) hosting.cancel();
        for(MappingFrame f:mappingQueue) f.anchor.detach();
        mappingQueue.clear();
        if(session!=null) { session.close(); session=null; }
        worker.execute(()->{ if(localizer!=null) localizer.close(); if(engine!=null) try { engine.close(); } catch(Exception ignored) {} }); worker.shutdown();
    }
    private void detachKeyframeAnchors() { for(Anchor anchor:keyframeAnchors) anchor.detach(); keyframeAnchors.clear(); }
    private void detachPendingComparisonAnchor() { if(pendingComparisonAnchor!=null) pendingComparisonAnchor.detach(); pendingComparisonAnchor=null; }
    private void detachComparisonAnchors() {
        detachPendingComparisonAnchor(); if(comparisonAnchor!=null) comparisonAnchor.detach(); comparisonAnchor=null; comparisonAnchorTrial="";
    }
    private void resetTrackingDiagnostics() {
        nonTrackingFramesSinceBaseline=0; pauseCountSinceBaseline=0; baselineNonTrackingFrames=0; baselinePauseCount=0;
        maxFrameGapNs=0; lastTrackingTimestamp=0; lastPointCloudSampleNs=0; pointCloudCount=0; trackingFailuresSinceBaseline.clear();
        arAnchorTracking="无参考"; arAnchorUpdateMeters=Double.NaN; arAnchorUpdateDegrees=Double.NaN;
    }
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
        float progress=phaseTotal>0?(float)phaseCompleted/phaseTotal:0;
        String info=cameraPaused?"ARCore 已暂停":String.format(Locale.CHINA,"ARCore %s · %.1f fps",tracking,latestFrame==null?0:fps);
        info+=String.format(Locale.CHINA,"\n点云 %s · 参考 %s",cameraPaused||latestFrame==null?"--":Integer.toString(pointCloudCount),
            cameraPaused?"暂停":(reference==null?"":("#"+reference.optInt("round_index")+" "))+arAnchorTracking);
        info+=!cameraPaused&&latestFrame!=null&&Double.isFinite(arAnchorUpdateMeters)
            ?String.format(Locale.CHINA,"\n参考更新 %.2f cm / %.2f°",arAnchorUpdateMeters*100,arAnchorUpdateDegrees):"\n参考更新 --";
        info+=String.format(Locale.CHINA,"\n跟踪丢失 %d 帧 · 暂停 %d 次",nonTrackingFramesSinceBaseline-baselineNonTrackingFrames,pauseCountSinceBaseline-baselinePauseCount);
        String computation=phase+(phaseTotal>0?" "+phaseCompleted+"/"+phaseTotal:"")
            +String.format(Locale.CHINA," · %.1f s",(SystemClock.elapsedRealtime()-phaseStarted)/1000.0);
        if(state==State.IDLE) computation=phase;
        if(!workUnit.isEmpty()) computation=workUnit+"\n"+computation;
        ui.update(new Snapshot(state.name(),detail,metrics,info,keyframes,points,ready,state==State.IDLE,state==State.MAPPING,reference!=null,BuildConfig.CLOUD_CONFIGURED,
            0,progress,map!=null&&(cloudMode?!map.cloudAnchorId.isEmpty():points>=24)&&state==State.IDLE,map!=null&&origin!=null&&originSession.equals(sessionId)&&BuildConfig.CLOUD_CONFIGURED,
            performance.hud(),computation,geometryHud,cameraPaused,canPauseCamera()));
    }
    private boolean canPauseCamera() { return state==State.PROCESSING||(state==State.FINALIZING&&finalGeometryFrozen); }
    public void toggleCamera() {
        if(session==null) return;
        if(!cameraPaused&&!canPauseCamera()) { ui.message("图像采集完成或地图位姿固定后可暂停相机"); return; }
        try {
            if(cameraPaused) session.resume(); else { session.pause(); pauseCountSinceBaseline++; }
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
    private static double[] identityCovariance() { double[] c=new double[36]; for(int i=0;i<6;i++) c[i*6+i]=1; return c; }
    @Override public void failure(Exception e) {
        String message=error(e);
        if(!message.equals(detail)) android.util.Log.e("ARfind","状态 "+state+"，会话 "+sessionId,e);
        detail=message;
    }
    private void post(Runnable callback) { if(!closed) callbacks.add(callback); }
    private static String error(Exception e) { return e.getClass().getSimpleName()+": "+(e.getMessage()==null?"未知错误":e.getMessage()); }
    private record TimedPose(long timestampNs,Transform mapFromCamera,Transform worldFromCamera,Geometry.Solution solution) {}
}
