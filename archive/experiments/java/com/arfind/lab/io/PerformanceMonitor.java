package com.arfind.lab.io;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

/** 每秒采样进程资源，阶段计时与相机事件随实验一同导出。 */
public final class PerformanceMonitor implements AutoCloseable {
    private final Context context;
    private final PowerManager power;
    private final ScheduledExecutorService sampler=Executors.newSingleThreadScheduledExecutor();
    private final List<JSONObject> samples=new ArrayList<>(),events=new ArrayList<>();
    private volatile String hud="性能采样中";
    private long lastWall=SystemClock.elapsedRealtime(),lastCpu=android.os.Process.getElapsedCpuTime();
    private long started,startedCpu;
    private String operation="";
    private boolean active;
    private long droppedSamples;
    public PerformanceMonitor(Context context) {
        this.context=context; power=context.getSystemService(PowerManager.class);
        sampler.scheduleAtFixedRate(this::sample,0,1,TimeUnit.SECONDS);
    }
    public synchronized void begin(String name) {
        operation=name; started=SystemClock.elapsedRealtime(); startedCpu=android.os.Process.getElapsedCpuTime();
        samples.clear(); events.clear(); droppedSamples=0; active=true;
    }
    public synchronized void event(String stage,JSONObject data) {
        if(!active) return;
        try {
            events.add(new JSONObject().put("elapsed_ms",SystemClock.elapsedRealtime()-started).put("stage",stage).put("data",data));
        } catch(JSONException e) { android.util.Log.e("ARfind","性能事件记录失败",e); }
    }
    public synchronized JSONObject snapshot(boolean finish) throws JSONException {
        JSONObject totals=new JSONObject(),stageStats=new JSONObject(); int peakPss=0;
        Map<String,List<Double>> durations=new LinkedHashMap<>();
        for(JSONObject event:events) {
            String stage=event.getString("stage"); double ms=event.getJSONObject("data").optDouble("duration_ms",0);
            if(ms>0) { totals.put(stage,totals.optDouble(stage,0)+ms); durations.computeIfAbsent(stage,k->new ArrayList<>()).add(ms); }
        }
        for(Map.Entry<String,List<Double>> entry:durations.entrySet()) { List<Double> values=entry.getValue(); Collections.sort(values); stageStats.put(entry.getKey(),new JSONObject().put("count",values.size()).put("p50_ms",percentile(values,.5)).put("p95_ms",percentile(values,.95)).put("min_ms",values.get(0)).put("max_ms",values.get(values.size()-1))); }
        for(JSONObject sample:samples) peakPss=Math.max(peakPss,sample.optInt("pss_kb"));
        JSONObject result=new JSONObject().put("operation",operation).put("wall_ms",SystemClock.elapsedRealtime()-started)
            .put("process_cpu_ms",android.os.Process.getElapsedCpuTime()-startedCpu)
            .put("cpu_percent_basis","one_core_100_percent").put("sampling_interval_ms",1000)
            .put("samples",new JSONArray(samples)).put("events",new JSONArray(events)).put("dropped_samples",droppedSamples)
            .put("stage_totals_ms",totals).put("stage_stats",stageStats).put("peak_pss_kb",peakPss);
        if(finish) active=false;
        return result;
    }
    public String hud() { return hud; }
    private static double percentile(List<Double> values,double q) { if(values.isEmpty()) return 0; double index=q*(values.size()-1); int low=(int)Math.floor(index), high=(int)Math.ceil(index); return values.get(low)+(values.get(high)-values.get(low))*(index-low); }
    private void sample() {
        try {
            long now=SystemClock.elapsedRealtime(),cpu=android.os.Process.getElapsedCpuTime();
            double usage=100.0*Math.max(0,cpu-lastCpu)/Math.max(1,now-lastWall); lastCpu=cpu; lastWall=now;
            Debug.MemoryInfo memory=new Debug.MemoryInfo(); Debug.getMemoryInfo(memory);
            long heap=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
            int thermal=power.getCurrentThermalStatus();
            Intent battery=context.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            double temperature=battery!=null&&battery.hasExtra(BatteryManager.EXTRA_TEMPERATURE)?battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,0)/10.0:Double.NaN;
            int level=battery==null?-1:battery.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);
            int scale=battery==null?-1:battery.getIntExtra(BatteryManager.EXTRA_SCALE,-1);
            int percent=level>=0&&scale>0?Math.round(100f*level/scale):-1;
            JSONObject value=new JSONObject().put("elapsed_realtime_ms",now).put("process_cpu_percent_one_core",usage)
                .put("logical_processors",Runtime.getRuntime().availableProcessors()).put("pss_kb",memory.getTotalPss())
                .put("java_heap_bytes",heap).put("native_heap_bytes",Debug.getNativeHeapAllocatedSize())
                .put("thermal_status",thermal).put("battery_temperature_c",Double.isFinite(temperature)?temperature:JSONObject.NULL)
                .put("battery_percent",percent>=0?percent:JSONObject.NULL);
            String[] labels={"正常","轻度","中度","严重","临界","紧急","关机"};
            hud=String.format(Locale.CHINA,"CPU 单核 %.0f%% · PSS %.0f MB\n电池 %s · 温控 %s",usage,memory.getTotalPss()/1024.0,
                Double.isFinite(temperature)?String.format(Locale.CHINA,"%.1f°C",temperature):"--",labels[Math.max(0,Math.min(thermal,6))]);
            synchronized(this) { if(active) { if(samples.size()==3600) { samples.remove(0); droppedSamples++; } samples.add(value); } }
        } catch(Exception e) { android.util.Log.e("ARfind","性能采样失败",e); }
    }
    @Override public void close() { sampler.shutdownNow(); }
}
