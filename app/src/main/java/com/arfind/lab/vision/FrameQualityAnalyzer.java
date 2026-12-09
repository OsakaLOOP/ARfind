package com.arfind.lab.vision;

import com.arfind.lab.vision.model.Observation;

/**
 * 轻量级单帧图像质量门控：在触发 SuperPoint/LightGlue 之前以亚毫秒开销过滤过暗、过曝与运动模糊帧，
 * 既避免无效算力消耗与卡顿，也防止低质量关键帧污染空间记忆。
 */
public final class FrameQualityAnalyzer {
    public enum Issue {
        OK,
        TOO_DARK,
        TOO_BRIGHT,
        MOTION_BLUR
    }

    public record Assessment(boolean usable, double meanLuma, double sharpness, Issue issue, String userHint) {}

    private static final double MIN_LUMA = 24.0;
    private static final double MAX_LUMA = 238.0;
    private static final double MIN_SHARPNESS = 12.0;

    private FrameQualityAnalyzer() {}

    public static Assessment assess(Observation observation) {
        if (observation == null || observation.gray == null
                || observation.width < 16 || observation.height < 16
                || observation.gray.length < observation.width * observation.height) {
            return new Assessment(false, 0.0, 0.0, Issue.MOTION_BLUR, "正在等待清晰画面…");
        }
        return assess(observation.gray, observation.width, observation.height);
    }

    public static Assessment assess(byte[] gray, int width, int height) {
        int marginX = Math.max(2, width / 10);
        int marginY = Math.max(2, height / 10);
        int step = Math.max(2, Math.min(width, height) / 80);

        long lumaSum = 0;
        long gradSum = 0;
        int samples = 0;

        for (int y = marginY; y < height - marginY; y += step) {
            int row = y * width;
            int rowUp = (y - 1) * width;
            int rowDown = (y + 1) * width;
            for (int x = marginX; x < width - marginX; x += step) {
                int c = gray[row + x] & 0xFF;
                int l = gray[row + x - 1] & 0xFF;
                int r = gray[row + x + 1] & 0xFF;
                int u = gray[rowUp + x] & 0xFF;
                int d = gray[rowDown + x] & 0xFF;
                lumaSum += c;
                // 中心差分梯度强度 + 拉普拉斯响应混合，对运动模糊和纯白墙均敏感
                int gx = Math.abs(r - l);
                int gy = Math.abs(d - u);
                int lap = Math.abs(4 * c - l - r - u - d);
                gradSum += (gx + gy + lap);
                samples++;
            }
        }

        if (samples == 0) {
            return new Assessment(false, 0.0, 0.0, Issue.MOTION_BLUR, "正在等待清晰画面…");
        }

        double meanLuma = (double) lumaSum / samples;
        double sharpness = (double) gradSum / (samples * 3.0);

        if (meanLuma < MIN_LUMA) {
            return new Assessment(false, meanLuma, sharpness, Issue.TOO_DARK, "光线偏暗，建议靠近光源或开灯");
        }
        if (meanLuma > MAX_LUMA) {
            return new Assessment(false, meanLuma, sharpness, Issue.TOO_BRIGHT, "画面过亮，请稍微避开强光");
        }
        if (sharpness < MIN_SHARPNESS) {
            return new Assessment(false, meanLuma, sharpness, Issue.MOTION_BLUR, "移动稍快，请放慢速度保持画面清晰");
        }
        return new Assessment(true, meanLuma, sharpness, Issue.OK, "");
    }
}
