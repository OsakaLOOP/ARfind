package com.arfind.lab.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class CameraRotationTest {
    private Transform rotation(int axis,double degrees) {
        float[] q={0,0,0,(float)Math.cos(Math.toRadians(degrees)/2)};
        q[axis]=(float)Math.sin(Math.toRadians(degrees)/2);
        return Transform.from(new float[3],q);
    }
    private Transform compose(double[] angles) {
        return rotation(2,angles[2]).times(rotation(1,angles[1])).times(rotation(0,angles[0]));
    }
    @Test public void signedPhysicalCameraAxes() {
        for(int axis=0;axis<3;axis++) {
            double[] expected=new double[3]; expected[axis]=-35;
            assertArrayEquals(expected,rotation(axis,-35).eulerXyzDegrees(),1e-5);
        }
    }
    @Test public void combinedRotationReconstructsPoseIncludingSingularities() {
        for(double y:new double[]{-90,-89.99,-40,0,45,89.99,90}) {
            Transform original=compose(new double[]{28,y,-137});
            double[] angles=original.eulerXyzDegrees();
            assertTrue(original.rotationDegrees(compose(angles))<1e-4);
        }
    }
    @Test public void cameraAxesAreRelativeToBaselineOrientation() {
        Transform baseline=compose(new double[]{20,30,50});
        Transform current=baseline.times(rotation(0,25));
        assertArrayEquals(new double[]{25,0,0},baseline.inverse().times(current).eulerXyzDegrees(),1e-5);
    }
}
