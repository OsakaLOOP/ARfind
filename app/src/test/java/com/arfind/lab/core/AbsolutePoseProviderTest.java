package com.arfind.lab.core;

import com.arfind.lab.vision.AbsolutePoseProvider;
import org.junit.Test;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public final class AbsolutePoseProviderTest {

    @Test
    public void testSubmitAbsoluteInitial() {
        AbsolutePoseProvider provider = new AbsolutePoseProvider();
        assertNull(provider.latest());

        Transform t = Transform.identity();
        double[] cov = new double[36];
        for (int i = 0; i < 6; i++) cov[i * 6 + i] = 0.01;

        provider.submitAbsolute(1_000_000L, t, cov, AbsolutePoseProvider.SOURCE_VISUAL, 0.0);

        AbsolutePoseProvider.Snapshot snap = provider.latest();
        assertNotNull(snap);
        assertEquals(1_000_000L, snap.timestampNs());
        assertEquals("absolute", snap.status());
        assertEquals(0.0, snap.innovation(), 1e-6);
        assertEquals(1.0, snap.confidence(), 1e-6);
    }

    @Test
    public void testSubmitArRelativePropagation() {
        AbsolutePoseProvider provider = new AbsolutePoseProvider();
        Transform initPose = new Transform(new double[]{
            1, 0, 0, 0,
            0, 1, 0, 0,
            0, 0, 1, 0,
            1.0, 2.0, 3.0, 1
        });
        double[] cov = new double[36];
        for (int i = 0; i < 6; i++) cov[i * 6 + i] = 0.01;

        provider.submitAbsolute(1_000_000L, initPose, cov, AbsolutePoseProvider.SOURCE_VISUAL, 0.0);

        // 第一次 AR 相对位姿：设立基准
        Transform arPose1 = Transform.identity();
        provider.submitArRelative(1_050_000L, arPose1);

        // 第二次 AR 相对位姿：相机沿 X 平移 0.1m
        Transform arPose2 = new Transform(new double[]{
            1, 0, 0, 0,
            0, 1, 0, 0,
            0, 0, 1, 0,
            0.1, 0, 0, 1
        });
        provider.submitArRelative(1_100_000L, arPose2);

        AbsolutePoseProvider.Snapshot snap = provider.latest();
        assertNotNull(snap);
        assertEquals("propagated", snap.status());

        // 推演位置平移应反映 0.1m
        double dist = initPose.distance(snap.mapFromCamera());
        assertEquals(0.1, dist, 1e-4);

        // 协方差应由于过程噪声而膨胀 (> 0.01)
        assertTrue(snap.covariance6x6()[0] > 0.01);
    }

    @Test
    public void testInformationFilterUpdate() {
        AbsolutePoseProvider provider = new AbsolutePoseProvider();
        Transform t1 = Transform.identity();
        double[] cov1 = new double[36];
        for (int i = 0; i < 6; i++) cov1[i * 6 + i] = 0.04;

        provider.submitAbsolute(1_000_000L, t1, cov1, AbsolutePoseProvider.SOURCE_VISUAL, 0.0);

        // 第二次绝对观测，位置微移 0.02m
        Transform t2 = new Transform(new double[]{
            1, 0, 0, 0,
            0, 1, 0, 0,
            0, 0, 1, 0,
            0.02, 0, 0, 1
        });
        double[] cov2 = new double[36];
        for (int i = 0; i < 6; i++) cov2[i * 6 + i] = 0.04;

        provider.submitAbsolute(2_000_000L, t2, cov2, AbsolutePoseProvider.SOURCE_VISUAL, 0.02);

        AbsolutePoseProvider.Snapshot snap = provider.latest();
        assertNotNull(snap);
        assertEquals("absolute", snap.status());

        // 融合后方差应减小 ~ 0.02
        assertTrue(snap.covariance6x6()[0] < 0.03);
        // 融合位置在 0.01m 附近
        double distFromOrigin = Transform.identity().distance(snap.mapFromCamera());
        assertEquals(0.01, distFromOrigin, 5e-3);
    }

    @Test
    public void testLargeJumpTriggersReset() {
        AbsolutePoseProvider provider = new AbsolutePoseProvider();
        Transform t1 = Transform.identity();
        double[] cov1 = new double[36];
        for (int i = 0; i < 6; i++) cov1[i * 6 + i] = 0.01;

        provider.submitAbsolute(1_000_000L, t1, cov1, AbsolutePoseProvider.SOURCE_VISUAL, 0.0);
        long v1 = provider.latest().referenceVersion();

        // 突发 1.5m 大跳变
        Transform tJump = new Transform(new double[]{
            1, 0, 0, 0,
            0, 1, 0, 0,
            0, 0, 1, 0,
            1.5, 0, 0, 1
        });
        provider.submitAbsolute(2_000_000L, tJump, cov1, AbsolutePoseProvider.SOURCE_VISUAL, 1.5);

        AbsolutePoseProvider.Snapshot snap = provider.latest();
        assertNotNull(snap);
        assertEquals("reset_absolute", snap.status());
        assertTrue(snap.referenceVersion() > v1);
        assertEquals(0.0, tJump.distance(snap.mapFromCamera()), 1e-6);
    }

    @Test
    public void testSubscribe() {
        AbsolutePoseProvider provider = new AbsolutePoseProvider();
        AtomicInteger count = new AtomicInteger();
        provider.subscribe(s -> count.incrementAndGet());

        double[] cov = new double[36]; for(int i=0;i<6;i++) cov[i*6+i]=0.01;
        provider.submitAbsolute(1_000_000L, Transform.identity(), cov, AbsolutePoseProvider.SOURCE_VISUAL, 0.0);

        assertEquals(1, count.get());
    }
}
