package com.arfind.lab.core;

import com.arfind.lab.vision.AbsolutePoseProvider;
import com.arfind.lab.vision.Localizer;
import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public final class LocalizerCosineRankTest {

    @Test
    public void testKeyframePrecompute() {
        float[][] desc = new float[2][256];
        desc[0][0] = 1.0f;
        desc[1][0] = 1.0f;
        Features f = new Features(640, 480, new float[][]{{100, 100}, {200, 200}}, desc);
        Transform pose = Transform.identity();
        MapData.Keyframe kf = new MapData.Keyframe(f, pose, 500, 500, 320, 240, 1000);

        assertNotNull(kf.meanDescriptor);
        assertEquals(256, kf.meanDescriptor.length);
        assertEquals(1.0f, kf.meanDescriptor[0], 1e-6);

        // 验证光轴方向: Transform.identity() 的第 3 列应为 [0, 0, 1]
        assertNotNull(kf.direction);
        assertEquals(0.0f, kf.direction[0], 1e-6);
        assertEquals(0.0f, kf.direction[1], 1e-6);
        assertEquals(1.0f, kf.direction[2], 1e-6);
    }

    @Test
    public void testCosineRankingWithoutPrior() {
        Localizer localizer = new Localizer(null);
        MapData map = new MapData();

        // 关键帧 1：描述子主要在 index 0
        float[][] desc1 = new float[1][256];
        desc1[0][0] = 1.0f;
        MapData.Keyframe kf1 = new MapData.Keyframe(
            new Features(640, 480, new float[][]{{100, 100}}, desc1),
            Transform.identity(), 500, 500, 320, 240, 1
        );

        // 关键帧 2：描述子主要在 index 10
        float[][] desc2 = new float[1][256];
        desc2[0][10] = 1.0f;
        MapData.Keyframe kf2 = new MapData.Keyframe(
            new Features(640, 480, new float[][]{{100, 100}}, desc2),
            Transform.identity(), 500, 500, 320, 240, 2
        );

        map.frames.add(kf1);
        map.frames.add(kf2);

        // 查询帧：描述子在 index 0
        float[][] queryDesc = new float[1][256];
        queryDesc[0][0] = 1.0f;
        Features query = new Features(640, 480, new float[][]{{100, 100}}, queryDesc);

        List<MapData.Keyframe> ranked = localizer.rank(map, query, null, () -> false);
        assertEquals(2, ranked.size());
        assertEquals(kf1, ranked.get(0));
        assertEquals(kf2, ranked.get(1));
    }

    @Test
    public void testCosineRankingWithSpatialPrior() {
        Localizer localizer = new Localizer(null);
        MapData map = new MapData();

        // 关键帧 1：描述子相似度中等 (0.7)，但在先验位置附近 (0.1m)
        float[][] desc1 = new float[1][256];
        desc1[0][0] = 0.7f; desc1[0][1] = 0.714f;
        Transform poseNear = new Transform(new double[]{
            1,0,0,0, 0,1,0,0, 0,0,1,0, 0.1,0,0, 1
        });
        MapData.Keyframe kfNear = new MapData.Keyframe(
            new Features(640, 480, new float[][]{{100, 100}}, desc1),
            poseNear, 500, 500, 320, 240, 1
        );

        // 关键帧 2：描述子相似度极高 (1.0)，但空间距离很远 (10m)
        float[][] desc2 = new float[1][256];
        desc2[0][0] = 1.0f;
        Transform poseFar = new Transform(new double[]{
            1,0,0,0, 0,1,0,0, 0,0,1,0, 10.0,0,0, 1
        });
        MapData.Keyframe kfFar = new MapData.Keyframe(
            new Features(640, 480, new float[][]{{100, 100}}, desc2),
            poseFar, 500, 500, 320, 240, 2
        );

        map.frames.add(kfFar);
        map.frames.add(kfNear);

        // 先验位于 (0, 0, 0)
        double[] cov = new double[36]; for(int i=0;i<6;i++) cov[i*6+i]=0.01;
        AbsolutePoseProvider.Snapshot prior = new AbsolutePoseProvider.Snapshot(
            1000, Transform.identity(), cov, 1, 1.0, 1, 0.0, "absolute"
        );

        float[][] queryDesc = new float[1][256];
        queryDesc[0][0] = 1.0f;
        Features query = new Features(640, 480, new float[][]{{100, 100}}, queryDesc);

        List<MapData.Keyframe> ranked = localizer.rank(map, query, prior, () -> false);
        assertEquals(2, ranked.size());
        // 空间加权后，kfNear 应当排在 kfFar 前面
        assertEquals(kfNear, ranked.get(0));
    }
}
