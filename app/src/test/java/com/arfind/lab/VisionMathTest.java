package com.arfind.lab;

import com.arfind.lab.spatial.AbsolutePoseService;
import com.arfind.lab.spatial.Transform;
import com.arfind.lab.vision.SE3Fusion;
import com.arfind.lab.vision.model.Features;
import com.arfind.lab.vision.model.MapCodec;
import com.arfind.lab.vision.model.MapData;
import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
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
}
