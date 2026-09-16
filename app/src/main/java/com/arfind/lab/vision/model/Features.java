package com.arfind.lab.vision.model;
import com.arfind.lab.spatial.Transform;

public final class Features {
    public final int width,height;
    public final float[][] keypoints,descriptors;
    public Features(int width,int height,float[][] keypoints,float[][] descriptors) {
        if(keypoints.length!=descriptors.length) throw new IllegalArgumentException("特征数量不一致");
        this.width=width; this.height=height; this.keypoints=keypoints; this.descriptors=descriptors;
    }
}
