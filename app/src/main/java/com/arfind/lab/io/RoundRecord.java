package com.arfind.lab.io;

import com.arfind.lab.core.Transform;
import org.json.*;
import java.util.*;

/** 列表与详情明确比较的成功轮次，缺失位姿保留为缺失值。 */
public final class RoundRecord {
    private RoundRecord() {}
    public static void compare(JSONObject current,JSONObject previous) throws JSONException {
        if(previous==null) { current.put("comparison_status","first_round"); return; }
        if(!current.optString("map_id").equals(previous.optString("map_id"))) throw new IllegalArgumentException("跨地图位姿不可直接比较");
        if(!"localized".equals(previous.optString("status"))||previous.optJSONObject("map_from_camera")==null) {
            current.put("comparison_status","previous_pose_unavailable"); return;
        }
        Transform a=ExperimentStore.readPose(previous.getJSONObject("map_from_camera"));
        Transform b=ExperimentStore.readPose(current.getJSONObject("map_from_camera"));
        Transform delta=a.inverse().times(b);
        current.put("comparison_status","compared").put("previous_from_current",ExperimentStore.pose(delta))
            .put("rotation_euler_xyz_deg",ExperimentStore.array(delta.eulerXyzDegrees()))
            .put("rotation_convention","extrinsic_xyz_camera_right_up_back")
            .put("displacement_m",a.distance(b)).put("rotation_deg",a.rotationDegrees(b));
    }
    public static void compareArcore(JSONObject current,JSONObject previous) throws JSONException {
        if(previous==null) { current.put("arcore_comparison_status","first_arcore_round"); return; }
        if(!current.optString("session_id").equals(previous.optString("session_id"))) {
            current.put("arcore_comparison_status","different_session"); return;
        }
        if(!current.optString("map_id").equals(previous.optString("map_id"))||
           !previous.optString("trial_id").equals(current.optString("previous_trial_id"))||
           !"localized".equals(previous.optString("status"))||previous.optJSONObject("world_from_camera")==null) {
            current.put("arcore_comparison_status","baseline_unavailable"); return;
        }
        Transform now=ExperimentStore.readPose(current.getJSONObject("world_from_camera"));
        Transform before=ExperimentStore.readPose(previous.getJSONObject("world_from_camera"));
        Transform raw=before.inverse().times(now);
        current.put("arcore_raw_relative",ExperimentStore.pose(raw));
        JSONObject anchor=current.optJSONObject("arcore_baseline_anchor_world_pose");
        boolean tracked=anchor!=null&&"TRACKING".equals(current.optString("arcore_baseline_anchor_tracking"));
        current.put("arcore_comparison_method",tracked?"updated_baseline_anchor":"raw_world_poses")
            .put("arcore_reference_status",tracked?"tracked_anchor":"world_frame_unverified");
        Transform baseline=tracked?ExperimentStore.readPose(anchor):before;
        compareArcore(current,now,baseline,previous.optString("trial_id"),previous.optString("session_id"),current.optString("session_id"));
        if(tracked) current.put("arcore_anchor_update_m",before.distance(baseline))
            .put("arcore_anchor_update_deg",before.rotationDegrees(baseline))
            .put("arcore_raw_anchor_translation_difference_m",raw.distance(baseline.inverse().times(now)))
            .put("arcore_raw_anchor_rotation_difference_deg",raw.rotationDegrees(baseline.inverse().times(now)));
    }
    public static void compareArcore(JSONObject current,Transform currentPose,Transform previousPose,String previousTrial,
                                     String previousSession,String currentSession) throws JSONException {
        if(previousPose==null||previousTrial==null||previousTrial.isEmpty()||!currentSession.equals(previousSession)) {
            current.put("arcore_comparison_status",previousPose==null?"first_arcore_round":"different_session"); return;
        }
        Transform delta=previousPose.inverse().times(currentPose);
        current.put("arcore_comparison_status","compared").put("arcore_previous_trial_id",previousTrial)
            .put("arcore_rotation_euler_xyz_deg",ExperimentStore.array(delta.eulerXyzDegrees()))
            .put("arcore_relative",ExperimentStore.pose(delta)).put("arcore_displacement_m",previousPose.distance(currentPose))
            .put("arcore_rotation_deg",previousPose.rotationDegrees(currentPose));
        if(current.has("previous_from_current")&&previousTrial.equals(current.optString("previous_trial_id"))) {
            Transform light=ExperimentStore.readPose(current.getJSONObject("previous_from_current"));
            current.put("lightglue_arcore_translation_difference_m",light.distance(delta))
                .put("lightglue_arcore_rotation_difference_deg",light.rotationDegrees(delta));
        }
    }
    public static String status(JSONObject r) {
        return switch(r.optString("status")) {
            case "localized" -> "定位成功";
            case "reference_saved" -> "基准已保存";
            case "capturing" -> "采集当前帧";
            case "processing" -> "定位计算中";
            case "localization_failed" -> "定位失败";
            case "cancelled","cancelled_by_user" -> "已取消";
            case "interrupted_process","interrupted_background" -> "实验中断";
            default -> "未完成 · "+r.optString("status");
        };
    }
    public static String summary(JSONObject r) {
        if(r.has("displacement_m")) {
            String value=String.format(Locale.CHINA,"相对第 %d 次成功定位  %.2f cm · 总旋转 %.2f°",r.optInt("baseline_round_index"),r.optDouble("displacement_m")*100,r.optDouble("rotation_deg"));
            try { if(r.optJSONObject("previous_from_current")!=null) value+=rotationLine(ExperimentStore.readPose(r.getJSONObject("previous_from_current"))); }
            catch(JSONException ignored) {}
            return value;
        }
        return switch(r.optString("comparison_status")) {
            case "first_round" -> "首次定位 · 无前次比较";
            case "previous_pose_unavailable" -> "前次无有效位姿 · 本次已定位";
            default -> status(r);
        };
    }
    private static String shortId(String id) { return id.substring(0,Math.min(8,id.length())); }
    public static JSONObject presentation(JSONObject r) throws JSONException {
        String id=r.optString("trial_id"),map=r.optString("map_id");
        String time=new java.text.SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA).format(new Date(r.optLong("created_wall_ms")));
        String title=(r.has("round_index")?"第 "+r.optInt("round_index")+" 次":"历史试次")+" · "+time+" · "+status(r);
        String mode=r.optString("mode").equals("cloud_anchor")?"Cloud Anchors":"LightGlue";
        String metadata=mode+" · "+shortId(id)+"\n比较基准 "+(r.isNull("previous_trial_id")||!r.has("previous_trial_id")?"--":shortId(r.optString("previous_trial_id")))
            +(r.has("gap_ms")?String.format(Locale.CHINA," · 间隔 %.2f s",r.optDouble("gap_ms")/1000):"");
        String movement=summary(r);
        JSONObject delta=r.optJSONObject("previous_from_current");
        if(delta==null) delta=r.optJSONObject("reference_from_camera");
        if(delta!=null) {
            JSONArray t=delta.optJSONArray("translation_m");
            if(t!=null) movement+=String.format(Locale.CHINA,"\nΔX %+.2f   ΔY %+.2f   ΔZ %+.2f cm",100*t.optDouble(0),100*t.optDouble(1),100*t.optDouble(2));
            if(!r.has("displacement_m")) movement+=rotationLine(ExperimentStore.readPose(delta));
        }
        if(r.has("arcore_displacement_m")) {
            movement+=String.format(Locale.CHINA,"\nARCore 相对 %.2f cm · 总旋转 %.2f°",
                r.optDouble("arcore_displacement_m")*100,r.optDouble("arcore_rotation_deg"));
            if(r.optJSONObject("arcore_relative")!=null) movement+=rotationLine(ExperimentStore.readPose(r.getJSONObject("arcore_relative")));
            if(r.optString("previous_trial_id").equals(r.optString("arcore_previous_trial_id"))&&r.has("lightglue_arcore_translation_difference_m"))
                movement+=String.format(Locale.CHINA,"\n差异 %.2f cm / %.2f°",r.optDouble("lightglue_arcore_translation_difference_m")*100,r.optDouble("lightglue_arcore_rotation_difference_deg"));
            else if(r.has("previous_from_current")) movement+="\n比较基准不同 · 差异无效";
            if(!"updated_baseline_anchor".equals(r.optString("arcore_comparison_method"))) movement+="\nARCore 世界坐标连续性未验证";
            else if(r.optDouble("arcore_anchor_update_m",0)>0.05||r.optDouble("arcore_anchor_update_deg",0)>5)
                movement+=String.format(Locale.CHINA,"\nARCore 参考更新 %.2f cm / %.2f°",100*r.optDouble("arcore_anchor_update_m"),r.optDouble("arcore_anchor_update_deg"));
        }
        else if("different_session".equals(r.optString("arcore_comparison_status"))) movement+="\nARCore 相对：跨 Session，不比较";
        JSONObject g=r.optJSONObject("geometry"); if(g==null) g=r.optJSONObject("result");
        String quality="几何数据 --";
        if(g!=null&&g.has("inliers")) quality=String.format(Locale.CHINA,"内点 %d/%d · %.1f%%\n重投影 %.2f px · 覆盖 %.1f%%",g.optInt("inliers"),g.optInt("correspondences_3d_2d",g.optInt("matches")),100*g.optDouble("inlier_ratio",0),g.optDouble("reprojection_rms_px"),100*g.optDouble("coverage",g.optDouble("inlier_coverage",0)));
        JSONObject perf=r.optJSONObject("performance");
        String timing=r.has("computation_ms")?String.format(Locale.CHINA,"计算 %.2f s",r.optDouble("computation_ms")/1000):"计算 --";
        if(r.has("total_processing_ms")) timing+=String.format(Locale.CHINA," · 总处理 %.2f s",r.optDouble("total_processing_ms")/1000);
        if(perf!=null) timing+=String.format(Locale.CHINA,"\nCPU 时间 %.2f s · 峰值 PSS %.0f MB",perf.optDouble("process_cpu_ms")/1000,perf.optDouble("peak_pss_kb")/1024);
        JSONObject concise=new JSONObject(r.toString()); concise.remove("trace"); concise.remove("images");
        JSONObject p=concise.optJSONObject("performance"); if(p!=null) { p.remove("samples"); p.remove("events"); }
        return new JSONObject().put("id",id).put("map_id",map).put("title",title).put("metadata",metadata).put("movement",movement)
            .put("quality",quality).put("timing",timing).put("detail",concise.toString(2));
    }
    private static String rotationLine(Transform delta) {
        double[] angles=delta.eulerXyzDegrees();
        return String.format(Locale.CHINA,"\n相机旋转 X %+.2f°\nY %+.2f° · Z %+.2f°",angles[0],angles[1],angles[2]);
    }
}
