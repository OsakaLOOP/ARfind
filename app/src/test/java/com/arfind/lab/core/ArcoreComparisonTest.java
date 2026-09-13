package com.arfind.lab.core;

import com.arfind.lab.io.RoundRecord;
import com.arfind.lab.io.ExperimentStore;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class ArcoreComparisonTest {
    @Test public void sameSessionStoresArcoreDeltaAndDifference() throws Exception {
        Transform ar0=Transform.from(new float[]{1,2,3},new float[]{0,0,0,1});
        Transform ar1=Transform.from(new float[]{1.1f,2,3},new float[]{0,0,0,1});
        Transform lg0=Transform.from(new float[]{0,0,0},new float[]{0,0,0,1});
        Transform lg1=Transform.from(new float[]{0.12f,0,0},new float[]{0,0,0,1});
        JSONObject current=new JSONObject().put("map_from_camera",ExperimentStore.pose(lg1)).put("previous_trial_id","r1");
        JSONObject previous=new JSONObject().put("status","localized").put("map_id","m").put("map_from_camera",ExperimentStore.pose(lg0));
        current.put("map_id","m"); RoundRecord.compare(current,previous);
        RoundRecord.compareArcore(current,ar1,ar0,"r1","session-a","session-a");
        assertEquals(0.1,current.getDouble("arcore_displacement_m"),1e-6);
        assertEquals(0.02,current.getDouble("lightglue_arcore_translation_difference_m"),1e-6);
        assertEquals("r1",current.getString("arcore_previous_trial_id"));
    }
    @Test public void differentSessionDoesNotInventArcoreDelta() throws Exception {
        JSONObject value=new JSONObject();
        RoundRecord.compareArcore(value,Transform.identity(),Transform.identity(),"r1","old","new");
        assertEquals("different_session",value.getString("arcore_comparison_status"));
        assertFalse(value.has("arcore_displacement_m"));
    }

    @Test public void failedRoundDoesNotBecomeArcoreBaseline() throws Exception {
        JSONObject baseline=record("r0",0).put("status","localized");
        JSONObject failed=record("r1",2).put("status","localization_failed").put("previous_trial_id","r0");
        RoundRecord.compareArcore(failed,baseline);
        JSONObject next=record("r2",0.1f).put("previous_trial_id","r0");
        RoundRecord.compareArcore(next,baseline);
        assertEquals(0.1,next.getDouble("arcore_displacement_m"),1e-6);
        assertEquals("r0",next.getString("arcore_previous_trial_id"));
        JSONObject wrong=record("r2",0.1f).put("previous_trial_id","r0");
        RoundRecord.compareArcore(wrong,failed);
        assertEquals("baseline_unavailable",wrong.getString("arcore_comparison_status"));
        assertFalse(wrong.has("arcore_relative"));
    }
    @Test public void updatedAnchorRemovesWorldCoordinateChange() throws Exception {
        JSONObject baseline=record("r0",0).put("status","localized");
        Transform update=Transform.from(new float[]{1,2,3},new float[]{0,0.70710678f,0,0.70710678f});
        Transform movement=Transform.from(new float[]{0.2f,0,0},new float[]{0,0,0,1});
        JSONObject current=record("r1",0).put("previous_trial_id","r0")
            .put("world_from_camera",ExperimentStore.pose(update.times(movement)))
            .put("previous_from_current",ExperimentStore.pose(movement))
            .put("arcore_baseline_anchor_tracking","TRACKING")
            .put("arcore_baseline_anchor_world_pose",ExperimentStore.pose(update));
        RoundRecord.compareArcore(current,baseline);
        assertEquals("updated_baseline_anchor",current.getString("arcore_comparison_method"));
        assertEquals(0.2,current.getDouble("arcore_displacement_m"),1e-6);
        assertEquals(0,current.getDouble("lightglue_arcore_translation_difference_m"),1e-6);
        assertEquals(90,current.getDouble("arcore_anchor_update_deg"),1e-5);
        assertTrue(current.getDouble("arcore_raw_anchor_translation_difference_m")>1);
    }
    @Test public void mismatchedBaselineCannotProduceDifference() throws Exception {
        JSONObject value=new JSONObject().put("previous_trial_id","r0").put("previous_from_current",ExperimentStore.pose(Transform.identity()));
        RoundRecord.compareArcore(value,Transform.identity(),Transform.identity(),"r1","s","s");
        assertFalse(value.has("lightglue_arcore_translation_difference_m"));
    }
    @Test public void untrackedAnchorKeepsRawDiagnosticClearlyMarked() throws Exception {
        JSONObject baseline=record("r0",0).put("status","localized");
        JSONObject current=record("r1",1).put("previous_trial_id","r0")
            .put("arcore_baseline_anchor_tracking","PAUSED")
            .put("arcore_baseline_anchor_world_pose",ExperimentStore.pose(Transform.identity()));
        RoundRecord.compareArcore(current,baseline);
        assertEquals("world_frame_unverified",current.getString("arcore_reference_status"));
        assertEquals("raw_world_poses",current.getString("arcore_comparison_method"));
        assertEquals(1,current.getDouble("arcore_displacement_m"),1e-6);
    }
    private JSONObject record(String id,float x) throws Exception {
        return new JSONObject().put("trial_id",id).put("map_id","m").put("session_id","s")
            .put("world_from_camera",ExperimentStore.pose(Transform.from(new float[]{x,0,0},new float[]{0,0,0,1})));
    }
}
