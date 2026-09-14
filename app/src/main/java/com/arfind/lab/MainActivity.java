package com.arfind.lab;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.Insets;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import com.arfind.lab.ar.*;
import com.arfind.lab.vision.InferenceBenchmark;
import com.google.ar.core.*;
import org.json.*;
import java.io.*;
import java.util.Locale;

public final class MainActivity extends Activity implements ExperimentController.Ui {
    private static final int CAMERA_REQUEST=10,EXPORT_REQUEST=11;
    private static final int BACKGROUND=0xff151719,SURFACE=0xff222629,TEXT=0xfff3f5f6,MUTED=0xffb4bfc5,ACCENT=0xff58dec0;
    private GLSurfaceView cameraView;
    private ExperimentController controller;
    private LinearLayout root,controls,recordRows,experiment;
    private FrameLayout body,preview;
    private ScrollView records,controlScroll;
    private DisplayManager displayManager;
    private final DisplayManager.DisplayListener displayListener=new DisplayManager.DisplayListener() {
        public void onDisplayAdded(int displayId) {}
        public void onDisplayRemoved(int displayId) {}
        public void onDisplayChanged(int displayId) { updateRotation(); }
    };
    private TextView status,tracking,mapSummary,result,recordStatus,performanceHud,computeHud,geometryHud,cameraOff;
    private ProgressBar progress;
    private Button mapButton,experimentButton,experimentTab,recordTab;
    private ImageButton stopButton,menuButton,cameraButton;
    private boolean slowRender;
    private final android.os.Handler renderHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable renderHeartbeat=new Runnable() {
        public void run() { if(resumed&&slowRender) { cameraView.requestRender(); renderHandler.postDelayed(this,250); } }
    };
    private RadioButton localMode,cloudMode;
    private boolean resumed,installRequested,recordsVisible,selectedCloudMode;
    private volatile int displayRotation;
    private ExperimentController.Snapshot latest;
    private JSONArray historyRecords=new JSONArray();
    private String selectedMap="";
    private int historyGeneration;
    private ScrollView backendPage;
    private TextView backendResults;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state); getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setDecorFitsSystemWindows(false);
        displayManager=getSystemService(DisplayManager.class);
        controller=new ExperimentController(this,this);
        cameraView=new GLSurfaceView(this); cameraView.setEGLContextClientVersion(3); cameraView.setPreserveEGLContextOnPause(true);
        cameraView.setRenderer(new CameraRenderer(controller)); cameraView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        buildLayout();
    }
    private void buildLayout() {
        root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(BACKGROUND);
        root.setOnApplyWindowInsetsListener((view,insets)->{
            Insets safe=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            view.setPadding(safe.left,safe.top,safe.right,safe.bottom); return insets;
        });
        LinearLayout header=row(); header.setPadding(dp(16),dp(3),dp(8),dp(3));
        TextView title=text("ARfind",22,TEXT); title.setTypeface(null,Typeface.BOLD); header.addView(title,new LinearLayout.LayoutParams(0,dp(52),1)); title.setGravity(Gravity.CENTER_VERTICAL);
        experimentTab=tab("实验",()->showRecords(false)); recordTab=tab("记录",()->showRecords(true));
        header.addView(experimentTab); header.addView(recordTab);
        menuButton=icon(android.R.drawable.ic_menu_more,"更多操作",this::openMenu); header.addView(menuButton,new LinearLayout.LayoutParams(dp(48),dp(48)));
        root.addView(header);
        body=new FrameLayout(this); root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        boolean landscape=getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        experiment=new LinearLayout(this); experiment.setOrientation(landscape?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL); body.addView(experiment,new FrameLayout.LayoutParams(-1,-1));
        preview=new FrameLayout(this); preview.setBackgroundColor(Color.BLACK); preview.addView(cameraView,new FrameLayout.LayoutParams(-1,-1));
        experiment.addView(preview,landscape?new LinearLayout.LayoutParams(0,-1,1):new LinearLayout.LayoutParams(-1,0,1));
        tracking=text("等待相机",12,TEXT); tracking.setPadding(dp(12),dp(8),dp(12),dp(8)); tracking.setBackgroundColor(0xcc151719);
        FrameLayout.LayoutParams trackingParams=new FrameLayout.LayoutParams(-1,-2,Gravity.TOP); preview.addView(tracking,trackingParams);
        TextView cameraLabel=text("CAMERA  /  ARCORE",11,Color.WHITE); cameraLabel.setPadding(dp(12),dp(6),dp(12),dp(6)); cameraLabel.setBackgroundColor(0x99151719);
        preview.addView(cameraLabel,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.START));
        cameraOff=text("相机已暂停",18,TEXT); cameraOff.setGravity(Gravity.CENTER); cameraOff.setVisibility(View.GONE);
        preview.addView(cameraOff,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout hud=new LinearLayout(this); hud.setOrientation(LinearLayout.VERTICAL); hud.setPadding(dp(12),dp(8),dp(12),dp(8)); hud.setBackgroundColor(0xdd151719);
        performanceHud=text("",12,MUTED); computeHud=text("",13,TEXT); geometryHud=text("",12,ACCENT);
        hud.addView(performanceHud); hud.addView(computeHud); hud.addView(geometryHud);
        FrameLayout.LayoutParams hudParams=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM); hudParams.bottomMargin=dp(30); preview.addView(hud,hudParams);
        controlScroll=new ScrollView(this); controlScroll.setFillViewport(false); controlScroll.setBackgroundColor(BACKGROUND);
        int screenHeight=(int)(getResources().getDisplayMetrics().heightPixels/getResources().getDisplayMetrics().density);
        experiment.addView(controlScroll,landscape?new LinearLayout.LayoutParams(dp(320),-1):new LinearLayout.LayoutParams(-1,dp(Math.min(310,Math.max(245,screenHeight*2/5)))));
        controls=new LinearLayout(this); controls.setOrientation(LinearLayout.VERTICAL); controls.setPadding(dp(16),dp(10),dp(16),dp(12)); controlScroll.addView(controls);
        RadioGroup modes=new RadioGroup(this); modes.setOrientation(RadioGroup.HORIZONTAL);
        localMode=new RadioButton(this); localMode.setId(View.generateViewId()); localMode.setText("LightGlue"); localMode.setTextSize(14); localMode.setTextColor(TEXT);
        cloudMode=new RadioButton(this); cloudMode.setId(View.generateViewId()); cloudMode.setText("Cloud Anchors"); cloudMode.setTextSize(14); cloudMode.setTextColor(TEXT);
        modes.addView(localMode,new RadioGroup.LayoutParams(0,dp(44),1)); modes.addView(cloudMode,new RadioGroup.LayoutParams(0,dp(44),1));
        if(selectedCloudMode) cloudMode.setChecked(true); else localMode.setChecked(true);
        modes.setOnCheckedChangeListener((group,id)->{ selectedCloudMode=id==cloudMode.getId(); boolean selected=selectedCloudMode; cameraView.queueEvent(()->controller.setCloudMode(selected)); }); controls.addView(modes);
        mapSummary=text("地图尚未建立",12,MUTED); controls.addView(mapSummary);
        status=text("正在加载模型与地图",14,TEXT); status.setPadding(0,dp(7),0,dp(4)); controls.addView(status);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal); progress.setMax(1000); controls.addView(progress,new LinearLayout.LayoutParams(-1,dp(5)));
        LinearLayout mapping=row(); mapButton=command("开始建图",()->{
            if(latest!=null&&latest.mapping()) { cameraView.queueEvent(controller::stopMap); return; }
            if(latest!=null&&latest.keyframes()>0) new AlertDialog.Builder(this).setTitle("建立新地图").setMessage("当前地图与参考将切换到新实验，已保存记录保留。").setNegativeButton("取消",null).setPositiveButton("开始",(d,w)->cameraView.queueEvent(controller::startMap)).show();
            else cameraView.queueEvent(controller::startMap);
        });
        mapping.addView(mapButton,new LinearLayout.LayoutParams(0,dp(50),1)); stopButton=icon(android.R.drawable.ic_menu_close_clear_cancel,"停止当前操作",()->cameraView.queueEvent(()->controller.abort("cancelled_by_user")));
        mapping.addView(stopButton,new LinearLayout.LayoutParams(dp(50),dp(50))); controls.addView(mapping);
        cameraButton=icon(android.R.drawable.ic_menu_camera,"暂停相机",()->cameraView.queueEvent(controller::toggleCamera));
        mapping.addView(cameraButton,new LinearLayout.LayoutParams(dp(50),dp(50)));
        LinearLayout measurements=row(); experimentButton=command("单次定位",()->cameraView.queueEvent(controller::startExperiment));
        measurements.addView(experimentButton,new LinearLayout.LayoutParams(0,dp(50),1)); controls.addView(measurements);
        result=text("",13,ACCENT); result.setPadding(0,dp(6),0,0); controls.addView(result);
        records=new ScrollView(this); records.setBackgroundColor(BACKGROUND); records.setFillViewport(true);
        recordRows=new LinearLayout(this); recordRows.setOrientation(LinearLayout.VERTICAL); recordRows.setPadding(dp(16),dp(12),dp(16),dp(20)); records.addView(recordRows); body.addView(records,new FrameLayout.LayoutParams(-1,-1));
        setContentView(root); root.requestApplyInsets(); showRecords(recordsVisible); updateRotation(); if(latest!=null) update(latest);
    }
    private void showRecords(boolean value) {
        recordsVisible=value; records.setVisibility(value?View.VISIBLE:View.GONE);
        experimentTab.setTextColor(value?MUTED:ACCENT); recordTab.setTextColor(value?ACCENT:MUTED);
        if(value) refreshHistory();
    }
    private void refreshHistory() {
        int request=++historyGeneration;
        recordRows.removeAllViews(); recordRows.addView(text("正在读取实验记录",15,TEXT));
        controller.history(values->runOnUiThread(()->{
            if(isFinishing()||!recordsVisible||request!=historyGeneration) return;
            historyRecords=values; renderHistory(values);
        }));
    }
    private void renderHistory(JSONArray values) {
        runOnUiThread(()->{
            if(isFinishing()||!recordsVisible) return;
            recordRows.removeAllViews();
            LinearLayout toolbar=row(); recordStatus=text("实验记录 · "+values.length(),18,TEXT); toolbar.addView(recordStatus,new LinearLayout.LayoutParams(0,dp(48),1));
            toolbar.addView(icon(android.R.drawable.ic_popup_sync,"刷新记录",this::refreshHistory),new LinearLayout.LayoutParams(dp(48),dp(48))); recordRows.addView(toolbar);
            java.util.List<String> maps=new java.util.ArrayList<>(); maps.add("");
            java.util.List<String> labels=new java.util.ArrayList<>(); labels.add("全部地图");
            for(int i=0;i<values.length();i++) {
                String map=values.optJSONObject(i).optString("map_id");
                if(!maps.contains(map)) { maps.add(map); labels.add("地图 "+map.substring(0,Math.min(8,map.length()))); }
            }
            Spinner filter=new Spinner(this); ArrayAdapter<String> adapter=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,labels); filter.setAdapter(adapter);
            int selected=Math.max(0,maps.indexOf(selectedMap)); filter.setSelection(selected); recordRows.addView(filter,new LinearLayout.LayoutParams(-1,dp(48)));
            filter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                public void onNothingSelected(AdapterView<?> parent) {}
                public void onItemSelected(AdapterView<?> parent,View view,int position,long id) {
                    if(!maps.get(position).equals(selectedMap)) { selectedMap=maps.get(position); renderHistory(historyRecords); }
                }
            });
            if(values.length()==0) { TextView empty=text("暂无已保存试次",14,MUTED); empty.setPadding(0,dp(20),0,0); recordRows.addView(empty); }
            for(int i=0;i<values.length();i++) {
                JSONObject item=values.optJSONObject(i); if(item==null) continue;
                if(!selectedMap.isEmpty()&&!selectedMap.equals(item.optString("map_id"))) continue;
                TextView heading=text(item.optString("title"),16,TEXT); heading.setTypeface(null,Typeface.BOLD); heading.setPadding(0,dp(20),0,dp(8)); recordRows.addView(heading);
                TextView meta=text("地图 "+item.optString("map_id").substring(0,Math.min(8,item.optString("map_id").length()))+" · "+item.optString("metadata"),12,MUTED); recordRows.addView(meta);
                TextView movement=text(item.optString("movement"),16,ACCENT); movement.setPadding(0,dp(12),0,dp(8)); movement.setTextIsSelectable(true); recordRows.addView(movement);
                recordRows.addView(text(item.optString("quality"),13,TEXT));
                TextView timing=text(item.optString("timing"),13,MUTED); timing.setPadding(0,dp(8),0,dp(4)); recordRows.addView(timing);
                Button details=command("详细数据",()->showRecord(item)); recordRows.addView(details,new LinearLayout.LayoutParams(-1,dp(48)));
                View divider=new View(this); divider.setBackgroundColor(SURFACE); recordRows.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));
            }
        });
    }
    private void showRecord(JSONObject item) {
        ScrollView scroll=new ScrollView(this); TextView content=text(item.optString("detail"),13,TEXT); content.setTextIsSelectable(true); content.setPadding(dp(18),dp(12),dp(18),dp(12)); scroll.addView(content);
        new AlertDialog.Builder(this).setTitle(item.optString("id")).setView(scroll).setPositiveButton("关闭",null).show();
    }
    private void openMenu() {
        PopupMenu menu=new PopupMenu(this,menuButton);
        menu.getMenu().add(0,1,0,"重启 AR 会话").setEnabled(latest!=null&&latest.idle());
        menu.getMenu().add(0,2,1,"托管 Cloud Anchor").setEnabled(latest!=null&&latest.idle()&&latest.canHost());
        menu.getMenu().add(0,3,2,"导出实验 ZIP").setEnabled(latest!=null&&latest.idle());
        menu.getMenu().add(0,4,3,"推理后端");
        menu.getMenu().add(0,5,4,"设备与模型");
        menu.setOnMenuItemClickListener(item->{
            if(item.getItemId()==1) cameraView.queueEvent(()->{
                if(!controller.idle()) return; controller.resetSession();
                try { Session session=createSession(); controller.attachSession(session); session.resume(); }
                catch(Exception e) { message("会话启动失败："+e.getMessage()); }
            });
            else if(item.getItemId()==2) new AlertDialog.Builder(this).setTitle("托管 Cloud Anchor").setMessage("将本次场景特征提交至 Google ARCore 服务，有效期 1 天。").setNegativeButton("取消",null).setPositiveButton("托管",(d,w)->cameraView.queueEvent(controller::hostCloud)).show();
            else if(item.getItemId()==3) {
                Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE,"ARfind-"+System.currentTimeMillis()+".zip"); startActivityForResult(intent,EXPORT_REQUEST);
            } else if(item.getItemId()==4) showBackendPage();
            else showDevice(); return true;
        }); menu.show();
    }
    private void showDevice() {
        String text=android.os.Build.MANUFACTURER+" "+android.os.Build.MODEL+"\nAndroid "+android.os.Build.VERSION.RELEASE+" / API "+android.os.Build.VERSION.SDK_INT+"\n\nARCore 1.56.0\nONNX Runtime 1.23.2 · CPU 3 线程\nOpenCV 4.12.0\nSuperPoint 512 + LightGlue\n\nCloud API Key："+(BuildConfig.CLOUD_CONFIGURED?"已配置":"待配置")+"\n版本 "+BuildConfig.VERSION_NAME;
        new AlertDialog.Builder(this).setTitle("设备与模型").setMessage(text).setPositiveButton("关闭",null).show();
    }
    @Override protected void onResume() {
        super.onResume(); resumed=true; updateRotation();
        displayManager.registerDisplayListener(displayListener,new android.os.Handler(getMainLooper()));
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA_REQUEST); return; }
        startCamera();
    }
    private void startCamera() {
        try {
            if(ArCoreApk.getInstance().requestInstall(this,!installRequested)==ArCoreApk.InstallStatus.INSTALL_REQUESTED) { installRequested=true; return; }
            if(controller.session()==null) controller.attachSession(createSession());
            controller.resume(); cameraView.onResume(); if(slowRender) { renderHandler.removeCallbacks(renderHeartbeat); renderHandler.post(renderHeartbeat); }
        } catch(Exception e) { cameraView.onResume(); message("ARCore 启动失败："+e.getClass().getSimpleName()+" "+e.getMessage()); }
    }
    private Session createSession() throws Exception {
        Session session=new Session(this);
        try {
            Config config=new Config(session); config.setFocusMode(Config.FocusMode.AUTO); config.setUpdateMode(Config.UpdateMode.LATEST_CAMERA_IMAGE);
            config.setPlaneFindingMode(Config.PlaneFindingMode.DISABLED); config.setLightEstimationMode(Config.LightEstimationMode.DISABLED);
            config.setCloudAnchorMode(BuildConfig.CLOUD_CONFIGURED?Config.CloudAnchorMode.ENABLED:Config.CloudAnchorMode.DISABLED);
            session.configure(config); return session;
        } catch(Exception e) { session.close(); throw e; }
    }
    @Override protected void onPause() { resumed=false; renderHandler.removeCallbacks(renderHeartbeat); displayManager.unregisterDisplayListener(displayListener); cameraView.onPause(); controller.pause(); super.onPause(); }
    @Override protected void onDestroy() { controller.close(); super.onDestroy(); }
    @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(requestCode,permissions,results);
        if(requestCode==CAMERA_REQUEST&&results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED) { if(resumed) startCamera(); }
        else if(requestCode==CAMERA_REQUEST) { cameraView.onResume(); new AlertDialog.Builder(this).setTitle("需要相机权限").setMessage("在系统设置中允许 ARfind 使用相机。").setPositiveButton("打开设置",(d,w)->startActivity(new Intent(SettingsAction(),Uri.parse("package:"+getPackageName())))).setNegativeButton("关闭",null).show(); }
    }
    private String SettingsAction() { return android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS; }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data) {
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode==EXPORT_REQUEST&&resultCode==RESULT_OK&&data!=null&&data.getData()!=null) {
            try { OutputStream stream=getContentResolver().openOutputStream(data.getData()); if(stream!=null) cameraView.queueEvent(()->controller.export(stream)); }
            catch(IOException e) { message("导出文件创建失败："+e.getMessage()); }
        }
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        // 只调整现有容器尺寸，保持 Surface 的父节点、GL 线程和 Session 连续。
        updateRotation();
        boolean landscape=configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        experiment.setOrientation(landscape?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        preview.setLayoutParams(landscape?new LinearLayout.LayoutParams(0,-1,1):new LinearLayout.LayoutParams(-1,0,1));
        int height=configuration.screenHeightDp;
        controlScroll.setLayoutParams(landscape?new LinearLayout.LayoutParams(dp(320),-1):new LinearLayout.LayoutParams(-1,dp(Math.min(310,Math.max(245,height*2/5)))));
        root.requestApplyInsets();
    }
    private void updateRotation() { displayRotation=getDisplay()==null?0:getDisplay().getRotation(); }
    public int rotation() { return displayRotation; }
    @Override public void update(ExperimentController.Snapshot snapshot) {
        runOnUiThread(()->{
            if(isFinishing()) return;
            boolean completed=latest!=null&&!latest.idle()&&snapshot.idle(); latest=snapshot;
            if(completed&&recordsVisible) refreshHistory();
            status.setText(snapshot.detail()); tracking.setText(snapshot.tracking()); mapSummary.setText("关键帧 "+snapshot.keyframes()+"   三维点 "+snapshot.points());
            performanceHud.setText(snapshot.performance()); computeHud.setText(snapshot.computation()); geometryHud.setText(snapshot.geometry());
            cameraOff.setVisibility(snapshot.cameraPaused()?View.VISIBLE:View.GONE);
            cameraButton.setEnabled(snapshot.cameraPaused()||snapshot.canPauseCamera());
            cameraButton.setColorFilter(snapshot.cameraPaused()?ACCENT:TEXT);
            cameraButton.setAlpha(cameraButton.isEnabled()?1f:0.35f);
            cameraButton.setContentDescription(snapshot.cameraPaused()?"恢复相机":"暂停相机"); cameraButton.setTooltipText(snapshot.cameraPaused()?"恢复相机":"采集后的计算与地图复算可暂停相机");
            if(slowRender!=snapshot.cameraPaused()) {
                slowRender=snapshot.cameraPaused(); cameraView.setRenderMode(slowRender?GLSurfaceView.RENDERMODE_WHEN_DIRTY:GLSurfaceView.RENDERMODE_CONTINUOUSLY);
                renderHandler.removeCallbacks(renderHeartbeat); if(slowRender&&resumed) renderHandler.post(renderHeartbeat);
            }
            progress.setProgress((int)(snapshot.progress()*1000));
            mapButton.setText(snapshot.mapping()?"完成建图":"开始建图"); mapButton.setEnabled((snapshot.idle()&&snapshot.ready())||snapshot.mapping());
            experimentButton.setEnabled(snapshot.idle()&&snapshot.ready()&&snapshot.canReference()&&!snapshot.cameraPaused());
            experimentButton.setText("单次定位");
            stopButton.setEnabled(!snapshot.idle()&&!snapshot.state().equals("LOADING")&&!snapshot.state().equals("EXPORTING"));
            localMode.setEnabled(snapshot.idle()); cloudMode.setEnabled(snapshot.idle()&&snapshot.cloudConfigured());
            result.setText(snapshot.metrics());
        });
    }
    public void message(String text) { runOnUiThread(()->{ if(!isFinishing()) Toast.makeText(this,text,Toast.LENGTH_LONG).show(); }); }
    private void showBackendPage() {
        if(backendPage!=null) { backendPage.setVisibility(View.VISIBLE); backendPage.bringToFront(); return; }
        backendPage=new ScrollView(this); backendPage.setBackgroundColor(BACKGROUND);
        LinearLayout content=new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL); content.setPadding(dp(16),dp(12),dp(16),dp(24)); backendPage.addView(content);
        LinearLayout header=row(); header.addView(text("推理后端",20,TEXT),new LinearLayout.LayoutParams(0,dp(48),1));
        header.addView(icon(android.R.drawable.ic_menu_close_clear_cancel,"关闭",()->backendPage.setVisibility(View.GONE)),new LinearLayout.LayoutParams(dp(48),dp(48))); content.addView(header);
        var preferences=getSharedPreferences("arfind",MODE_PRIVATE);
        TextView selection=text("默认配置 · 重启应用后生效",13,MUTED); content.addView(selection);
        RadioGroup group=new RadioGroup(this); group.setOrientation(RadioGroup.VERTICAL);
        String selected=preferences.getString("inference_configuration","qnn_gpu_fp32");
        for(var config:InferenceBenchmark.configurations()) {
            RadioButton option=new RadioButton(this); option.setId(View.generateViewId()); option.setText(config.id()); option.setTextColor(TEXT); option.setTextSize(14); option.setMinHeight(dp(44));
            group.addView(option,new RadioGroup.LayoutParams(-1,-2)); option.setChecked(config.id().equals(selected));
            option.setOnClickListener(v->{
                boolean verified=config.id().equals("cpu_original")||config.id().equals("qnn_gpu_fp32");
                try {
                    JSONArray results=new JSONObject(preferences.getString("benchmark_json","{}")).optJSONArray("configurations");
                    if(results!=null) for(int i=0;i<results.length();i++) { JSONObject result=results.getJSONObject(i); if(config.id().equals(result.optString("id"))) verified|=result.optBoolean("selection_verified"); }
                } catch(JSONException ignored) {}
                if(verified) { preferences.edit().putString("inference_configuration",config.id()).apply(); selection.setText("默认："+config.id()+" · 重启应用后生效"); }
                else { group.clearCheck(); selection.setText(config.id()+" 尚未通过完整测试；默认配置保持 "+preferences.getString("inference_configuration","qnn_gpu_fp32")); }
            });
        }
        content.addView(group);
        content.addView(command("开始基准测试",()->{ backendResults.setText("正在准备样本"); cameraView.queueEvent(controller::benchmarkInference); }),new LinearLayout.LayoutParams(-1,dp(48)));
        backendResults=text(preferences.getString("benchmark_report","暂无测试结果"),14,TEXT); backendResults.setTextIsSelectable(true); backendResults.setPadding(0,dp(16),0,0); content.addView(backendResults);
        body.addView(backendPage,new FrameLayout.LayoutParams(-1,-1));
    }
    public void benchmarkResults(String value) { runOnUiThread(()->{ if(!isFinishing()&&backendResults!=null) backendResults.setText(value); }); }
    private TextView text(String value,int sp,int color) { TextView view=new TextView(this); view.setText(value); view.setTextSize(sp); view.setTextColor(color); view.setFontFeatureSettings("tnum"); view.setIncludeFontPadding(true); return view; }
    private LinearLayout row() { LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL); return row; }
    private Button command(String title,Runnable action) { Button button=new Button(this); button.setText(title); button.setTextSize(14); button.setAllCaps(false); button.setTextColor(TEXT); button.setMinWidth(0); button.setMinimumWidth(0); button.setPadding(dp(6),0,dp(6),0); button.setOnClickListener(v->action.run()); return button; }
    private Button tab(String title,Runnable action) { Button button=command(title,action); button.setBackgroundColor(Color.TRANSPARENT); button.setLayoutParams(new LinearLayout.LayoutParams(dp(56),dp(48))); return button; }
    private ImageButton icon(int resource,String description,Runnable action) { ImageButton button=new ImageButton(this); button.setImageResource(resource); button.setColorFilter(TEXT); button.setBackgroundColor(Color.TRANSPARENT); button.setContentDescription(description); button.setTooltipText(description); button.setOnClickListener(v->action.run()); return button; }
    private int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }
}
