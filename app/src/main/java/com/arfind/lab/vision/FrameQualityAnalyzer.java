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
        int endX = width - marginX;
        int endY = height - marginY;

        int lumaSum = 0;
        int gradSum = 0;
        int samples = 0;

        int rowStep = step * width;
        int row = marginY * width;
        for (int y = marginY; y < endY; y += step, row += rowStep) {
            int rowUp = row - width;
            int rowDown = row + width;
            for (int x = marginX; x < endX; x += step) {
                int idx = row + x;
                int c = gray[idx] & 0xFF;
                int l = gray[idx - 1] & 0xFF;
                int r = gray[idx + 1] & 0xFF;
                int u = gray[rowUp + x] & 0xFF;
                int d = gray[rowDown + x] & 0xFF;
                lumaSum += c;
                int gx = r - l;
                if (gx < 0) gx = -gx;
                int gy = d - u;
                if (gy < 0) gy = -gy;
                int lap = (c << 2) - l - r - u - d;
                if (lap < 0) lap = -lap;
                gradSum += gx + gy + lap;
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
