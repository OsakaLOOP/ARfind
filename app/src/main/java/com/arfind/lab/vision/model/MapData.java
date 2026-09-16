package com.arfind.lab.vision.model;
import com.arfind.lab.spatial.Transform;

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

    public void precomputeAll() {
        for(Keyframe frame:frames) frame.precompute();
    }

    public static final class Keyframe {
        public final Features features;
        public final Transform mapFromCamera;
        public final double fx,fy,cx,cy;
        public final long timestampNs;
        public final double[][] points;

        public float[] meanDescriptor;
        public float[] direction;
        public float[] pointBoundsMin;
        public float[] pointBoundsMax;
        public int validPointCount;

        public Keyframe(Features features,Transform pose,double fx,double fy,double cx,double cy,long timestampNs) {
            this.features=features; mapFromCamera=pose; this.fx=fx; this.fy=fy; this.cx=cx; this.cy=cy;
            this.timestampNs=timestampNs; points=new double[features.keypoints.length][];
            precompute();
        }

        public void precompute() {
            if(features!=null&&features.descriptors!=null&&features.descriptors.length>0) {
                int n=features.descriptors.length;
                float[] mean=new float[256];
                for(int i=0;i<n;i++) {
                    float[] d=features.descriptors[i];
                    for(int j=0;j<256;j++) mean[j]+=d[j];
                }
                double norm=0.0;
                for(int j=0;j<256;j++) {
                    mean[j]/=n;
                    norm+=mean[j]*mean[j];
                }
                norm=Math.sqrt(norm);
                if(norm>1e-12) {
                    for(int j=0;j<256;j++) mean[j]=(float)(mean[j]/norm);
                }
                meanDescriptor=mean;
            } else {
                meanDescriptor=new float[256];
            }

            // 光轴朝向 (mapFromCamera 第 3 列为相机光轴在地图系下的方向)
            direction=new float[]{(float)mapFromCamera.m[8],(float)mapFromCamera.m[9],(float)mapFromCamera.m[10]};

            // 点云包围盒与有效三维点计数
            int count=0;
            float minX=Float.POSITIVE_INFINITY,minY=Float.POSITIVE_INFINITY,minZ=Float.POSITIVE_INFINITY;
            float maxX=Float.NEGATIVE_INFINITY,maxY=Float.NEGATIVE_INFINITY,maxZ=Float.NEGATIVE_INFINITY;
            for(double[] p:points) {
                if(p!=null) {
                    count++;
                    float px=(float)p[0],py=(float)p[1],pz=(float)p[2];
                    if(px<minX) minX=px; if(px>maxX) maxX=px;
                    if(py<minY) minY=py; if(py>maxY) maxY=py;
                    if(pz<minZ) minZ=pz; if(pz>maxZ) maxZ=pz;
                }
            }
            validPointCount=count;
            if(count>0) {
                pointBoundsMin=new float[]{minX,minY,minZ};
                pointBoundsMax=new float[]{maxX,maxY,maxZ};
            } else {
                pointBoundsMin=new float[]{(float)mapFromCamera.m[12],(float)mapFromCamera.m[13],(float)mapFromCamera.m[14]};
                pointBoundsMax=pointBoundsMin.clone();
            }
        }
    }
}
