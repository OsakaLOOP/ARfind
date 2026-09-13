package com.arfind.lab.vision;

import android.content.Context;
import ai.onnxruntime.*;
import com.arfind.lab.core.*;
import com.arfind.lab.io.IoUtil;
import java.io.*;
import java.nio.FloatBuffer;
import java.util.*;

public final class LightGlueEngine implements AutoCloseable {
    private final OrtEnvironment environment=OrtEnvironment.getEnvironment();
    private final OrtSession extractor,matcher;
    public LightGlueEngine(Context context) throws IOException,OrtException {
        try(OrtSession.SessionOptions options=new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(3);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            extractor=environment.createSession(model(context,"superpoint_512.onnx"),options);
            try { matcher=environment.createSession(model(context,"superpoint_lightglue.onnx"),options); }
            catch(OrtException|IOException e) { extractor.close(); throw e; }
        }
        if(!extractor.getInputNames().equals(Set.of("image")) || !matcher.getInputNames().equals(Set.of("kpts0","kpts1","desc0","desc1")))
            throw new IOException("ONNX 模型输入签名不兼容");
    }
    private String model(Context context,String name) throws IOException {
        File folder=new File(context.getFilesDir(),"models"); if(!folder.exists()&&!folder.mkdirs()) throw new IOException("模型目录创建失败");
        File target=new File(folder,name);
        try(InputStream source=context.getAssets().open("models/"+name)) {
            // 每次初始化从随包资源恢复模型，避免升级后继续使用不同权重。
            try(OutputStream out=new FileOutputStream(target)) { IoUtil.copy(source,out); }
        }
        return target.getAbsolutePath();
    }
    public Features extract(Observation image) throws OrtException {
        FloatBuffer data=FloatBuffer.allocate(image.width*image.height);
        for(byte value:image.gray) data.put((value&255)/255f);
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
        try(OnnxTensor k0=OnnxTensor.createTensor(environment,normalize(a));
            OnnxTensor k1=OnnxTensor.createTensor(environment,normalize(b));
            OnnxTensor d0=OnnxTensor.createTensor(environment,new float[][][]{a.descriptors});
            OnnxTensor d1=OnnxTensor.createTensor(environment,new float[][][]{b.descriptors});
            OrtSession.Result result=matcher.run(Map.of("kpts0",k0,"kpts1",k1,"desc0",d0,"desc1",d1))) {
            long[] indices=((long[][])result.get("matches0").orElseThrow().getValue())[0];
            float[] scores=((float[][])result.get("mscores0").orElseThrow().getValue())[0];
            List<Match> matches=new ArrayList<>();
            for(int i=0;i<indices.length;i++) if(indices[i]>=0&&indices[i]<b.keypoints.length&&scores[i]>=0.2f)
                matches.add(new Match(i,(int)indices[i],scores[i]));
            return matches;
        }
    }
    public static float[][][] normalize(Features f) {
        float[][] out=new float[f.keypoints.length][2]; float scale=Math.max(f.width,f.height)/2f;
        for(int i=0;i<out.length;i++) { out[i][0]=(f.keypoints[i][0]-f.width/2f)/scale; out[i][1]=(f.keypoints[i][1]-f.height/2f)/scale; }
        return new float[][][]{out};
    }
    @Override public void close() throws OrtException { extractor.close(); matcher.close(); }
    public static final class Match {
        public final int a,b; public final float score;
        public Match(int a,int b,float score) { this.a=a; this.b=b; this.score=score; }
    }
}
