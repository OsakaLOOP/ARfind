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
        JSONObject current=new JSONObject().put("map_from_camera",ExperimentStore.pose(lg1));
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
}
