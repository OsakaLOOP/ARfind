package com.arfind.lab.core;

import org.junit.Test;
import java.io.*;
import static org.junit.Assert.*;

public class CoreTest {
    @Test public void rigidTransformRoundTripAndRelativeMotion() {
        Transform a=Transform.from(new float[]{1,2,3},new float[]{0,0.70710677f,0,0.70710677f});
        assertArrayEquals(Transform.identity().m,a.inverse().times(a).m,1e-7);
        double[] p=a.point(0,0,-1); assertArrayEquals(new double[]{0,2,3},p,1e-6);
        Transform b=a.times(Transform.from(new float[]{0.05f,0,0},new float[]{0,0,0,1}));
        assertEquals(0.05,a.inverse().times(b).m[12],1e-7);
        assertEquals(0,a.rotationDegrees(b),1e-5);
        assertArrayEquals(a.m,Transform.from(a.translationFloats(),a.quaternionFloats()).m,1e-6);
    }
    @Test public void opticalConventionAndAntipodalQuaternion() {
        Transform flip=Transform.opticalFlip(); assertArrayEquals(new double[]{1,-2,-3},flip.point(1,2,3),1e-9);
        assertArrayEquals(Transform.identity().m,flip.times(flip).m,1e-9);
        assertEquals(0,Transform.from(new float[3],new float[]{0,0,0,-1}).rotationDegrees(Transform.identity()),1e-9);
        assertEquals(180,flip.rotationDegrees(Transform.identity()),1e-9);
    }
    @Test public void measurementWindowAndStrictGap() {
        assertFalse(ExperimentPolicy.windowEnded(50,3_000_000_049L));
        assertTrue(ExperimentPolicy.windowEnded(50,3_000_000_050L));
        assertFalse(ExperimentPolicy.recallAllowed(60_000)); assertTrue(ExperimentPolicy.recallAllowed(60_001));
        assertEquals(61_000,ExperimentPolicy.gapMs(1_000,500,7,100,61_500,7));
        assertEquals(62_000,ExperimentPolicy.gapMs(1_000,500,7,63_000,100,8));
    }
    @Test public void mapRoundTripPreservesMetricPointsAndDescriptors() throws Exception {
        MapData map=new MapData(); map.sessionId="test-session"; map.createdWallMs=42; map.cloudAnchorId="cloud";
        float[][] desc=new float[2][256]; desc[1][255]=0.125f;
        MapData.Keyframe frame=new MapData.Keyframe(new Features(640,480,new float[][]{{100,200},{300,250}},desc),Transform.identity(),500,500,320,240,123);
        frame.points[1]=new double[]{1,2,-3}; map.frames.add(frame);
        ByteArrayOutputStream buffer=new ByteArrayOutputStream(); MapCodec.write(map,buffer);
        MapData restored=MapCodec.read(new ByteArrayInputStream(buffer.toByteArray()));
        assertEquals(map.id,restored.id); assertEquals(1,restored.pointCount());
        assertArrayEquals(frame.points[1],restored.frames.get(0).points[1],0);
        assertEquals(0.125f,restored.frames.get(0).features.descriptors[1][255],0);
        assertNull(restored.frames.get(0).points[0]);
        byte[] truncated=java.util.Arrays.copyOf(buffer.toByteArray(),30);
        assertThrows(IOException.class,()->MapCodec.read(new ByteArrayInputStream(truncated)));
    }
}
