package com.arfind.lab;

import com.arfind.lab.spatial.AbsolutePoseService;
import com.arfind.lab.spatial.Transform;
import com.arfind.lab.vision.FrameQualityAnalyzer;
import com.arfind.lab.vision.SE3Fusion;
import com.arfind.lab.vision.model.Features;
import com.arfind.lab.vision.model.MapCodec;
import com.arfind.lab.vision.model.MapData;
import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public final class VisionMathTest {
    @Test
    public void se3LogExpRoundTrip() {
        Transform pose = Transform.from(
                new float[]{0.42f, -0.18f, 1.35f},
                new float[]{0.1f, 0.25f, -0.15f, 0.95f});
        double[] xi = SE3Fusion.log(pose);
        Transform recovered = SE3Fusion.exp(xi);
        assertEquals(0.0, pose.distance(recovered), 1e-6);
        assertEquals(0.0, pose.rotationDegrees(recovered), 1e-5);
    }

    @Test
    public void se3FuseMergesConsistentAndRejectsOutlier() {
        Transform base = Transform.from(new float[]{1.0f, 0.0f, 0.0f}, new float[]{0, 0, 0, 1});
        Transform near = Transform.from(new float[]{1.04f, 0.0f, 0.0f}, new float[]{0, 0, 0, 1});
        Transform outlier = Transform.from(new float[]{3.5f, 0.0f, 0.0f}, new float[]{0, 0, 0, 1});
        double[] cov = AbsolutePoseService.diagonal(0.01);

        SE3Fusion.FusionResult res = SE3Fusion.fuse(List.of(
                new SE3Fusion.CandidatePose(base, cov, 40),
                new SE3Fusion.CandidatePose(near, cov, 35),
                new SE3Fusion.CandidatePose(outlier, cov, 20)
        ), 9.49);

        assertNotNull(res);
        assertEquals(2, res.contributingCount());
        assertEquals(1.02, res.pose().m[12], 1e-3);
    }

    @Test
    public void mapCodecSupportsUpTo80KeyframesRoundTrip() throws Exception {
        MapData map = new MapData();
        map.id = "map-65";
        map.createdWallMs = 123456789L;
        map.cloudAnchorId = "ua-test-123";
        for (int i = 0; i < 65; i++) {
            float[][] kpts = new float[][]{{10f + i, 20f}};
            float[][] desc = new float[][]{new float[256]};
            desc[0][0] = 1.0f;
            Transform t = Transform.from(new float[]{i * 0.1f, 0, 0}, new float[]{0, 0, 0, 1});
            MapData.Keyframe kf = new MapData.Keyframe(new Features(640, 480, kpts, desc), t, 500, 500, 320, 240, i * 1000L);
            kf.points[0] = new double[]{i * 0.1, 0.2, -1.5};
            map.frames.add(kf);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MapCodec.write(map, out);
        MapData loaded = MapCodec.read(new ByteArrayInputStream(out.toByteArray()));
        assertEquals("map-65", loaded.id);
        assertEquals("ua-test-123", loaded.cloudAnchorId);
        assertEquals(65, loaded.frames.size());
        assertEquals(65, loaded.pointCount());
    }

    @Test
    public void mapCodecV2CompressesAndPreservesDescriptorPrecision() throws Exception {
        MapData map = new MapData();
        map.id = "map-v2";
        map.createdWallMs = 987654321L;
        float[][] kpts = new float[64][2];
        float[][] desc = new float[64][256];
        for (int i = 0; i < 64; i++) {
            kpts[i][0] = i * 4.5f;
            kpts[i][1] = i * 3.0f;
            for (int d = 0; d < 256; d++) {
                desc[i][d] = (float) Math.sin((i + 1) * (d + 1) * 0.03) * 0.8f;
            }
        }
        MapData.Keyframe kf = new MapData.Keyframe(
                new Features(640, 480, kpts, desc), Transform.identity(), 500, 500, 320, 240, 1000L);
        kf.points[0] = new double[]{0.3, -0.2, -1.8};
        map.frames.add(kf);

        ByteArrayOutputStream v1Out = new ByteArrayOutputStream();
        MapCodec.writeV1(map, v1Out);
        ByteArrayOutputStream v2Out = new ByteArrayOutputStream();
        MapCodec.write(map, v2Out);

        // v2 量化 + Deflate 压缩后体积应显著小于 v1
        assertTrue("v2 should be smaller than v1", v2Out.size() < v1Out.size() * 0.65);

        MapData loaded = MapCodec.read(new ByteArrayInputStream(v2Out.toByteArray()));
        assertEquals(64, loaded.frames.get(0).features.keypoints.length);
        for (int d = 0; d < 256; d++) {
            assertEquals(desc[0][d], loaded.frames.get(0).features.descriptors[0][d], 1e-4f);
        }
    }

    @Test(expected = IOException.class)
    public void mapCodecV2DetectsCorruptedPayload() throws Exception {
        MapData map = new MapData();
        map.id = "map-crc";
        float[][] kpts = new float[][]{{12f, 34f}};
        float[][] desc = new float[][]{new float[256]};
        desc[0][5] = 0.5f;
        map.frames.add(new MapData.Keyframe(
                new Features(640, 480, kpts, desc), Transform.identity(), 500, 500, 320, 240, 1L));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MapCodec.write(map, out);
        byte[] corrupted = out.toByteArray();
        corrupted[corrupted.length - 1] ^= 0x55;
        MapCodec.read(new ByteArrayInputStream(corrupted));
    }

    @Test
    public void mapCodecReadsLegacyV1Format() throws Exception {
        MapData map = new MapData();
        map.id = "legacy-v1";
        float[][] kpts = new float[][]{{15f, 25f}};
        float[][] desc = new float[][]{new float[256]};
        desc[0][10] = 0.75f;
        map.frames.add(new MapData.Keyframe(
                new Features(640, 480, kpts, desc), Transform.identity(), 500, 500, 320, 240, 42L));

        ByteArrayOutputStream v1Out = new ByteArrayOutputStream();
        MapCodec.writeV1(map, v1Out);
        MapData loaded = MapCodec.read(new ByteArrayInputStream(v1Out.toByteArray()));
        assertEquals("legacy-v1", loaded.id);
        assertEquals(0.75f, loaded.frames.get(0).features.descriptors[0][10], 1e-6f);
    }

    @Test
    public void frameQualityAnalyzerRejectsDarkOverexposedAndBlurryFrames() {
        int w = 160, h = 120;
        byte[] dark = new byte[w * h];
        Arrays.fill(dark, (byte) 10);
        FrameQualityAnalyzer.Assessment darkRes = FrameQualityAnalyzer.assess(dark, w, h);
        assertFalse(darkRes.usable());
        assertEquals(FrameQualityAnalyzer.Issue.TOO_DARK, darkRes.issue());

        byte[] bright = new byte[w * h];
        Arrays.fill(bright, (byte) 250);
        FrameQualityAnalyzer.Assessment brightRes = FrameQualityAnalyzer.assess(bright, w, h);
        assertFalse(brightRes.usable());
        assertEquals(FrameQualityAnalyzer.Issue.TOO_BRIGHT, brightRes.issue());

        byte[] flat = new byte[w * h];
        Arrays.fill(flat, (byte) 120);
        FrameQualityAnalyzer.Assessment blurRes = FrameQualityAnalyzer.assess(flat, w, h);
        assertFalse(blurRes.usable());
        assertEquals(FrameQualityAnalyzer.Issue.MOTION_BLUR, blurRes.issue());

        // 高纹理棋盘格应判定为清晰可用
        byte[] sharp = new byte[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                sharp[y * w + x] = (byte) (((x + y) & 1) == 0 ? 60 : 190);
            }
        }
        FrameQualityAnalyzer.Assessment okRes = FrameQualityAnalyzer.assess(sharp, w, h);
        assertTrue(okRes.usable());
        assertEquals(FrameQualityAnalyzer.Issue.OK, okRes.issue());
    }

    @Test(expected = IOException.class)
    public void mapCodecRejectsMoreThanMaxKeyframes() throws Exception {
        MapData map = new MapData();
        for (int i = 0; i < MapCodec.MAX_KEYFRAMES + 1; i++) {
            map.frames.add(new MapData.Keyframe(
                    new Features(640, 480, new float[0][2], new float[0][256]),
                    Transform.identity(), 500, 500, 320, 240, i));
        }
        MapCodec.write(map, new ByteArrayOutputStream());
    }

    @Test
    public void se3Invert6x6HandlesBothDiagonalAndDenseMatrices() {
        double[] diag = AbsolutePoseService.diagonal(0.025);
        double[] invDiag = SE3Fusion.invert6x6(diag);
        assertEquals(40.0, invDiag[0], 1e-9);
        assertEquals(40.0, invDiag[35], 1e-9);

        double[] dense = AbsolutePoseService.diagonal(0.2);
        dense[1] = dense[6] = 0.03;
        dense[8] = dense[13] = -0.02;
        dense[22] = dense[27] = 0.015;
        double[] invDense = SE3Fusion.invert6x6(dense);
        for (int r = 0; r < 6; r++) {
            for (int c = 0; c < 6; c++) {
                double sum = 0.0;
                for (int k = 0; k < 6; k++) sum += dense[r * 6 + k] * invDense[k * 6 + c];
                assertEquals(r == c ? 1.0 : 0.0, sum, 1e-10);
            }
        }
    }

    @Test
    public void se3FuseWorksWithDenseCovarianceFallback() {
        Transform base = Transform.from(new float[]{1.0f, 0.2f, -0.3f}, new float[]{0.02f, 0.05f, -0.01f, 0.998f});
        Transform near = Transform.from(new float[]{1.04f, 0.21f, -0.29f}, new float[]{0.022f, 0.048f, -0.011f, 0.998f});
        double[] cov = AbsolutePoseService.diagonal(0.02);
        cov[1] = cov[6] = 0.002;
        SE3Fusion.FusionResult res = SE3Fusion.fuse(List.of(
                new SE3Fusion.CandidatePose(base, cov, 40),
                new SE3Fusion.CandidatePose(near, cov, 35)
        ), 9.49);
        assertNotNull(res);
        assertEquals(2, res.contributingCount());
        assertEquals(1.02, res.pose().m[12], 5e-3);
        assertTrue(res.covariance6x6()[0] < cov[0]);
    }

    @Test
    public void keyframePrecomputePointsUpdatesCountWithoutRecomputingDescriptor() {
        float[][] kpts = new float[][]{{10f, 20f}, {30f, 40f}};
        float[][] desc = new float[2][256];
        desc[0][0] = 1.0f;
        desc[1][1] = 1.0f;
        MapData.Keyframe kf = new MapData.Keyframe(
                new Features(640, 480, kpts, desc), Transform.identity(), 500, 500, 320, 240, 1L);
        float[] firstMean = kf.meanDescriptor;
        assertEquals(0, kf.validPointCount);
        kf.points[0] = new double[]{0.5, -0.2, -1.5};
        kf.precomputePoints();
        assertEquals(1, kf.validPointCount);
        assertSame("precomputePoints should not reallocate meanDescriptor", firstMean, kf.meanDescriptor);
    }
}
