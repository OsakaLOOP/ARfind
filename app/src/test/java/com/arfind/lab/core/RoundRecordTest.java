package com.arfind.lab.core;
import com.arfind.lab.io.*;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class RoundRecordTest {
    private JSONObject located(int round,float x) throws Exception {
        return new JSONObject().put("schema_version",2).put("round_index",round).put("trial_id","round-"+round)
            .put("map_id","map-a").put("status","localized")
            .put("map_from_camera",ExperimentStore.pose(Transform.from(new float[]{x,0,0},new float[]{0,0,0,1})));
    }
    @Test public void compareToSpecifiedSuccessfulRound() throws Exception {
        JSONObject first=located(1,1),third=located(3,1.1f);
        third.put("previous_trial_id","round-1").put("baseline_round_index",1);
        RoundRecord.compare(third,first);
        assertEquals(0.1,third.getDouble("displacement_m"),1e-6);
        assertEquals("round-1",third.getString("previous_trial_id"));
        assertTrue(RoundRecord.summary(third).contains("第 1 次成功定位"));
    }
    @Test public void firstRoundHasNoFabricatedDisplacement() throws Exception {
        JSONObject first=located(1,1); RoundRecord.compare(first,null);
        assertEquals("first_round",first.getString("comparison_status")); assertFalse(first.has("displacement_m"));
    }
    @Test public void presentationExposesGeometryTimingAndBaseline() throws Exception {
        JSONObject current=located(3,0.5f).put("baseline_round_index",1).put("previous_trial_id","round-1")
            .put("computation_ms",1250).put("geometry",new JSONObject().put("inliers",30).put("correspondences_3d_2d",40).put("inlier_ratio",0.75).put("reprojection_rms_px",1.2).put("coverage",0.3));
        RoundRecord.compare(current,located(1,0));
        JSONObject display=RoundRecord.presentation(current);
        assertTrue(display.getString("title").contains("第 3 次")); assertTrue(display.getString("quality").contains("30/40"));
        assertTrue(display.getString("timing").contains("1.25 s")); assertTrue(display.getString("metadata").contains("round-1"));
    }
}
