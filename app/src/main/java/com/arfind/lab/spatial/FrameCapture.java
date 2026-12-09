package com.arfind.lab.spatial;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.Image;
import com.arfind.lab.vision.model.Observation;
import com.google.ar.core.CameraIntrinsics;
import com.google.ar.core.Frame;
import com.google.ar.core.Pose;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * 低延迟相机帧采集器：
 * - GL 线程上直接按目标分辨率（≤640px）行块步长降采样拷贝 Y 平面，彻底消除全分辨率逐字节读取与 OpenCV Mat 缩放开销（< 2ms）；
 * - 提供按需彩色实景缩略图捕获（仅在用户主动“记住这里”时触发），为寻物与列表浏览提供直观实景参考。
 */
public final class FrameCapture {
    private static final ThreadLocal<byte[]> ROW_SCRATCH = new ThreadLocal<>();

    private FrameCapture() {}

    public static Transform pose(Pose p) {
        return Transform.from(p.getTranslation(), p.getRotationQuaternion());
    }

    public static Observation copy(Frame frame) throws Exception {
        try (Image image = frame.acquireCameraImage()) {
            int w = image.getWidth(), h = image.getHeight();
            CameraIntrinsics intrinsics = frame.getCamera().getImageIntrinsics();
            float[] focal = intrinsics.getFocalLength(), center = intrinsics.getPrincipalPoint();
            int[] dimensions = intrinsics.getImageDimensions();
            if (dimensions[0] != w || dimensions[1] != h) {
                throw new IllegalStateException("相机图像与内参尺寸不一致");
            }
            if (Math.abs(image.getTimestamp() - frame.getTimestamp()) > 5_000_000L) {
                throw new IllegalStateException("相机图像与位姿时间戳不一致");
            }

            double scale = Math.min(1.0, 640.0 / Math.max(w, h));
            int width = Math.max(8, (int) Math.round(w * scale / 8.0) * 8);
            int height = Math.max(8, (int) Math.round(h * scale / 8.0) * 8);

            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer().duplicate();
            int base = buffer.position();
            int rowStride = plane.getRowStride();
            int pixelStride = plane.getPixelStride();

            byte[] resized = new byte[width * height];
            int[] xSrc = new int[width];
            for (int x = 0; x < width; x++) {
                xSrc[x] = Math.min(w - 1, (int) ((x + 0.5) * w / width));
            }

            if (pixelStride == 1) {
                byte[] rowBuf = ROW_SCRATCH.get();
                if (rowBuf == null || rowBuf.length < w) {
                    rowBuf = new byte[w];
                    ROW_SCRATCH.set(rowBuf);
                }
                for (int y = 0; y < height; y++) {
                    int sy = Math.min(h - 1, (int) ((y + 0.5) * h / height));
                    buffer.position(base + sy * rowStride);
                    buffer.get(rowBuf, 0, w);
                    int dstRow = y * width;
                    if (width == w) {
                        System.arraycopy(rowBuf, 0, resized, dstRow, width);
                    } else {
                        for (int x = 0; x < width; x++) {
                            resized[dstRow + x] = rowBuf[xSrc[x]];
                        }
                    }
                }
            } else {
                for (int y = 0; y < height; y++) {
                    int sy = Math.min(h - 1, (int) ((y + 0.5) * h / height));
                    int rowStart = base + sy * rowStride;
                    int dstRow = y * width;
                    for (int x = 0; x < width; x++) {
                        resized[dstRow + x] = buffer.get(rowStart + xSrc[x] * pixelStride);
                    }
                }
            }

            double sx = (double) width / w, sy = (double) height / h;
            return new Observation(frame.getTimestamp(), width, height, resized,
                    focal[0] * sx, focal[1] * sy,
                    (center[0] + 0.5) * sx - 0.5, (center[1] + 0.5) * sy - 0.5,
                    pose(frame.getCamera().getPose()));
        }
    }

    /**
     * 按需捕获当前相机画面的轻量彩色 JPEG 实景缩略图（用于地点封面与寻物参考）。
     * 仅在用户主动创建/更新地点时触发，不参与日常帧循环。
     */
    public static byte[] captureJpegThumbnail(Frame frame, int jpegQuality) {
        try (Image image = frame.acquireCameraImage()) {
            int w = image.getWidth();
            int h = image.getHeight();
            int step = (w >= 960 || h >= 960) ? 2 : 1;
            int outW = (w / step) & ~1;
            int outH = (h / step) & ~1;
            if (outW < 16 || outH < 16) return null;

            byte[] nv21 = yuv420ToDownsampledNv21(image, outW, outH, step);
            YuvImage yuv = new YuvImage(nv21, ImageFormat.NV21, outW, outH, null);
            ByteArrayOutputStream out = new ByteArrayOutputStream(24 * 1024);
            yuv.compressToJpeg(new Rect(0, 0, outW, outH), Math.max(40, Math.min(90, jpegQuality)), out);
            return out.toByteArray();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static byte[] yuv420ToDownsampledNv21(Image image, int outW, int outH, int step) {
        Image.Plane[] planes = image.getPlanes();
        ByteBuffer yBuf = planes[0].getBuffer().duplicate();
        ByteBuffer uBuf = planes[1].getBuffer().duplicate();
        ByteBuffer vBuf = planes[2].getBuffer().duplicate();

        int yBase = yBuf.position(), yRow = planes[0].getRowStride(), yPix = planes[0].getPixelStride();
        int uBase = uBuf.position(), uRow = planes[1].getRowStride(), uPix = planes[1].getPixelStride();
        int vBase = vBuf.position(), vRow = planes[2].getRowStride(), vPix = planes[2].getPixelStride();

        byte[] nv21 = new byte[outW * outH * 3 / 2];
        int dst = 0;
        for (int y = 0; y < outH; y++) {
            int sy = y * step;
            int rowOff = yBase + sy * yRow;
            for (int x = 0; x < outW; x++) {
                nv21[dst++] = yBuf.get(rowOff + x * step * yPix);
            }
        }
        int uvH = outH / 2;
        int uvW = outW / 2;
        for (int y = 0; y < uvH; y++) {
            int sy = y * step;
            int uOff = uBase + sy * uRow;
            int vOff = vBase + sy * vRow;
            for (int x = 0; x < uvW; x++) {
                int sx = x * step;
                nv21[dst++] = vBuf.get(vOff + sx * vPix);
                nv21[dst++] = uBuf.get(uOff + sx * uPix);
            }
        }
        return nv21;
    }
}
