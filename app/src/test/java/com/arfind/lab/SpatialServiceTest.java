package com.arfind.lab;

import com.arfind.lab.spatial.AbsolutePoseService;
import com.arfind.lab.spatial.Transform;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SpatialServiceTest {
    private static double[] translate(double x, double y, double z) {
        return new double[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, x, y, z, 1};
    }

    @Test
    public void publishesAbsolutePoseAndVersion() {
        AbsolutePoseService s = new AbsolutePoseService();
        s.start();
        s.selectMap("room-a", 2);
        assertTrue(s.submitAbsoluteObservation(10, translate(1, 0, 0), null, AbsolutePoseService.VISUAL, 0));
        assertEquals(10, s.latest().timestampNs());
        assertEquals(2L, s.latest().referenceVersion());
        assertEquals("room-a", s.latest().mapId());
        s.resetReference();
        assertNull(s.latest());
    }

    @Test
    public void timeAlignedObservationInterpolatesWorldPose() {
        AbsolutePoseService s = new AbsolutePoseService();
        s.start();
        s.selectMap("room-b", 1);
        // ARCore 相机从 x=0 匀速移动到 x=2（间隔 100ms）
        s.submitArFrame(1_000_000_000L, translate(0.0, 0.0, 0.0));
        s.submitArFrame(1_100_000_000L, translate(2.0, 0.0, 0.0));

        // 视觉观测时间戳落在中间 1.05s，真实地图平移偏移为 +5m（故相机在地图系 x = 1.0 + 5.0 = 6.0）
        boolean ok = s.submitAbsoluteObservation(
                1_050_000_000L, translate(6.0, 0.0, 0.0),
                AbsolutePoseService.diagonal(0.01), AbsolutePoseService.VISUAL, 0);
        assertTrue(ok);

        // 最新输出对应 1.10s 帧（world x=2.0），应精确推算出 map x = 2.0 + 5.0 = 7.0
        AbsolutePoseService.Snapshot latest = s.latest();
        assertNotNull(latest);
        assertEquals(1_100_000_000L, latest.timestampNs());
        assertEquals(7.0, latest.mapFromCamera()[12], 1e-3);
    }

    @Test
    public void rejectsOutlierAndFusesConsistentCloudAndVisualObservations() {
        AbsolutePoseService s = new AbsolutePoseService();
        s.start();
        s.selectMap("room-c", 1);
        s.submitArFrame(1_000_000_000L, translate(0, 0, 0));
        assertTrue(s.submitAbsoluteObservation(
                1_000_000_000L, translate(1.0, 0, 0),
                AbsolutePoseService.diagonal(0.01), AbsolutePoseService.VISUAL, 0));

        // 严重离群跳变（+5 米）应被马氏门控拒绝
        assertFalse(s.submitAbsoluteObservation(
                1_100_000_000L, translate(6.0, 0, 0),
                AbsolutePoseService.diagonal(0.01), AbsolutePoseService.CLOUD, 0));

        // 一致的多源 Cloud Anchor 观测（1.02 米）应通过门控并完成融合
        s.submitArFrame(1_100_000_000L, translate(0, 0, 0));
        assertTrue(s.submitAbsoluteObservation(
                1_100_000_000L, translate(1.02, 0, 0),
                AbsolutePoseService.diagonal(0.01), AbsolutePoseService.CLOUD, 0));
        AbsolutePoseService.Snapshot snap = s.latest();
        assertTrue((snap.sourceMask() & AbsolutePoseService.VISUAL) != 0);
        assertTrue((snap.sourceMask() & AbsolutePoseService.CLOUD) != 0);
        assertTrue(snap.mapFromCamera()[12] > 1.0 && snap.mapFromCamera()[12] < 1.02);
        // 融合后方差应小于单源方差
        assertTrue(snap.covariance6x6()[0] < 0.01);
    }

    @Test
    public void consecutiveConsistentOutliersTriggerAutoRecovery() {
        AbsolutePoseService s = new AbsolutePoseService();
        s.start();
        s.selectMap("room-recover", 1);
        s.submitArFrame(1_000_000_000L, translate(0, 0, 0));
        assertTrue(s.submitAbsoluteObservation(
                1_000_000_000L, translate(1.0, 0, 0),
                AbsolutePoseService.diagonal(0.01), AbsolutePoseService.VISUAL, 0));

        // 首次大幅跳变（+4 米）暂存为待确认离群观测
        s.submitArFrame(1_500_000_000L, translate(0, 0, 0));
        assertFalse(s.submitAbsoluteObservation(
                1_500_000_000L, translate(5.0, 0, 0),
                AbsolutePoseService.diagonal(0.01), AbsolutePoseService.VISUAL, 0));

        // 5 秒内第二次空间一致观测（5.05 米，与前次偏差 < 0.25m）触发自愈重锚定
        s.submitArFrame(2_000_000_000L, translate(0, 0, 0));
        assertTrue(s.submitAbsoluteObservation(
                2_000_000_000L, translate(5.05, 0, 0),
                AbsolutePoseService.diagonal(0.01), AbsolutePoseService.VISUAL, 0));
        assertEquals(5.05, s.latest().mapFromCamera()[12], 1e-3);
    }

    @Test
    public void adaptiveRefreshTriggersOnMotionOrTime() {
        AbsolutePoseService s = new AbsolutePoseService();
        s.start();
        s.selectMap("room-refresh", 1);
        Transform origin = new Transform(translate(0, 0, 0));

        // 尚未定位时必须触发视觉刷新
        assertTrue(s.needsVisualRefresh(1_000_000_000L, origin));

        s.submitArFrame(1_000_000_000L, origin.m);
        assertTrue(s.submitAbsoluteObservation(
                1_000_000_000L, translate(1.0, 0, 0),
                AbsolutePoseService.diagonal(0.01), AbsolutePoseService.VISUAL, 0));

        // 刚定位完成且小幅移动（0.1m，1 秒后）无需频繁推理
        assertFalse(s.needsVisualRefresh(2_000_000_000L, new Transform(translate(0.1, 0, 0))));

        // 位移超过 0.6m 触发刷新
        assertTrue(s.needsVisualRefresh(2_000_000_000L, new Transform(translate(0.7, 0, 0))));

        // 原地停留超过 4 秒触发稳态校验
        assertTrue(s.needsVisualRefresh(5_500_000_000L, origin));
    }

    @Test
    public void signalLevelReflectsLocalizationState() {
        AbsolutePoseService s = new AbsolutePoseService();
        assertEquals(AbsolutePoseService.SignalLevel.NONE, s.signalLevel());
        s.start();
        s.selectMap("room-sig", 1);
        assertEquals(AbsolutePoseService.SignalLevel.SEARCHING, s.signalLevel());

        s.submitArFrame(1_000_000_000L, translate(0, 0, 0));
        assertTrue(s.submitAbsoluteObservation(
                1_000_000_000L, translate(0, 0, 0),
                AbsolutePoseService.diagonal(0.01), AbsolutePoseService.VISUAL, 0));
        assertEquals(AbsolutePoseService.SignalLevel.EXCELLENT, s.signalLevel());
    }

    @Test
    public void atInterpolatesHistorySnapshots() {
        AbsolutePoseService s = new AbsolutePoseService();
        s.start();
        s.selectMap("room-d", 1);
        s.setWorldReference(translate(0, 0, 0), AbsolutePoseService.VISUAL);
        s.submitArFrame(2_000_000_000L, translate(0, 0, 0));
        s.submitArFrame(2_200_000_000L, translate(4, 0, 0));

        AbsolutePoseService.Snapshot mid = s.at(2_100_000_000L);
        assertNotNull(mid);
        assertEquals(2.0, mid.mapFromCamera()[12], 1e-3);
    }

    @Test
    public void transformProjectRespectsArCoreForwardNegativeZ() {
        Transform cam = Transform.identity(); // ARCore 相机在原点，朝向 -Z
        // 正前方 2 米的点应成功投影到主点 (320, 240)
        float[] front = Transform.project(cam, new double[]{0, 0, -2.0}, 500, 500, 320, 240);
        assertNotNull(front);
        assertEquals(320f, front[0], 1e-3f);
        assertEquals(240f, front[1], 1e-3f);

        // 相机右上方 (+0.5, +0.5, -2.0)：图像 Y 轴向下，故像素应为 (320+125, 240-125)
        float[] upRight = Transform.project(cam, new double[]{0.5, 0.5, -2.0}, 500, 500, 320, 240);
        assertNotNull(upRight);
        assertEquals(445f, upRight[0], 1e-3f);
        assertEquals(115f, upRight[1], 1e-3f);

        // 相机后方 (+Z) 的点必须返回 null
        assertNull(Transform.project(cam, new double[]{0, 0, 2.0}, 500, 500, 320, 240));

        // 导航方位角：正右方 (2, 0, 0) 应为 +90 度
        double[] bearing = Transform.cameraBearingRadians(cam, new double[]{2.0, 0, 0});
        assertEquals(90.0, Math.toDegrees(bearing[0]), 1e-3);
    }

    @Test
    public void transformFastAlgebraMatchesReference() {
        Transform a = Transform.from(new float[]{0.4f, -0.7f, 1.2f}, new float[]{0.1f, 0.2f, -0.15f, 0.96f});
        Transform b = Transform.from(new float[]{-0.3f, 0.5f, 0.8f}, new float[]{-0.2f, 0.1f, 0.3f, 0.92f});

        Transform invTimesRef = a.inverse().times(b);
        Transform invTimesFast = a.inverseTimes(b);
        Transform timesInvRef = a.times(b.inverse());
        Transform timesInvFast = a.timesInverse(b);
        for (int i = 0; i < 16; i++) {
            assertEquals(invTimesRef.m[i], invTimesFast.m[i], 1e-12);
            assertEquals(timesInvRef.m[i], timesInvFast.m[i], 1e-12);
        }

        double deg = a.rotationDegrees(b);
        assertTrue(a.isRotationLessThanDegrees(b, deg + 0.5));
        assertFalse(a.isRotationLessThanDegrees(b, Math.max(0.0, deg - 0.5)));

        float[] proj = new float[]{1.5f, 0, 0, 0, 0, 2.0f, 0, 0, 0, 0, -1.01f, -1f, 0, 0, -0.1f, 0};
        double[] pt = new double[]{0.6, -0.4, -2.2};
        float[] refScreen = Transform.projectToScreen(a, pt, proj, 1080, 2400);
        float[] fastScreen = new float[2];
        assertTrue(Transform.projectToScreen(a.m, pt[0], pt[1], pt[2], proj, 1080, 2400, fastScreen));
        assertNotNull(refScreen);
        assertEquals(refScreen[0], fastScreen[0], 1e-5f);
        assertEquals(refScreen[1], fastScreen[1], 1e-5f);
    }

    @Test
    public void ringBufferWrapAroundPreservesHistoryAndInterpolation() {
        AbsolutePoseService s = new AbsolutePoseService();
        s.start();
        s.selectMap("room-ring", 1);
        s.setWorldReference(translate(0, 0, 0), AbsolutePoseService.VISUAL);

        long base = 1_000_000_000L;
        for (int i = 0; i < 2500; i++) {
            s.submitArFrame(base + i * 10_000_000L, translate(i * 0.01, 0, 0));
        }
        // 最新帧为 i=2499 -> x = 24.99
        assertEquals(24.99, s.latest().mapFromCamera()[12], 1e-4);
        // 历史窗口保留最后 600 帧（i=1900..2499），查询 i=2200.5 应精确插值到 22.005
        AbsolutePoseService.Snapshot mid = s.at(base + 2200 * 10_000_000L + 5_000_000L);
        assertNotNull(mid);
        assertEquals(22.005, mid.mapFromCamera()[12], 1e-4);
    }
}
