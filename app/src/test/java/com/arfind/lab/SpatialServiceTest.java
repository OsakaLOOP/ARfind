package com.arfind.lab;
import com.arfind.lab.spatial.AbsolutePoseService; import org.junit.Test; import static org.junit.Assert.*;
public final class SpatialServiceTest {
 @Test public void publishesAbsolutePoseAndVersion(){ AbsolutePoseService s=new AbsolutePoseService(); s.start(); double[] p=new double[16]; p[0]=p[5]=p[10]=p[15]=1; s.submitAbsoluteObservation(10,p,null,1,0); assertEquals(10,s.latest().timestampNs()); s.resetReference(); assertNull(s.latest()); }
}
