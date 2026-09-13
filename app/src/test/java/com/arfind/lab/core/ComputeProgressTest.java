package com.arfind.lab.core;

import com.arfind.lab.vision.ComputeProgress;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class ComputeProgressTest {
    @Test public void geometryRatesHaveExplicitDenominators() throws Exception {
        JSONObject data=new ComputeProgress("PnP",1,4,100,512,128,80,60,1.2,0.4).json();
        assertEquals(0.25,data.getDouble("match_rate"),1e-9);
        assertEquals(0.75,data.getDouble("accepted_inlier_ratio"),1e-9);
    }
    @Test public void pendingStageDoesNotReportFabricatedGeometry() throws Exception {
        JSONObject data=new ComputeProgress("提取",0,1,0,-1,-1,-1,-1,Double.NaN,Double.NaN).json();
        assertTrue(data.isNull("match_rate")); assertTrue(data.isNull("accepted_inlier_ratio"));
        assertTrue(data.isNull("reprojection_rms_px")); assertTrue(data.isNull("matches"));
    }
}
