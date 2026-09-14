package com.arfind.lab.vision;

import android.content.Context;
import ai.onnxruntime.*;
import ai.onnxruntime.providers.NNAPIFlags;
import com.arfind.lab.core.*;
import com.arfind.lab.io.IoUtil;
import com.arfind.lab.io.ExperimentStore;
import org.json.*;
import java.io.*;
import java.nio.*;
import java.util.*;

public final class LightGlueEngine implements AutoCloseable {
    public enum Backend { CPU, NNAPI, XNNPACK, QNN_GPU }
    public record Configuration(String id, Backend extractor, Backend matcher, int threads,
                                boolean fixedShapes, boolean spinning, boolean nnapiCpuDisabled, boolean nnapiFp16) {}
    private final OrtEnvironment environment=OrtEnvironment.getEnvironment();
    private OrtSession extractor,matcher;
    private final Configuration configuration;
    private final String extractorPath,matcherPath;
    private final File profileDirectory;
    private int imageWidth,imageHeight,keyCount0,keyCount1;
    private FloatBuffer imageBuffer;
    private final FloatBuffer[] matchBuffers=new FloatBuffer[4];
    private final Backend backend;
    private final int threads;
    public LightGlueEngine(Context context) throws IOException,OrtException {
        this(context, Backend.CPU);
    }
    public LightGlueEngine(Context context, Backend selected) throws IOException,OrtException {
        this(context,new Configuration(selected.name(),selected,selected,3,false,true,false,false),640,480,512,512,null);
    }
    public LightGlueEngine(Context context,Configuration config,int width,int height,int n0,int n1,File profiles) throws IOException,OrtException {
        configuration=config; backend=config.extractor(); threads=config.threads(); profileDirectory=profiles;
        // 当前正式链路统一使用 FP32 资产；nnapiFp16 仅表示 NNAPI 的 relaxed precision 选项。
        extractorPath=model(context,"superpoint_512.onnx");
        matcherPath=model(context,"superpoint_lightglue.onnx");
        imageWidth=width; imageHeight=height; keyCount0=n0; keyCount1=n1;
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
            if(configuration.fixedShapes()) {
                if(features) { options.setSymbolicDimensionValue("height",imageHeight); options.setSymbolicDimensionValue("width",imageWidth); }
                else { options.setSymbolicDimensionValue("num_keypoints0",keyCount0); options.setSymbolicDimensionValue("num_keypoints1",keyCount1); }
            }
            if(provider==Backend.NNAPI) {
                EnumSet<NNAPIFlags> flags=EnumSet.noneOf(NNAPIFlags.class);
                if(configuration.nnapiCpuDisabled()) flags.add(NNAPIFlags.CPU_DISABLED);
                if(configuration.nnapiFp16()) flags.add(NNAPIFlags.USE_FP16);
                options.addNnapi(flags);
            }
            if(provider==Backend.XNNPACK) options.addXnnpack(Map.of("intra_op_num_threads",Integer.toString(threads)));
            if(provider==Backend.QNN_GPU) {
                options.addQnn(Map.of(
                    "backend_path", "libQnnGpu.so",
                    "soc_model", "69",
                    "offload_graph_io_quantization", "0"));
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
            try(InputStream in=context.getAssets().open("models/manifest.json")) { revision=new String(IoUtil.readAll(in),java.nio.charset.StandardCharsets.UTF_8); }
            if(target.isFile()&&stamp.isFile()) {
                JSONObject saved=ExperimentStore.readJson(stamp);
                if(revision.equals(saved.optString("revision"))&&target.length()==saved.optLong("bytes")) return target.getAbsolutePath();
            }
            android.util.AtomicFile file=new android.util.AtomicFile(target); FileOutputStream out=file.startWrite();
            try(InputStream source=context.getAssets().open("models/"+name)) { IoUtil.copy(source,out); file.finishWrite(out); }
            catch(Exception e) { file.failWrite(out); throw e; }
            ExperimentStore.writeJson(stamp,new JSONObject().put("revision",revision).put("bytes",target.length()));
        } catch(Exception e) { throw new IOException("模型准备失败："+name,e); }
        return target.getAbsolutePath();
    }
    public Features extract(Observation image) throws OrtException {
        if(configuration.fixedShapes()&&(image.width!=imageWidth||image.height!=imageHeight)) {
            imageWidth=image.width; imageHeight=image.height;
            OrtSession replacement=create(true); extractor.close(); extractor=replacement;
        }
        int inputWidth=image.width, inputHeight=image.height;
        if(imageBuffer==null||imageBuffer.capacity()!=inputWidth*inputHeight)
            imageBuffer=ByteBuffer.allocateDirect(inputWidth*inputHeight*Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        FloatBuffer data=imageBuffer; data.clear();
        for(int y=0;y<inputHeight;y++) for(int x=0;x<inputWidth;x++) {
            int sx=Math.min(image.width-1,x*image.width/inputWidth), sy=Math.min(image.height-1,y*image.height/inputHeight);
            data.put((image.gray[sy*image.width+sx]&255)/255f);
        }
        data.flip();
        try(OnnxTensor tensor=OnnxTensor.createTensor(environment,data,new long[]{1,1,image.height,image.width});
            OrtSession.Result result=extractor.run(Map.of("image",tensor))) {
            Object raw=result.get("keypoints").orElseThrow().getValue();
            float[][] keys;
            if(raw instanceof long[][][]) {
                long[][] ints=((long[][][])raw)[0]; keys=new float[ints.length][2];
                for(int i=0;i<ints.length;i++) { keys[i][0]=ints[i][0]; keys[i][1]=ints[i][1]; }
            } else keys=((float[][][])raw)[0];
            float[][] desc=((float[][][])result.get("descriptors").orElseThrow().getValue())[0];
            return new Features(image.width,image.height,keys,desc);
        }
    }
    public List<Match> match(Features a,Features b) throws OrtException {
        if(a.keypoints.length<4||b.keypoints.length<4) return List.of();
        if(configuration.fixedShapes()&&(a.keypoints.length!=keyCount0||b.keypoints.length!=keyCount1)) {
            keyCount0=a.keypoints.length; keyCount1=b.keypoints.length;
            OrtSession replacement=create(false); matcher.close(); matcher=replacement;
        }
        try(OnnxTensor k0=featureTensor(a,0,false);
            OnnxTensor k1=featureTensor(b,1,false);
            OnnxTensor d0=featureTensor(a,2,true);
            OnnxTensor d1=featureTensor(b,3,true);
            OrtSession.Result result=matcher.run(Map.of("kpts0",k0,"kpts1",k1,"desc0",d0,"desc1",d1))) {
            long[] indices=((long[][])result.get("matches0").orElseThrow().getValue())[0];
            float[] scores=((float[][])result.get("mscores0").orElseThrow().getValue())[0];
            List<Match> matches=new ArrayList<>();
            for(int i=0;i<indices.length;i++) if(indices[i]>=0&&indices[i]<b.keypoints.length&&scores[i]>=0.2f)
                matches.add(new Match(i,(int)indices[i],scores[i]));
            return matches;
        }
    }
    private OnnxTensor featureTensor(Features features,int slot,boolean descriptors) throws OrtException {
        int width=descriptors?256:2;
        int count=features.keypoints.length;
        int length=count*width;
        if(matchBuffers[slot]==null||matchBuffers[slot].capacity()!=length)
            matchBuffers[slot]=ByteBuffer.allocateDirect(length*Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        FloatBuffer buffer=matchBuffers[slot]; buffer.clear();
        if(descriptors) { for(float[] values:features.descriptors) buffer.put(values); for(int i=features.descriptors.length;i<count;i++) for(int j=0;j<width;j++) buffer.put(0f); }
        else {
            float scale=Math.max(features.width,features.height)/2f;
            for(float[] key:features.keypoints) { buffer.put((key[0]-features.width/2f)/scale); buffer.put((key[1]-features.height/2f)/scale); }
            for(int i=features.keypoints.length;i<count;i++) { buffer.put(0f); buffer.put(0f); }
        }
        buffer.flip(); return OnnxTensor.createTensor(environment,buffer,new long[]{1,count,width});
    }
    public static float[][][] normalize(Features f) {
        float[][] out=new float[f.keypoints.length][2]; float scale=Math.max(f.width,f.height)/2f;
        for(int i=0;i<out.length;i++) { out[i][0]=(f.keypoints[i][0]-f.width/2f)/scale; out[i][1]=(f.keypoints[i][1]-f.height/2f)/scale; }
        return new float[][][]{out};
    }
    @Override public void close() throws OrtException { try { extractor.close(); } finally { matcher.close(); } }
    public static final class Match {
        public final int a,b; public final float score;
        public Match(int a,int b,float score) { this.a=a; this.b=b; this.score=score; }
    }
}
