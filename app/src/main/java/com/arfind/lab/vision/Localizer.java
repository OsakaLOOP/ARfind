package com.arfind.lab.vision;

import com.arfind.lab.core.*;
import java.util.*;

public final class Localizer {
    private final LightGlueEngine engine;
    public Localizer(LightGlueEngine engine) { this.engine=engine; }
    public MapData refine(MapData source,List<Transform> updatedPoses) throws Exception {
        if(source.frames.size()!=updatedPoses.size()) throw new IllegalArgumentException("关键帧锚点数量不一致");
        MapData refined=new MapData(); refined.id=source.id; refined.sessionId=source.sessionId;
        refined.createdWallMs=source.createdWallMs; refined.cloudAnchorId=source.cloudAnchorId;
        for(int i=0;i<source.frames.size();i++) {
            MapData.Keyframe previous=source.frames.get(i);
            MapData.Keyframe frame=new MapData.Keyframe(previous.features,updatedPoses.get(i),previous.fx,previous.fy,previous.cx,previous.cy,previous.timestampNs);
            matchNeighbors(refined,frame); refined.frames.add(frame);
        }
        return refined;
    }
    public MapData.Keyframe addKeyframe(MapData map,Observation observation,Transform mapFromCamera) throws Exception {
        Features features=engine.extract(observation);
        MapData.Keyframe frame=new MapData.Keyframe(features,mapFromCamera,observation.fx,observation.fy,observation.cx,observation.cy,observation.timestampNs);
        matchNeighbors(map,frame);
        map.frames.add(frame); return frame;
    }
    private void matchNeighbors(MapData map,MapData.Keyframe frame) throws Exception {
        // 使用不同长度的邻近基线，兼顾连续覆盖和较远场景的视差。
        Set<Integer> neighbors=new LinkedHashSet<>();
        for(int offset:new int[]{1,2,4}) if(map.frames.size()>=offset) neighbors.add(map.frames.size()-offset);
        for(int index:neighbors) {
            MapData.Keyframe previous=map.frames.get(index);
            double baseline=previous.mapFromCamera.distance(frame.mapFromCamera);
            if(baseline>=0.06&&baseline<=3) Geometry.triangulate(previous,frame,engine.match(previous.features,frame.features));
        }
    }
    public Geometry.Solution locate(MapData map,Observation observation,java.util.function.BooleanSupplier cancelled) throws Exception {
        if(cancelled.getAsBoolean()) return null;
        Features query=engine.extract(observation);
        List<Candidate> candidates=new ArrayList<>();
        // 对所有关键帧匹配，实验基线优先保证地图覆盖；耗时独立于观测窗口。
        for(MapData.Keyframe frame:map.frames) {
            if(cancelled.getAsBoolean()) return null;
            int valid=0; for(double[] p:frame.points) if(p!=null) valid++;
            if(valid<12) continue;
            List<LightGlueEngine.Match> matches=engine.match(frame.features,query);
            List<double[]> points=new ArrayList<>(); List<float[]> pixels=new ArrayList<>();
            for(LightGlueEngine.Match match:matches) if(frame.points[match.a]!=null) { points.add(frame.points[match.a]); pixels.add(query.keypoints[match.b]); }
            Geometry.Solution solution=Geometry.solve(points,pixels,observation);
            if(solution!=null) candidates.add(new Candidate(solution,frame,matches));
        }
        if(candidates.isEmpty()) return null;
        candidates.sort(Comparator.<Candidate>comparingInt(c->c.solution.inliers).reversed().thenComparingDouble(c->c.solution.reprojectionRms));
        Geometry.Solution best=candidates.get(0).solution;
        Map<Integer,PointMatch> merged=new HashMap<>();
        for(Candidate candidate:candidates) {
            if(candidate.solution.mapFromCamera.distance(best.mapFromCamera)>0.10 || candidate.solution.mapFromCamera.rotationDegrees(best.mapFromCamera)>5) continue;
            for(LightGlueEngine.Match match:candidate.matches) {
                double[] p=candidate.frame.points[match.a]; if(p==null) continue;
                PointMatch old=merged.get(match.b);
                if(old==null||old.score<match.score) merged.put(match.b,new PointMatch(p,match.score));
            }
        }
        List<double[]> points=new ArrayList<>(); List<float[]> pixels=new ArrayList<>();
        for(var entry:merged.entrySet()) { points.add(entry.getValue().point); pixels.add(query.keypoints[entry.getKey()]); }
        Geometry.Solution fused=Geometry.solve(points,pixels,observation);
        return fused!=null&&fused.inliers>=best.inliers&&fused.mapFromCamera.distance(best.mapFromCamera)<0.10&&fused.mapFromCamera.rotationDegrees(best.mapFromCamera)<5?fused:best;
    }
    private record Candidate(Geometry.Solution solution,MapData.Keyframe frame,List<LightGlueEngine.Match> matches) {}
    private record PointMatch(double[] point,float score) {}
}
