package com.arfind.lab.vision;

import android.content.Context;
import android.os.*;
import ai.onnxruntime.OrtEnvironment;
import com.arfind.lab.core.*;
import com.arfind.lab.io.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;

/** 计时和算子跟踪分开执行，使用同一图像及地图特征，并持久保存全部采样。 */
public final class InferenceBenchmark {
    public static List<LightGlueEngine.Configuration> configurations() {
        var cpu=LightGlueEngine.Backend.CPU; var qnn=LightGlueEngine.Backend.QNN_GPU;
        return List.of(
            new LightGlueEngine.Configuration("cpu_2",cpu,cpu,2,false,false,false),
            new LightGlueEngine.Configuration("cpu_3",cpu,cpu,3,false,false,false),
            new LightGlueEngine.Configuration("cpu_4",cpu,cpu,4,false,false,false),
            new LightGlueEngine.Configuration("qnn_gpu_fp32",qnn,qnn,3,false,false,false));
    }
    public static LightGlueEngine.Configuration configuration(String id) {
        return configurations().stream().filter(c->c.id().equals(id)).findFirst().orElse(configurations().get(0));
    }
    public static JSONObject run(Context context,Observation sample,MapData map,File folder,Consumer<String> progress) throws Exception {
        if(!folder.isDirectory()&&!folder.mkdirs()) throw new IOException("基准目录创建失败");
        if(map==null||map.frames.isEmpty()) throw new IOException("需要地图关键帧作为不同视角的匹配样本");
        PowerManager power=context.getSystemService(PowerManager.class);
        JSONObject report=new JSONObject().put("schema_version",3).put("started_wall_ms",System.currentTimeMillis())
            .put("device",Build.MANUFACTURER+" "+Build.MODEL).put("android",Build.VERSION.SDK_INT)
            .put("ort_version",OrtEnvironment.getEnvironment().getVersion())
            .put("available_providers",OrtEnvironment.getAvailableProviders().toString())
            .put("map_id",map.id).put("width",sample.width).put("height",sample.height)
            .put("keypoint_limit",LightGlueEngine.KEYPOINT_LIMIT)
            .put("model_input",LightGlueEngine.MODEL_WIDTH+"x"+LightGlueEngine.MODEL_HEIGHT)
            .put("warmups_per_block",2).put("samples_per_block",5).put("order","forward_then_reverse")
            .put("camera_policy","调用方暂停相机；诊断独占模型会话")
            .put("timing_scope","extract 包含输入输出转换；match 使用缓存地图特征；两者之和是单图对推理")
            .put("thermal_start",power.getCurrentThermalStatus());
        report.put("apk_last_update_ms",context.getPackageManager().getPackageInfo(context.getPackageName(),0).lastUpdateTime);
        try(InputStream input=context.getAssets().open("models/manifest.json")) {
            report.put("model_manifest",new JSONArray(new String(IoUtil.readAll(input),StandardCharsets.UTF_8)));
        }
        try(OutputStream out=new FileOutputStream(new File(folder,"query.gray"))) { out.write(sample.gray); }
        report.put("observation",new JSONObject().put("timestamp_ns",sample.timestampNs).put("fx",sample.fx).put("fy",sample.fy)
            .put("cx",sample.cx).put("cy",sample.cy).put("world_from_camera",ExperimentStore.pose(sample.worldFromCamera)));
        Features canonical;
        try(var engine=new LightGlueEngine(context,configurations().get(0),null)) { canonical=engine.extract(sample); }
        // 样本选择独立于后端计时；地图中取视觉对应最多的真实关键帧。
        int referenceIndex=0,bestCount=-1;
        List<LightGlueEngine.Match> referenceMatches=List.of();
        try(var engine=new LightGlueEngine(context)) {
            for(int i=0;i<map.frames.size();i+=Math.max(1,map.frames.size()/8)) {
                var matches=engine.match(map.frames.get(i).features,canonical);
                if(matches.size()>bestCount) { referenceIndex=i; bestCount=matches.size(); referenceMatches=matches; }
            }
        }
        Features reference=map.frames.get(referenceIndex).features;
        report.put("reference_keyframe",referenceIndex).put("reference_matches",bestCount)
            .put("query_keypoints",canonical.keypoints.length).put("reference_keypoints",reference.keypoints.length);
        JSONArray entries=new JSONArray(); report.put("configurations",entries);
        Map<String,JSONObject> byId=new LinkedHashMap<>();
        for(var config:configurations()) {
            JSONObject entry=new JSONObject().put("id",config.id()).put("extractor",config.extractor().name()).put("matcher",config.matcher().name())
                .put("threads",config.threads()).put("spinning",config.spinning())
                .put("nnapi_cpu_disabled",config.nnapiCpuDisabled()).put("nnapi_fp16",config.nnapiFp16()).put("samples",new JSONArray()).put("initializations_ms",new JSONArray());
            entries.put(entry); byId.put(config.id(),entry);
        }
        File output=new File(folder,"report.json"); ExperimentStore.writeJson(output,report);
        for(int block=0;block<2;block++) {
            List<LightGlueEngine.Configuration> order=new ArrayList<>(configurations()); if(block==1) Collections.reverse(order);
            for(var config:order) {
                JSONObject entry=byId.get(config.id()); progress.accept(config.id()+" · 第 "+(block+1)+"/2 组");
                if(entry.optBoolean("slow")||"failed".equals(entry.optString("status"))) continue;
                long start=System.nanoTime();
                try(var engine=new LightGlueEngine(context,config,null)) {
                    entry.getJSONArray("initializations_ms").put(ms(start));
                    boolean slow=false;
                    for(int i=0;i<2;i++) {
                        long warmStart=System.nanoTime(); engine.match(reference,engine.extract(sample));
                        if(ms(warmStart)>5000) { slow=true; break; }
                    }
                    if(slow) { entry.put("slow",true).put("status","too_slow"); continue; }
                    for(int i=0;i<5;i++) {
                        long cpu=android.os.Process.getElapsedCpuTime(); start=System.nanoTime();
                        Features query=engine.extract(sample); double extract=ms(start); start=System.nanoTime();
                        var matches=engine.match(reference,query); double match=ms(start);
                        JSONObject row=new JSONObject().put("block",block).put("extract_ms",extract).put("match_ms",match)
                            .put("pair_ms",extract+match).put("cpu_ms",android.os.Process.getElapsedCpuTime()-cpu)
                            .put("thermal",power.getCurrentThermalStatus()).put("matches",matches.size());
                        Debug.MemoryInfo memory=new Debug.MemoryInfo(); Debug.getMemoryInfo(memory); row.put("pss_kb",memory.getTotalPss());
                        entry.getJSONArray("samples").put(row);
                    }
                    entry.put("feature_check",compare(canonical,engine.extract(sample)));
                    var matches=engine.match(reference,canonical);
                    Set<Long> actual=new HashSet<>(); for(var m:matches) actual.add(((long)m.a<<32)|(m.b&0xffffffffL));
                    int retained=0; for(var m:referenceMatches) if(actual.contains(((long)m.a<<32)|(m.b&0xffffffffL))) retained++;
                    entry.put("matching_check",new JSONObject().put("cpu_matches",referenceMatches.size()).put("actual_matches",matches.size())
                        .put("retained",retained).put("retention",referenceMatches.isEmpty()?JSONObject.NULL:(double)retained/referenceMatches.size()));
                    entry.put("status","measured");
                } catch(Exception e) { entry.put("status","failed").put("error",e.toString()); }
                finally { ExperimentStore.writeJson(output,report); }
            }
        }
        // 算子跟踪使用独立会话，其开销不进入性能统计。
        for(var config:configurations()) {
            JSONObject entry=byId.get(config.id()); if(!Set.of("measured","too_slow").contains(entry.optString("status"))) continue;
            progress.accept(config.id()+" · 算子分配");
            File profile=new File(folder,config.id()); if(!profile.mkdirs()&&!profile.isDirectory()) throw new IOException("跟踪目录创建失败");
            try(var engine=new LightGlueEngine(context,config,profile)) {
                engine.extract(sample); engine.match(reference,canonical);
                JSONArray profiles=new JSONArray(); for(String file:engine.endProfiling()) profiles.put(summarizeProfile(new File(file)));
            entry.put("profiles",profiles);
            entry.put("coverage",coverage(profiles));
            } catch(Exception e) { entry.put("profile_error",e.toString()); }
            ExperimentStore.writeJson(output,report);
        }
        report.put("thermal_end",power.getCurrentThermalStatus()).put("finished_wall_ms",System.currentTimeMillis());
        for(int i=0;i<entries.length();i++) {
            JSONObject entry=entries.getJSONObject(i),check=entry.optJSONObject("feature_check"),matches=entry.optJSONObject("matching_check");
            boolean verified="measured".equals(entry.optString("status"))&&entry.getJSONArray("samples").length()==10
                &&check!=null&&check.optBoolean("passed")&&matches!=null&&matches.optDouble("retention",0)>=0.99;
            JSONObject coverage=entry.optJSONObject("coverage");
            if(entry.getString("id").startsWith("qnn_")) verified&=coverage!=null
                &&coverage.optDouble("qnn_node_ratio")>=0.90
                &&coverage.optDouble("qnn_duration_ratio")>=0.90
                &&coverage.optInt("provider_partitions")<=3
                &&coverage.optInt("provider_transitions")<=6;
            entry.put("selection_verified",verified&&!entry.has("profile_error"));
        }
        ExperimentStore.writeJson(output,report); progress.accept("测量完成"); return report;
    }
    private static JSONObject compare(Features a,Features b) throws JSONException {
        boolean sameShape=a.keypoints.length==b.keypoints.length; 
        double maxKey=0,maxDesc=0;
        if(sameShape) {
            for(int i=0;i<a.keypoints.length;i++) {
                double minDistanceSq = Double.MAX_VALUE;
                int bestJ = -1;
                for (int j=0; j<b.keypoints.length; j++) {
                    double dx = a.keypoints[i][0] - b.keypoints[j][0];
                    double dy = a.keypoints[i][1] - b.keypoints[j][1];
                    double distSq = dx*dx + dy*dy;
                    if (distSq < minDistanceSq) {
                        minDistanceSq = distSq;
                        bestJ = j;
                    }
                }
                maxKey = Math.max(maxKey, Math.sqrt(minDistanceSq));
                if (bestJ != -1) {
                    for(int d=0; d<a.descriptors[i].length; d++) {
                        maxDesc = Math.max(maxDesc, Math.abs(a.descriptors[i][d] - b.descriptors[bestJ][d]));
                    }
                }
            }
        }
        return new JSONObject().put("same_shape",sameShape).put("max_keypoint_delta_px",maxKey)
            .put("max_descriptor_delta",maxDesc).put("passed",sameShape&&maxKey<=2.0&&maxDesc<=0.1);
    }
    public static JSONObject summarizeProfile(File file) throws Exception {
        JSONArray events=new JSONArray(new String(java.nio.file.Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8));
        Map<String,Double> times=new TreeMap<>(); Map<String,Integer> counts=new TreeMap<>(); Map<String,Double> operators=new TreeMap<>();
        List<String> providers=new ArrayList<>();
        for(int i=0;i<events.length();i++) {
            JSONObject event=events.getJSONObject(i),args=event.optJSONObject("args");
            if(args==null||!args.has("provider")||!"Node".equals(event.optString("cat"))) continue;
            String provider=args.getString("provider"),op=args.optString("op_name"); double us=event.optDouble("dur",0);
            if(providers.isEmpty()||!providers.get(providers.size()-1).equals(provider)) providers.add(provider);
            times.merge(provider,us,Double::sum); counts.merge(provider,1,Integer::sum); operators.merge(provider+":"+op,us,Double::sum);
        }
        List<Map.Entry<String,Double>> sorted=new ArrayList<>(operators.entrySet()); sorted.sort(Map.Entry.<String,Double>comparingByValue().reversed());
        JSONArray top=new JSONArray(); for(var e:sorted.subList(0,Math.min(15,sorted.size()))) top.put(new JSONObject().put("operator",e.getKey()).put("us",e.getValue()));
        int transitions=0; for(int i=1;i<providers.size();i++) if(!providers.get(i).equals(providers.get(i-1))) transitions++;
        int partitions=providers.isEmpty()?0:1; for(int i=1;i<providers.size();i++) if(!providers.get(i).equals(providers.get(i-1))) partitions++;
        return new JSONObject().put("file",file.getName()).put("provider_node_events",new JSONObject(counts))
            .put("provider_duration_us",new JSONObject(times)).put("top_operators",top)
            .put("provider_partitions",partitions).put("provider_transitions",transitions);
    }
    private static JSONObject coverage(JSONArray profiles) throws JSONException {
        int cpu=0,qnn=0; double cpuUs=0,qnnUs=0; int partitions=0,transitions=0;
        for(int i=0;i<profiles.length();i++) {
            JSONObject p=profiles.getJSONObject(i), counts=p.optJSONObject("provider_node_events"), times=p.optJSONObject("provider_duration_us");
            partitions+=p.optInt("provider_partitions"); transitions+=p.optInt("provider_transitions");
            if(counts!=null) { cpu+=providerCount(counts,"CPUExecutionProvider"); qnn+=providerCount(counts,"QNNExecutionProvider"); }
            if(times!=null) { cpuUs+=providerTime(times,"CPUExecutionProvider"); qnnUs+=providerTime(times,"QNNExecutionProvider"); }
        }
        int total=cpu+qnn; double timeTotal=cpuUs+qnnUs;
        return new JSONObject().put("qnn_nodes",qnn).put("cpu_nodes",cpu).put("total_nodes",total)
            .put("qnn_node_ratio",total==0?0:(double)qnn/total).put("qnn_duration_us",qnnUs)
            .put("cpu_duration_us",cpuUs).put("qnn_duration_ratio",timeTotal==0?0:qnnUs/timeTotal)
            .put("provider_partitions",partitions).put("provider_transitions",transitions);
    }
    private static int providerCount(JSONObject values,String name) {
        int direct=values.optInt(name,0); if(direct>0) return direct;
        int total=0; for(java.util.Iterator<String> it=values.keys();it.hasNext();) { String key=it.next();
            if(key.contains(name)) total+=values.optInt(key,0);
        }
        return total;
    }
    private static double providerTime(JSONObject values,String name) {
        double direct=values.optDouble(name,0); if(direct>0) return direct;
        double total=0; for(java.util.Iterator<String> it=values.keys();it.hasNext();) { String key=it.next();
            if(key.contains(name)) total+=values.optDouble(key,0);
        }
        return total;
    }
    public static String format(JSONObject report) {
        StringBuilder out=new StringBuilder(report.optString("device")+" · ORT "+report.optString("ort_version")+"\n")
            .append(report.optInt("width")).append(" x ").append(report.optInt("height")).append(" · 每配置 10 次采样\n");
        JSONArray entries=report.optJSONArray("configurations"); if(entries==null) return out.toString();
        for(int i=0;i<entries.length();i++) {
            JSONObject e=entries.optJSONObject(i); out.append("\n").append(e.optString("id")).append("\n");
            JSONArray samples=e.optJSONArray("samples");
            if(samples!=null&&samples.length()>0) for(String metric:List.of("extract_ms","match_ms","pair_ms")) {
                double[] values=new double[samples.length()]; for(int j=0;j<values.length;j++) values[j]=samples.optJSONObject(j).optDouble(metric);
                Arrays.sort(values); out.append(metric.replace("extract_ms","特征").replace("match_ms","匹配").replace("pair_ms","单图对"))
                    .append(String.format(Locale.ROOT," P50 %.1f / P95 %.1f ms\n",quantile(values,.5),quantile(values,.95)));
            }
            out.append(e.optString("status")).append(" ").append(e.optString("error")).append("\n");
            JSONObject check=e.optJSONObject("feature_check"); if(check!=null) out.append("数值检查：").append(check.optBoolean("passed")?"通过":"存在差异").append("\n");
            if(samples!=null&&samples.length()>0) {
                int min=99,max=0; for(int j=0;j<samples.length();j++) { int thermal=samples.optJSONObject(j).optInt("thermal"); min=Math.min(min,thermal); max=Math.max(max,thermal); }
                out.append("温控等级：").append(min).append(" ~ ").append(max).append("\n");
            }
            JSONArray profiles=e.optJSONArray("profiles"); if(profiles!=null) for(int j=0;j<profiles.length();j++)
                out.append(j==0?"特征算子：":"匹配算子：").append(profiles.optJSONObject(j).optJSONObject("provider_node_events")).append("\n");
            JSONObject coverage=e.optJSONObject("coverage");
            if(coverage!=null) out.append(String.format(Locale.ROOT,"QNN覆盖：节点 %.1f%%，耗时 %.1f%%\n",
                coverage.optDouble("qnn_node_ratio")*100,coverage.optDouble("qnn_duration_ratio")*100));
        }
        return out.toString();
    }
    private static double quantile(double[] sorted,double q) { return sorted[Math.max(0,(int)Math.ceil(sorted.length*q)-1)]; }
    private static double ms(long start) { return (System.nanoTime()-start)/1e6; }
}
