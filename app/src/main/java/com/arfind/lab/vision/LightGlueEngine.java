package com.arfind.lab.vision;

import android.content.Context;
import ai.onnxruntime.*;
import ai.onnxruntime.providers.NNAPIFlags;
import com.arfind.lab.vision.model.*;
import com.arfind.lab.spatial.Transform;
import com.arfind.lab.data.JsonFiles;

import org.json.*;
import java.io.*;
import java.nio.*;
import java.util.*;

public final class LightGlueEngine implements AutoCloseable {
    public enum Backend { CPU, NNAPI, XNNPACK, QNN_GPU }
    public record Configuration(String id, Backend extractor, Backend matcher, int threads,
                                boolean spinning, boolean nnapiCpuDisabled, boolean nnapiFp16) {}
    /** 导出模型使用固定输入，取值与 scripts/export_static_fp32.py 一致。 */
    public static final int MODEL_WIDTH=640,MODEL_HEIGHT=480,KEYPOINT_LIMIT=512,FEATURE_DIM=256;
    /** QNN GPU 的 SoC 型号编号，取值见 QNN SDK 文档；上机前必须与目标设备核对。 */
    private static final String DEFAULT_QNN_SOC_MODEL="69";
    private final OrtEnvironment environment=OrtEnvironment.getEnvironment();
    private OrtSession extractor,matcher;
    private final Configuration configuration;
    private final String extractorPath,matcherPath;
    private final File profileDirectory;
    private FloatBuffer imageBuffer;
    private final ThreadLocal<FloatBuffer[]> matchBuffers=ThreadLocal.withInitial(()->new FloatBuffer[4]);
    private final Backend backend;
    private final int threads;
    private final String qnnSocModel, qnnContextCache;
    private final boolean qnnRequireFullOffload;
    public LightGlueEngine(Context context) throws IOException,OrtException {
        this(context, Backend.CPU);
    }
    public LightGlueEngine(Context context, Backend selected) throws IOException,OrtException {
        this(context,new Configuration(selected.name(),selected,selected,3,true,false,false),null);
    }
    public LightGlueEngine(Context context,Configuration config,File profiles) throws IOException,OrtException {
        configuration=config; backend=config.extractor(); threads=config.threads(); profileDirectory=profiles;
        // 正式链路统一使用 FP32 固定形状资产；nnapiFp16 仅表示 NNAPI 的 relaxed precision 选项。
        var preferences=context.getSharedPreferences("arfind",Context.MODE_PRIVATE);
        qnnSocModel=preferences.getString("qnn_soc_model",DEFAULT_QNN_SOC_MODEL);
        qnnContextCache=preferences.getString("qnn_context_cache",null);
        qnnRequireFullOffload=preferences.getBoolean("qnn_require_full_offload",false);
        extractorPath=model(context,"superpoint_512.onnx");
        matcherPath=model(context,"superpoint_lightglue.onnx");
        extractor=create(true);
        try { matcher=create(false); } catch(OrtException e) { extractor.close(); throw e; }
        if(!extractor.getInputNames().equals(Set.of("image")) || !matcher.getInputNames().equals(Set.of("kpts0","kpts1","desc0","desc1"))) {
            extractor.close(); matcher.close();
            throw new IOException("ONNX 模型输入签名不兼容");
        }
    }
    private OrtSession create(boolean features) throws OrtException {
        Backend provider=features?configuration.extractor():configuration.matcher();
        try(OrtSession.SessionOptions options=new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(provider==Backend.XNNPACK?1:threads);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            options.addConfigEntry("session.intra_op.allow_spinning",configuration.spinning()?"1":"0");
            options.addConfigEntry("session.inter_op.allow_spinning","0");
            if(provider==Backend.NNAPI) {
                EnumSet<NNAPIFlags> flags=EnumSet.noneOf(NNAPIFlags.class);
                if(configuration.nnapiCpuDisabled()) flags.add(NNAPIFlags.CPU_DISABLED);
                if(configuration.nnapiFp16()) flags.add(NNAPIFlags.USE_FP16);
                options.addNnapi(flags);
            }
            if(provider==Backend.XNNPACK) options.addXnnpack(Map.of("intra_op_num_threads",Integer.toString(threads)));
            if(provider==Backend.QNN_GPU) {
                options.addQnn(Map.of("backend_path","libQnnGpu.so","soc_model",qnnSocModel,
                    "offload_graph_io_quantization","0"));
                if(qnnContextCache!=null&&!qnnContextCache.isBlank()) {
                    options.addConfigEntry("ep.context_enable","1");
                    options.addConfigEntry("ep.context_file_path",qnnContextCache);
                }
                // 验收阶段要求整图交给 QNN，避免不支持的算子静默回退到 CPU EP。
                if(qnnRequireFullOffload) options.addConfigEntry("session.disable_cpu_ep_fallback","1");
            }
            if(profileDirectory!=null) options.enableProfiling(new File(profileDirectory,features?"superpoint":"lightglue").getAbsolutePath());
            return environment.createSession(features?extractorPath:matcherPath,options);
        }
    }
    public List<String> endProfiling() throws OrtException { return List.of(extractor.endProfiling(),matcher.endProfiling()); }
    public Backend backend() { return backend; }
    public Configuration configuration() { return configuration; }
    public int threads() { return threads; }
    private static synchronized String model(Context context,String name) throws IOException {
        File folder=new File(context.getFilesDir(),"models"); if(!folder.exists()&&!folder.mkdirs()) throw new IOException("模型目录创建失败");
        File target=new File(folder,name),stamp=new File(folder,name+".json");
        try {
            String revision;
            try(InputStream in=context.getAssets().open("models/manifest.json"); ByteArrayOutputStream out=new ByteArrayOutputStream()) { byte[] buffer=new byte[4096]; int count; while((count=in.read(buffer))>=0) out.write(buffer,0,count); revision=new String(out.toByteArray(),java.nio.charset.StandardCharsets.UTF_8); }
            if(target.isFile()&&stamp.isFile()) {
                JSONObject saved=JsonFiles.read(stamp);
                if(revision.equals(saved.optString("revision"))&&target.length()==saved.optLong("bytes")) return target.getAbsolutePath();
            }
            android.util.AtomicFile file=new android.util.AtomicFile(target); FileOutputStream out=file.startWrite();
            try(InputStream source=context.getAssets().open("models/"+name)) { byte[] buffer=new byte[8192]; int count; while((count=source.read(buffer))>=0) out.write(buffer,0,count); file.finishWrite(out); }
            catch(Exception e) { file.failWrite(out); throw e; }
            JsonFiles.write(stamp,new JSONObject().put("revision",revision).put("bytes",target.length()));
        } catch(Exception e) { throw new IOException("模型准备失败："+name,e); }
        return target.getAbsolutePath();
    }
    public Features extract(Observation image) throws OrtException {
        if(imageBuffer==null||imageBuffer.capacity()!=MODEL_WIDTH*MODEL_HEIGHT)
            imageBuffer=ByteBuffer.allocateDirect(MODEL_WIDTH*MODEL_HEIGHT*Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        FloatBuffer data=imageBuffer; data.clear();
        for(int y=0;y<MODEL_HEIGHT;y++) for(int x=0;x<MODEL_WIDTH;x++) {
            int sx=Math.min(image.width-1,x*image.width/MODEL_WIDTH), sy=Math.min(image.height-1,y*image.height/MODEL_HEIGHT);
            data.put((image.gray[sy*image.width+sx]&255)/255f);
        }
        data.flip();
        try(OnnxTensor tensor=OnnxTensor.createTensor(environment,data,new long[]{1,1,MODEL_HEIGHT,MODEL_WIDTH});
            OrtSession.Result result=extractor.run(Map.of("image",tensor))) {
            long[][] keys=((long[][][])result.get("keypoints").orElseThrow().getValue())[0];
            float[] scores=((float[][])result.get("scores").orElseThrow().getValue())[0];
            float[][] descriptors=((float[][][])result.get("descriptors").orElseThrow().getValue())[0];
            // TopK 在候选少于固定上限时补零，分数为零的槽位不参与匹配与位姿解算。
            int count=0; while(count<scores.length&&scores[count]>0) count++;
            float[][] points=new float[count][2],vectors=new float[count][];
            float scaleX=image.width/(float)MODEL_WIDTH, scaleY=image.height/(float)MODEL_HEIGHT;
            for(int i=0;i<count;i++) {
                points[i][0]=keys[i][0]*scaleX; points[i][1]=keys[i][1]*scaleY; vectors[i]=descriptors[i];
            }
            return new Features(image.width,image.height,points,vectors);
        }
    }
    public List<Match> match(Features a,Features b) throws OrtException {
        if(a.keypoints.length<4||b.keypoints.length<4) return List.of();
        if(a.keypoints.length>KEYPOINT_LIMIT||b.keypoints.length>KEYPOINT_LIMIT)
            throw new IllegalArgumentException("关键点数量超过固定上限");
        try(OnnxTensor k0=featureTensor(a,0,false);
            OnnxTensor k1=featureTensor(b,1,false);
            OnnxTensor d0=featureTensor(a,2,true);
            OnnxTensor d1=featureTensor(b,3,true);
            OrtSession.Result result=matcher.run(Map.of("kpts0",k0,"kpts1",k1,"desc0",d0,"desc1",d1))) {
            long[] indices=((long[][])result.get("matches0").orElseThrow().getValue())[0];
            float[] scores=((float[][])result.get("mscores0").orElseThrow().getValue())[0];
            List<Match> matches=new ArrayList<>();
            int validA=Math.min(a.keypoints.length,indices.length);
            for(int i=0;i<validA;i++) if(indices[i]>=0&&indices[i]<b.keypoints.length&&scores[i]>=0.2f)
                matches.add(new Match(i,(int)indices[i],scores[i]));
            return matches;
        }
    }
    private OnnxTensor featureTensor(Features features,int slot,boolean descriptors) throws OrtException {
        int width=descriptors?FEATURE_DIM:2;
        int count=KEYPOINT_LIMIT;
        int length=count*width;
        FloatBuffer[] buffers=matchBuffers.get();
        if(buffers[slot]==null||buffers[slot].capacity()!=length)
            buffers[slot]=ByteBuffer.allocateDirect(length*Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        FloatBuffer buffer=buffers[slot]; buffer.clear();
        if(descriptors) { for(float[] values:features.descriptors) buffer.put(values); for(int i=features.descriptors.length;i<count;i++) for(int j=0;j<width;j++) buffer.put(0f); }
        else {
            // 关键点先映射到固定输入坐标，再按模型内部的归一化尺度处理；除以最长边的一半是 LightGlue 的约定。
            float sx=MODEL_WIDTH/(float)features.width, sy=MODEL_HEIGHT/(float)features.height, scale=MODEL_WIDTH/2f;
            for(float[] key:features.keypoints) {
                buffer.put((key[0]*sx-MODEL_WIDTH/2f)/scale); buffer.put((key[1]*sy-MODEL_HEIGHT/2f)/scale);
            }
            for(int i=features.keypoints.length;i<count;i++) { buffer.put(0f); buffer.put(0f); }
        }
        buffer.flip(); return OnnxTensor.createTensor(environment,buffer,new long[]{1,count,width});
    }
    public static float[][][] normalize(Features f) {
        float[][] out=new float[f.keypoints.length][2];
        float sx=MODEL_WIDTH/(float)f.width, sy=MODEL_HEIGHT/(float)f.height, scale=MODEL_WIDTH/2f;
        for(int i=0;i<out.length;i++) {
            out[i][0]=(f.keypoints[i][0]*sx-MODEL_WIDTH/2f)/scale; out[i][1]=(f.keypoints[i][1]*sy-MODEL_HEIGHT/2f)/scale;
        }
        return new float[][][]{out};
    }
    @Override public void close() throws OrtException { try { extractor.close(); } finally { matcher.close(); } }
    public static final class Match {
        public final int a,b; public final float score;
        public Match(int a,int b,float score) { this.a=a; this.b=b; this.score=score; }
    }
}
