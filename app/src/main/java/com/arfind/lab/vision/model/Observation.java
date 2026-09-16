package com.arfind.lab.vision.model;
import com.arfind.lab.spatial.Transform;

public final class Observation {
    public final long timestampNs;
    public final int width,height;
    public final byte[] gray;
    public final double fx,fy,cx,cy;
    public final Transform worldFromCamera;
    public Observation(long timestampNs,int width,int height,byte[] gray,double fx,double fy,double cx,double cy,Transform pose) {
        this.timestampNs=timestampNs; this.width=width; this.height=height; this.gray=gray;
        this.fx=fx; this.fy=fy; this.cx=cx; this.cy=cy; worldFromCamera=pose;
    }
}
