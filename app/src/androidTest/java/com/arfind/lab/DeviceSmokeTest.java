package com.arfind.lab;

import android.content.Context;
import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.arfind.lab.core.*;
import com.arfind.lab.vision.*;
import com.arfind.lab.io.VideoWriter;
import org.junit.*;
import org.junit.runner.RunWith;
import org.opencv.android.OpenCVLoader;
import java.io.*;
import java.util.*;
import org.json.JSONObject;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class DeviceSmokeTest {
    @Test public void realModelInferenceAndVideoEncoding() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context tests=InstrumentationRegistry.getInstrumentation().getContext();
        Bitmap bitmap;
        try(InputStream in=tests.getAssets().open("scene.jpg")) { bitmap=BitmapFactory.decodeStream(in); }
        assertNotNull(bitmap);
        Bitmap small=Bitmap.createScaledBitmap(bitmap,512,384,true); int[] pixels=new int[512*384]; small.getPixels(pixels,0,512,0,0,512,384);
        byte[] gray=new byte[pixels.length];
        for(int i=0;i<pixels.length;i++) gray[i]=(byte)Math.round(Color.red(pixels[i])*0.299+Color.green(pixels[i])*0.587+Color.blue(pixels[i])*0.114);
        Observation frame=new Observation(1_000_000_000L,512,384,gray,500,500,256,192,Transform.identity());
        long start=SystemClock.elapsedRealtime();
        int count,matches;
        try(LightGlueEngine engine=new LightGlueEngine(context)) {
            Features features=engine.extract(frame); count=features.keypoints.length; assertTrue(count>=100&&count<=512);
            List<LightGlueEngine.Match> result=engine.match(features,features); matches=result.size(); assertTrue(matches>count*0.8);
            for(LightGlueEngine.Match match:result) assertEquals(match.a,match.b);
        }
        List<Observation> frames=new ArrayList<>();
        for(int i=0;i<30;i++) frames.add(new Observation(1_000_000_000L+i*100_000_000L,512,384,gray,500,500,256,192,Transform.identity()));
        File video=new File(context.getCacheDir(),"smoke-video.mp4"); VideoWriter.write(video,frames); assertTrue(video.length()>1000);
        try(MediaMetadataRetriever reader=new MediaMetadataRetriever()) {
            reader.setDataSource(video.getAbsolutePath()); long duration=Long.parseLong(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)); assertTrue(duration>=2900&&duration<=3200);
            Bitmap decoded=reader.getFrameAtTime(1_000_000); assertNotNull(decoded); decoded.recycle();
        }
        android.util.Log.i("ARfindTest","features="+count+" identity_matches="+matches+" model_and_video_ms="+(SystemClock.elapsedRealtime()-start)+" video_bytes="+video.length());
        bitmap.recycle(); small.recycle();
    }
    @Test public void qnnGpuRunsRealModel() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context tests=InstrumentationRegistry.getInstrumentation().getContext();
        Bitmap bitmap;
        try(InputStream in=tests.getAssets().open("scene.jpg")) { bitmap=BitmapFactory.decodeStream(in); }
        assertNotNull(bitmap);
        Bitmap small=Bitmap.createScaledBitmap(bitmap,512,384,true); int[] pixels=new int[512*384]; small.getPixels(pixels,0,512,0,0,512,384);
        byte[] gray=new byte[pixels.length];
        for(int i=0;i<pixels.length;i++) gray[i]=(byte)Color.red(pixels[i]);
        Observation frame=new Observation(1_000_000_000L,512,384,gray,500,500,256,192,Transform.identity());
        
        Features cpuFeatures;
        List<LightGlueEngine.Match> cpuMatches;
        try(LightGlueEngine cpuEngine=new LightGlueEngine(context, LightGlueEngine.Backend.CPU)) {
            cpuFeatures=cpuEngine.extract(frame);
            cpuMatches=cpuEngine.match(cpuFeatures,cpuFeatures);
        }

        long start=SystemClock.elapsedRealtime();
        int count,matches;
        File profile=new File(context.getCacheDir(),"qnn-profile-"+System.currentTimeMillis()); assertTrue(profile.mkdirs());
        LightGlueEngine.Configuration qnnConfig=new LightGlueEngine.Configuration("qnn_gpu_fp32",LightGlueEngine.Backend.QNN_GPU,LightGlueEngine.Backend.QNN_GPU,3,false,false,false);
        List<Double> qnnTimes=new ArrayList<>();
        try(LightGlueEngine engine=new LightGlueEngine(context,qnnConfig,profile)) {
            Features features=engine.extract(frame); count=features.keypoints.length;
            List<LightGlueEngine.Match> result=engine.match(features,features); matches=result.size();
            assertTrue(count>=100&&count<=512); assertTrue(matches>count*0.8);
            for(LightGlueEngine.Match match:result) assertEquals(match.a,match.b);

            // CPU 一致性与准确率验证
            assertEquals(cpuFeatures.keypoints.length, features.keypoints.length);
            float maxKeyDiff = 0f;
            float maxDescDiff = 0f;
            for(int i=0;i<features.keypoints.length;i++) {
                float minDistanceSq = Float.MAX_VALUE;
                int bestJ = -1;
                for(int j=0;j<cpuFeatures.keypoints.length;j++) {
                    float dx = features.keypoints[i][0] - cpuFeatures.keypoints[j][0];
                    float dy = features.keypoints[i][1] - cpuFeatures.keypoints[j][1];
                    float distSq = dx*dx + dy*dy;
                    if(distSq < minDistanceSq) {
                        minDistanceSq = distSq;
                        bestJ = j;
                    }
                }
                maxKeyDiff = Math.max(maxKeyDiff, (float)Math.sqrt(minDistanceSq));
                if(bestJ != -1) {
                    for(int d=0; d<features.descriptors[i].length; d++) {
                        maxDescDiff = Math.max(maxDescDiff, Math.abs(features.descriptors[i][d] - cpuFeatures.descriptors[bestJ][d]));
                    }
                }
            }
            android.util.Log.i("ARfindTest", "CPU vs QNN GPU maxKeyDiff=" + maxKeyDiff + " maxDescDiff=" + maxDescDiff);
            assertTrue("Keypoint diff too large: " + maxKeyDiff, maxKeyDiff <= 2.0f); // 允许 2.0 像素误差
            assertTrue("Descriptor diff too large: " + maxDescDiff, maxDescDiff <= 0.1f); // 允许较大的特征误差

            for(int i=0;i<3;i++) { long t=System.nanoTime(); engine.match(features,features); qnnTimes.add((System.nanoTime()-t)/1e6); }
            for(int i=0;i<2;i++) { long t=System.nanoTime(); engine.extract(frame); engine.match(features,features); qnnTimes.add((System.nanoTime()-t)/1e6); }
            List<String> files=engine.endProfiling();
            for(String path:files) {
                JSONObject summary=InferenceBenchmark.summarizeProfile(new File(path));
                android.util.Log.i("ARfindQnnProfile",summary.toString());
                assertTrue("QNN profile must contain QNN provider events",summary.optJSONObject("provider_node_events").has("QNNExecutionProvider"));
            }
        }
        android.util.Log.i("ARfindQnnTest","qnn_gpu features="+count+" identity_matches="+matches+" samples_ms="+qnnTimes+" elapsed_ms="+(SystemClock.elapsedRealtime()-start)+" profile="+profile);
        bitmap.recycle(); small.recycle();
    }
    @Test public void pnpRecoversKnownMetricPoseWithOutliers() {
        assertTrue(OpenCVLoader.initLocal());
        Transform expected=Transform.from(new float[]{0.3f,0.1f,0.05f},new float[]{0,0.08715574f,0,0.9961947f});
        Transform optical=Transform.opticalFlip().times(expected.inverse());
        Random random=new Random(8); List<double[]> points=new ArrayList<>(); List<float[]> pixels=new ArrayList<>();
        for(int i=0;i<100;i++) {
            double[] p={(random.nextDouble()-0.5)*2,(random.nextDouble()-0.5)*1.5,-2-random.nextDouble()*2};
            double[] v=optical.point(p[0],p[1],p[2]); points.add(p);
            pixels.add(i<15?new float[]{random.nextInt(640),random.nextInt(480)}:new float[]{(float)(500*v[0]/v[2]+320),(float)(500*v[1]/v[2]+240)});
        }
        Observation observation=new Observation(1,640,480,new byte[0],500,500,320,240,Transform.identity());
        Geometry.Solution solution=Geometry.solve(points,pixels,observation); assertNotNull(solution);
        assertTrue(solution.inliers>=80); assertTrue(solution.mapFromCamera.distance(expected)<0.001); assertTrue(solution.mapFromCamera.rotationDegrees(expected)<0.01);
        assertNull(Geometry.solve(points.subList(0,5),pixels.subList(0,5),observation));
    }
}
