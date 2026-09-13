package com.arfind.lab.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class ReferenceFrameTest {
    @Test public void recoveredReferenceSurvivesOutputResetAndRepeatedFrames() {
        Transform mapFromCamera=Transform.from(new float[]{2,1,-3},new float[]{0,0.70710677f,0,0.70710677f});
        Transform worldFromCamera=Transform.from(new float[]{8,-2,1},new float[]{0,0,0,1});
        ReferenceFrame frame=ReferenceFrame.fromLocalization(mapFromCamera,worldFromCamera);
        Transform lastReferencePose=null;
        for(int i=0;i<90;i++) {
            lastReferencePose=frame.cameraPose(worldFromCamera);
            assertArrayEquals(mapFromCamera.m,lastReferencePose.m,1e-6);
        }
        Transform step=Transform.from(new float[]{0.05f,0,0},new float[]{0,0,0,1});
        assertArrayEquals(mapFromCamera.times(step).m,frame.cameraPose(worldFromCamera.times(step)).m,1e-6);
        assertNotNull(lastReferencePose);
    }

    @Test public void nativeOriginAndRecoveredReferenceProduceSamePose() {
        Transform worldFromMap=Transform.from(new float[]{4,1,-2},new float[]{0,0,0.70710677f,0.70710677f});
        Transform expected=Transform.from(new float[]{0.2f,0.1f,-0.5f},new float[]{0,0,0,1});
        Transform worldFromCamera=worldFromMap.times(expected);
        ReferenceFrame nativeFrame=new ReferenceFrame(worldFromMap.inverse());
        ReferenceFrame recoveredFrame=ReferenceFrame.fromLocalization(expected,worldFromCamera);
        assertArrayEquals(expected.m,nativeFrame.cameraPose(worldFromCamera).m,1e-6);
        assertArrayEquals(expected.m,recoveredFrame.cameraPose(worldFromCamera).m,1e-6);
        assertThrows(NullPointerException.class,()->new ReferenceFrame(null));
    }
}
