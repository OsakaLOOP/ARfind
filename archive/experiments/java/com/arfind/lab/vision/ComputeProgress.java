package com.arfind.lab.vision;

import org.json.*;
import java.util.Locale;

public record ComputeProgress(String stage,int completed,int total,double durationMs,
                              int featureCount,int matches,int correspondences,int inliers,
                              double reprojectionRms,double coverage) {
    public JSONObject json() throws JSONException {
        return new JSONObject().put("stage",stage).put("completed",completed).put("total",total).put("duration_ms",durationMs)
            .put("feature_count",featureCount>=0?featureCount:JSONObject.NULL).put("matches",matches>=0?matches:JSONObject.NULL).put("correspondences_3d_2d",correspondences>=0?correspondences:JSONObject.NULL)
            .put("accepted_inliers",inliers>=0?inliers:JSONObject.NULL).put("match_rate",featureCount>0&&matches>=0?(double)matches/featureCount:JSONObject.NULL)
            .put("accepted_inlier_ratio",correspondences>0&&inliers>=0?(double)inliers/correspondences:JSONObject.NULL)
            .put("reprojection_rms_px",Double.isFinite(reprojectionRms)?reprojectionRms:JSONObject.NULL)
            .put("inlier_coverage",Double.isFinite(coverage)?coverage:JSONObject.NULL);
    }
    public String quality() {
        if(matches<0) return "";
        String matching=String.format(Locale.CHINA,"匹配 %d/%d · %.1f%%",matches,featureCount,featureCount>0?100.0*matches/featureCount:0);
        if(correspondences<0) return matching;
        return matching+String.format(Locale.CHINA,"\n几何内点 %d/%d · %.1f%%",inliers,correspondences,correspondences>0?100.0*inliers/correspondences:0)
            +(Double.isFinite(reprojectionRms)?String.format(Locale.CHINA,"\n重投影 %.2f px · 覆盖 %.1f%%",reprojectionRms,coverage*100):" · 未通过");
    }
}
