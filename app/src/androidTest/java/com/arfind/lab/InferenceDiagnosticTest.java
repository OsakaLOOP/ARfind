package com.arfind.lab;

import android.content.Context;
import android.graphics.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.arfind.lab.core.*;
import com.arfind.lab.io.*;
import com.arfind.lab.vision.*;
import org.json.*;
import org.junit.Test;
import org.junit.Assume;
import org.junit.runner.RunWith;
import org.opencv.android.OpenCVLoader;
import java.io.*;
import static org.junit.Assert.*;

/** 在相机关闭时回放设备最新成功试次，检查实际算子分配及地图定位。 */
@RunWith(AndroidJUnit4.class)
public final class InferenceDiagnosticTest {
    @Test public void benchmarkSavedObservation() throws Exception {
        assertTrue(OpenCVLoader.initLocal());
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        ExperimentStore store=new ExperimentStore(context); MapData map=store.loadMap();
        Assume.assumeTrue("设备没有可回放地图",map!=null&&!map.frames.isEmpty());
        JSONObject trial=store.latestSuccessfulRound(map.id);
        Assume.assumeTrue("设备没有成功试次",trial!=null);
        File image=new File(store.trialDirectory(trial.getString("trial_id")),"observation.jpg");
        JSONArray metadata=trial.getJSONArray("intrinsics");
        Bitmap bitmap=BitmapFactory.decodeFile(image.getAbsolutePath()); assertNotNull(bitmap);
        int width=bitmap.getWidth(),height=bitmap.getHeight(); int[] pixels=new int[width*height]; byte[] gray=new byte[pixels.length];
        bitmap.getPixels(pixels,0,width,0,0,width,height); bitmap.recycle();
        for(int i=0;i<pixels.length;i++) gray[i]=(byte)Color.red(pixels[i]);
        Observation sample=new Observation(trial.getLong("camera_timestamp_ns"),width,height,gray,metadata.getDouble(0),metadata.getDouble(1),
            metadata.getDouble(2),metadata.getDouble(3),ExperimentStore.readPose(trial.getJSONObject("world_from_camera")));
        File folder=new File(store.root,"benchmarks/diagnostic-"+System.currentTimeMillis());
        JSONObject report=InferenceBenchmark.run(context,sample,map,folder,s->android.util.Log.i("ARfindBenchmark",s));
        report.put("source_trial",trial.getString("trial_id")).put("image_source","JPEG 回放，原始灰度采样已丢失");
        JSONArray replay=new JSONArray(); report.put("localization_replay",replay);
        Transform baseline=null;
        for(var config:InferenceBenchmark.configurations()) {
            if(config.extractor()==LightGlueEngine.Backend.NNAPI) continue;
            JSONObject value=new JSONObject().put("configuration",config.id()); replay.put(value);
            try(var engine=new LightGlueEngine(context,config,width,height,512,512,null); var localizer=new Localizer(engine)) {
                for(int i=0;i<2;i++) {
                    JSONArray stages=new JSONArray(); long start=System.nanoTime();
                    var solution=localizer.locate(map,sample,()->false,p->{ try { stages.put(p.json()); } catch(JSONException e) { throw new IllegalStateException(e); } });
                    JSONObject run=new JSONObject().put("ms",(System.nanoTime()-start)/1e6).put("stages",stages).put("localized",solution!=null);
                    value.put(i==0?"cold":"warm",run);
                    if(solution!=null) {
                        if(baseline==null) baseline=solution.mapFromCamera;
                        run.put("inliers",solution.inliers).put("rms",solution.reprojectionRms)
                            .put("delta_cm",100*baseline.distance(solution.mapFromCamera)).put("delta_deg",baseline.rotationDegrees(solution.mapFromCamera));
                    }
                }
            } catch(Exception e) { value.put("error",e.toString()); }
            ExperimentStore.writeJson(new File(folder,"report.json"),report);
        }
        context.getSharedPreferences("arfind",Context.MODE_PRIVATE).edit().putString("benchmark_report",InferenceBenchmark.format(report)).putString("benchmark_json",report.toString()).commit();
        assertTrue(report.has("finished_wall_ms")); assertNotNull(baseline);
        android.util.Log.i("ARfindBenchmark","报告："+folder.getAbsolutePath());
    }
}
