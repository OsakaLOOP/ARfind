package com.arfind.lab.core;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class MapData {
    public String id=UUID.randomUUID().toString();
    public String sessionId="";
    public long createdWallMs;
    public String cloudAnchorId="";
    public final List<Keyframe> frames=new ArrayList<>();
    public int pointCount() {
        int count=0;
        for(Keyframe frame:frames) for(double[] p:frame.points) if(p!=null) count++;
        return count;
    }
    public static final class Keyframe {
        public final Features features;
        public final Transform mapFromCamera;
        public final double fx,fy,cx,cy;
        public final long timestampNs;
        public final double[][] points;
        public Keyframe(Features features,Transform pose,double fx,double fy,double cx,double cy,long timestampNs) {
            this.features=features; mapFromCamera=pose; this.fx=fx; this.fy=fy; this.cx=cx; this.cy=cy;
            this.timestampNs=timestampNs; points=new double[features.keypoints.length][];
        }
    }
}
