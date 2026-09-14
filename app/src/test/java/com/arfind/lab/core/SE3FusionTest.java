package com.arfind.lab.core;

import com.arfind.lab.vision.SE3Fusion;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public final class SE3FusionTest {

    @Test
    public void testLogExpIdentity() {
        Transform id = Transform.identity();
        double[] xi = SE3Fusion.log(id);
        for (double v : xi) {
            assertEquals(0.0, v, 1e-9);
        }
        Transform recovered = SE3Fusion.exp(xi);
        for (int i = 0; i < 16; i++) {
            assertEquals(id.m[i], recovered.m[i], 1e-9);
        }
    }

    @Test
    public void testLogExpTranslation() {
        Transform t = new Transform(new double[]{
            1, 0, 0, 0,
            0, 1, 0, 0,
            0, 0, 1, 0,
            1.5, -2.3, 0.8, 1
        });
        double[] xi = SE3Fusion.log(t);
        assertEquals(1.5, xi[0], 1e-7);
        assertEquals(-2.3, xi[1], 1e-7);
        assertEquals(0.8, xi[2], 1e-7);
        assertEquals(0.0, xi[3], 1e-7);
        assertEquals(0.0, xi[4], 1e-7);
        assertEquals(0.0, xi[5], 1e-7);

        Transform rec = SE3Fusion.exp(xi);
        assertEquals(0.0, t.distance(rec), 1e-7);
        assertEquals(0.0, t.rotationDegrees(rec), 1e-7);
    }

    @Test
    public void testLogExpGeneralRigid() {
        // 构造含平移和旋转的变换
        float[] trans = new float[]{0.3f, -0.5f, 1.2f};
        // 绕轴 [1, 1, 1] 旋转 30 度
        double angleRad = Math.toRadians(30.0);
        double s = Math.sin(angleRad / 2.0) / Math.sqrt(3.0);
        float[] q = new float[]{(float)s, (float)s, (float)s, (float)Math.cos(angleRad / 2.0)};
        Transform orig = Transform.from(trans, q);

        double[] xi = SE3Fusion.log(orig);
        Transform rec = SE3Fusion.exp(xi);

        assertEquals(0.0, orig.distance(rec), 1e-6);
        assertEquals(0.0, orig.rotationDegrees(rec), 1e-5);
    }

    @Test
    public void testInvert6x6() {
        // 测试对角阵求逆
        double[] diag = new double[36];
        double[] vals = new double[]{2.0, 4.0, 0.5, 10.0, 0.1, 5.0};
        for (int i = 0; i < 6; i++) diag[i * 6 + i] = vals[i];

        double[] inv = SE3Fusion.invert6x6(diag);
        for (int i = 0; i < 6; i++) {
            assertEquals(1.0 / vals[i], inv[i * 6 + i], 1e-9);
        }

        // 验证 M * inv(M) = I
        double[] m = diag;
        for (int r = 0; r < 6; r++) {
            for (int c = 0; c < 6; c++) {
                double sum = 0.0;
                for (int k = 0; k < 6; k++) sum += m[r * 6 + k] * inv[k * 6 + c];
                assertEquals(r == c ? 1.0 : 0.0, sum, 1e-7);
            }
        }
    }

    @Test
    public void testFuseSingleCandidate() {
        Transform t = Transform.identity();
        double[] cov = new double[36];
        for (int i = 0; i < 6; i++) cov[i * 6 + i] = 0.01;

        List<SE3Fusion.CandidatePose> cands = List.of(new SE3Fusion.CandidatePose(t, cov, 50));
        SE3Fusion.FusionResult res = SE3Fusion.fuse(cands, 9.49);

        assertNotNull(res);
        assertEquals(1, res.contributingCount());
        assertEquals(0.0, t.distance(res.pose()), 1e-9);
    }

    @Test
    public void testFuseMultipleConsistentCandidates() {
        Transform t0 = Transform.identity();
        Transform t1 = new Transform(new double[]{
            1, 0, 0, 0,
            0, 1, 0, 0,
            0, 0, 1, 0,
            0.02, 0.01, -0.01, 1
        });

        double[] cov0 = new double[36];
        double[] cov1 = new double[36];
        for (int i = 0; i < 6; i++) {
            cov0[i * 6 + i] = 0.04;
            cov1[i * 6 + i] = 0.04;
        }

        List<SE3Fusion.CandidatePose> cands = List.of(
            new SE3Fusion.CandidatePose(t0, cov0, 40),
            new SE3Fusion.CandidatePose(t1, cov1, 35)
        );

        SE3Fusion.FusionResult res = SE3Fusion.fuse(cands, 9.49);
        assertNotNull(res);
        assertEquals(2, res.contributingCount());

        // 两个相同权重的候选，融合平移应在二者中点 ~ (0.01, 0.005, -0.005)
        double dist0 = t0.distance(res.pose());
        double dist1 = t1.distance(res.pose());
        assertTrue(dist0 < 0.025);
        assertTrue(dist1 < 0.025);

        // 协方差应减半 ~ 0.02
        assertEquals(0.02, res.covariance6x6()[0], 1e-4);
    }

    @Test
    public void testFuseRejectsOutlier() {
        Transform t0 = Transform.identity();
        // 远距离离群候选 (0.5m)
        Transform tOutlier = new Transform(new double[]{
            1, 0, 0, 0,
            0, 1, 0, 0,
            0, 0, 1, 0,
            0.5, 0.5, 0.0, 1
        });

        double[] cov0 = new double[36];
        double[] covOut = new double[36];
        for (int i = 0; i < 6; i++) {
            cov0[i * 6 + i] = 0.01;
            covOut[i * 6 + i] = 0.01;
        }

        List<SE3Fusion.CandidatePose> cands = List.of(
            new SE3Fusion.CandidatePose(t0, cov0, 50),
            new SE3Fusion.CandidatePose(tOutlier, covOut, 30)
        );

        SE3Fusion.FusionResult res = SE3Fusion.fuse(cands, 9.49);
        assertNotNull(res);
        assertEquals(1, res.contributingCount());
        assertEquals(0.0, t0.distance(res.pose()), 1e-7);
    }
}
