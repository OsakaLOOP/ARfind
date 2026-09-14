package com.arfind.lab.vision;

import com.arfind.lab.core.*;
import java.util.*;
import java.util.function.Consumer;
import org.opencv.core.*;
import org.opencv.features2d.BFMatcher;

public final class Localizer implements AutoCloseable {
    private final LightGlueEngine engine;
    private final Map<MapData.Keyframe,Mat> descriptorCache=new IdentityHashMap<>();
    private final Map<FeaturePair,List<LightGlueEngine.Match>> mappingMatches=new HashMap<>();
    private String matchingMapId="";
    public Localizer(LightGlueEngine engine) { this.engine=engine; }
    public MapData refine(MapData source,List<Transform> updatedPoses,Consumer<ComputeProgress> progress) throws Exception {
        if(source.frames.size()!=updatedPoses.size()) throw new IllegalArgumentException("关键帧锚点数量不一致");
        MapData refined=new MapData(); refined.id=source.id; refined.sessionId=source.sessionId;
        refined.createdWallMs=source.createdWallMs; refined.cloudAnchorId=source.cloudAnchorId;
        for(int i=0;i<source.frames.size();i++) {
            long started=System.nanoTime();
            progress.accept(new ComputeProgress("地图复算",i,source.frames.size(),0,-1,-1,-1,-1,Double.NaN,Double.NaN));
            MapData.Keyframe previous=source.frames.get(i);
            MapData.Keyframe frame=new MapData.Keyframe(previous.features,updatedPoses.get(i),previous.fx,previous.fy,previous.cx,previous.cy,previous.timestampNs);
            matchNeighbors(refined,frame,progress); refined.frames.add(frame);
            progress.accept(new ComputeProgress("地图复算",i+1,source.frames.size(),millis(started),-1,-1,-1,-1,Double.NaN,Double.NaN));
        }
        return refined;
    }
    public MapData.Keyframe addKeyframe(MapData map,Observation observation,Transform mapFromCamera,Consumer<ComputeProgress> progress) throws Exception {
        long start=System.nanoTime();
        progress.accept(new ComputeProgress("特征提取",0,1,0,-1,-1,-1,-1,Double.NaN,Double.NaN));
        Features features=engine.extract(observation);
        progress.accept(new ComputeProgress("特征提取",1,1,millis(start),features.keypoints.length,-1,-1,-1,Double.NaN,Double.NaN));
        MapData.Keyframe frame=new MapData.Keyframe(features,mapFromCamera,observation.fx,observation.fy,observation.cx,observation.cy,observation.timestampNs);
        matchNeighbors(map,frame,progress);
        map.frames.add(frame); return frame;
    }
    private void matchNeighbors(MapData map,MapData.Keyframe frame,Consumer<ComputeProgress> progress) throws Exception {
        if(!map.id.equals(matchingMapId)) { mappingMatches.clear(); matchingMapId=map.id; }
        // 使用不同长度的邻近基线，兼顾连续覆盖和较远场景的视差。
        Set<Integer> neighbors=new LinkedHashSet<>();
        for(int offset:new int[]{1,2,4}) if(map.frames.size()>=offset) neighbors.add(map.frames.size()-offset);
        for(int index:neighbors) {
            MapData.Keyframe previous=map.frames.get(index);
            double baseline=previous.mapFromCamera.distance(frame.mapFromCamera);
            if(baseline>=0.06&&baseline<=3) {
                long start=System.nanoTime();
                progress.accept(new ComputeProgress("建图匹配 · 关键帧 "+(index+1),0,1,0,-1,-1,-1,-1,Double.NaN,Double.NaN));
                FeaturePair pair=new FeaturePair(previous.features,frame.features);
                List<LightGlueEngine.Match> matches=mappingMatches.get(pair);
                if(matches==null) { matches=List.copyOf(engine.match(previous.features,frame.features)); mappingMatches.put(pair,matches); }
                Geometry.triangulate(previous,frame,matches);
                progress.accept(new ComputeProgress("建图匹配 · 关键帧 "+(index+1),1,1,millis(start),Math.min(previous.features.keypoints.length,frame.features.keypoints.length),matches.size(),-1,-1,Double.NaN,Double.NaN));
            }
        }
    }
    public Geometry.Solution locate(MapData map,Observation observation,java.util.function.BooleanSupplier cancelled,Consumer<ComputeProgress> progress) throws Exception {
        if(cancelled.getAsBoolean()) return null;
        long start=System.nanoTime();
        progress.accept(new ComputeProgress("SuperPoint 特征提取",0,1,0,-1,-1,-1,-1,Double.NaN,Double.NaN));
        Features query=engine.extract(observation);
        progress.accept(new ComputeProgress("SuperPoint 特征提取",1,1,millis(start),query.keypoints.length,-1,-1,-1,Double.NaN,Double.NaN));
        List<Candidate> candidates=new ArrayList<>();
        start=System.nanoTime();
        progress.accept(new ComputeProgress("描述子候选筛选",0,map.frames.size(),0,-1,-1,-1,-1,Double.NaN,Double.NaN));
        List<MapData.Keyframe> ranked=rank(map,query,cancelled);
        progress.accept(new ComputeProgress("描述子候选筛选",map.frames.size(),map.frames.size(),millis(start),-1,-1,-1,-1,Double.NaN,Double.NaN));
        // 优先检查四个候选，成功解一致时结束搜索；无解或候选冲突时继续检查其余地图。
        for(int index=0;index<ranked.size();index++) {
            if(index>=4&&!candidates.isEmpty()&&agree(candidates)) break;
            int searchTotal=index<4?Math.min(4,ranked.size()):ranked.size();
            MapData.Keyframe frame=ranked.get(index);
            if(cancelled.getAsBoolean()) return null;
            int valid=0; for(double[] p:frame.points) if(p!=null) valid++;
            if(valid<12) {
                progress.accept(new ComputeProgress("关键帧跳过 · 三维点不足",index+1,searchTotal,0,-1,-1,-1,-1,Double.NaN,Double.NaN)); continue;
            }
            start=System.nanoTime();
            progress.accept(new ComputeProgress(index<4?"LightGlue 优先候选":"LightGlue 扩展搜索",index,searchTotal,0,Math.min(frame.features.keypoints.length,query.keypoints.length),-1,-1,-1,Double.NaN,Double.NaN));
            List<LightGlueEngine.Match> matches=engine.match(frame.features,query);
            progress.accept(new ComputeProgress("LightGlue 匹配完成",index+1,searchTotal,millis(start),Math.min(frame.features.keypoints.length,query.keypoints.length),matches.size(),-1,-1,Double.NaN,Double.NaN));
            List<double[]> points=new ArrayList<>(); List<float[]> pixels=new ArrayList<>();
            for(LightGlueEngine.Match match:matches) if(frame.points[match.a]!=null) { points.add(frame.points[match.a]); pixels.add(query.keypoints[match.b]); }
            start=System.nanoTime();
            Geometry.Solution solution=Geometry.solve(points,pixels,observation);
            progress.accept(new ComputeProgress("PnP 几何检查",index+1,searchTotal,millis(start),Math.min(frame.features.keypoints.length,query.keypoints.length),matches.size(),points.size(),solution==null?0:solution.inliers,solution==null?Double.NaN:solution.reprojectionRms,solution==null?Double.NaN:solution.coverage));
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
        start=System.nanoTime();
        Geometry.Solution fused=Geometry.solve(points,pixels,observation);
        Geometry.Solution result=fused!=null&&fused.inliers>=best.inliers&&fused.mapFromCamera.distance(best.mapFromCamera)<0.10&&fused.mapFromCamera.rotationDegrees(best.mapFromCamera)<5?fused:best;
        progress.accept(new ComputeProgress("位姿求解完成",map.frames.size(),map.frames.size(),millis(start),query.keypoints.length,result.matches,result.matches,result.inliers,result.reprojectionRms,result.coverage));
        return result;
    }
    private static double millis(long start) { return (System.nanoTime()-start)/1e6; }
    private static boolean agree(List<Candidate> candidates) {
        Transform first=candidates.get(0).solution.mapFromCamera;
        for(Candidate candidate:candidates) if(first.distance(candidate.solution.mapFromCamera)>0.10||first.rotationDegrees(candidate.solution.mapFromCamera)>5) return false;
        return true;
    }
    private List<MapData.Keyframe> rank(MapData map,Features query,java.util.function.BooleanSupplier cancelled) {
        var iterator=descriptorCache.entrySet().iterator();
        while(iterator.hasNext()) { var entry=iterator.next(); if(!map.frames.contains(entry.getKey())) { entry.getValue().release(); iterator.remove(); } }
        List<Ranked> ranked=new ArrayList<>(); Mat queryMat=descriptorMat(query); BFMatcher matcher=BFMatcher.create(Core.NORM_L2,false);
        try {
            for(MapData.Keyframe frame:map.frames) {
                if(cancelled.getAsBoolean()) break;
                Mat source=descriptorCache.get(frame); if(source==null) { source=descriptorMat(frame.features); descriptorCache.put(frame,source); }
                List<MatOfDMatch> pairs=new ArrayList<>(); double score=0;
                try {
                    if(query.keypoints.length>=2&&frame.features.keypoints.length>0) {
                        matcher.knnMatch(source,queryMat,pairs,2);
                        for(MatOfDMatch pair:pairs) {
                            DMatch[] matches=pair.toArray();
                            if(matches.length==2&&matches[0].distance<0.85*matches[1].distance&&frame.points[matches[0].queryIdx]!=null) score+=1;
                        }
                    }
                } finally { for(MatOfDMatch pair:pairs) pair.release(); }
                ranked.add(new Ranked(frame,score));
            }
        } finally { queryMat.release(); matcher.clear(); }
        ranked.sort(Comparator.comparingDouble(Ranked::score).reversed());
        List<MapData.Keyframe> ordered=new ArrayList<>(); for(Ranked candidate:ranked) ordered.add(candidate.frame); return ordered;
    }
    private static Mat descriptorMat(Features features) {
        Mat matrix=new Mat(features.descriptors.length,256,CvType.CV_32F);
        for(int i=0;i<features.descriptors.length;i++) matrix.put(i,0,features.descriptors[i]); return matrix;
    }
    private record Ranked(MapData.Keyframe frame,double score) {}
    private record Candidate(Geometry.Solution solution,MapData.Keyframe frame,List<LightGlueEngine.Match> matches) {}
    private record PointMatch(double[] point,float score) {}
    private record FeaturePair(Features a,Features b) {}
    public void clearDescriptorCache() { for(Mat matrix:descriptorCache.values()) matrix.release(); descriptorCache.clear(); mappingMatches.clear(); }
    @Override public void close() { clearDescriptorCache(); }
}
