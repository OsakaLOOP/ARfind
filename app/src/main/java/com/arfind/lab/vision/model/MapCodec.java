package com.arfind.lab.vision.model;

import com.arfind.lab.spatial.Transform;
import java.io.*;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * 空间视觉地图编解码器：
 * - v2（默认写入）：16-bit 描述子定点量化（精度误差 < 3e-5）+ Deflate 快速压缩 + CRC32 完整性校验，体积缩减 55–65%；
 * - v1（向下兼容读取）：完整兼容旧版未压缩二进制地图文件。
 */
public final class MapCodec {
    private static final int MAGIC = 0x41524631;
    private static final int VERSION_V1 = 1;
    private static final int VERSION_V2 = 2;
    private static final float QUANT_SCALE = 32767.0f;
    public static final int MAX_KEYFRAMES = 80;

    private MapCodec() {}

    /** 默认以紧凑校验格式（v2）写出地图。 */
    public static void write(MapData map, OutputStream stream) throws IOException {
        if (map.frames.size() > MAX_KEYFRAMES) {
            throw new IOException("地图关键帧数量超过上限：" + MAX_KEYFRAMES);
        }
        ByteArrayOutputStream rawBuf = new ByteArrayOutputStream(Math.max(4096, map.frames.size() * 64 * 1024));
        try (DataOutputStream payload = new DataOutputStream(rawBuf)) {
            writeHeader(map, payload);
            for (MapData.Keyframe f : map.frames) {
                writeKeyframeHeader(f, payload);
                for (int i = 0; i < f.features.keypoints.length; i++) {
                    payload.writeFloat(f.features.keypoints[i][0]);
                    payload.writeFloat(f.features.keypoints[i][1]);
                    float[] desc = f.features.descriptors[i];
                    if (desc.length != 256) throw new IOException("描述子维数不符");
                    for (int d = 0; d < 256; d++) {
                        float clamped = Math.max(-1.0f, Math.min(1.0f, desc[d]));
                        payload.writeShort(Math.round(clamped * QUANT_SCALE));
                    }
                    payload.writeBoolean(f.points[i] != null);
                    if (f.points[i] != null) {
                        for (double v : f.points[i]) payload.writeDouble(v);
                    }
                }
            }
        }
        byte[] rawBytes = rawBuf.toByteArray();
        CRC32 crc = new CRC32();
        crc.update(rawBytes);

        ByteArrayOutputStream compBuf = new ByteArrayOutputStream(rawBytes.length / 2);
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try (DeflaterOutputStream defOut = new DeflaterOutputStream(compBuf, deflater)) {
            defOut.write(rawBytes);
        } finally {
            deflater.end();
        }
        byte[] compressed = compBuf.toByteArray();

        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
        out.writeInt(MAGIC);
        out.writeInt(VERSION_V2);
        out.writeLong(crc.getValue());
        out.writeInt(compressed.length);
        out.write(compressed);
        out.flush();
    }

    /** 以旧版 v1 未压缩格式写出（仅供兼容测试使用）。 */
    public static void writeV1(MapData map, OutputStream stream) throws IOException {
        if (map.frames.size() > MAX_KEYFRAMES) {
            throw new IOException("地图关键帧数量超过上限：" + MAX_KEYFRAMES);
        }
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
        out.writeInt(MAGIC);
        out.writeInt(VERSION_V1);
        writeHeader(map, out);
        for (MapData.Keyframe f : map.frames) {
            writeKeyframeHeader(f, out);
            for (int i = 0; i < f.features.keypoints.length; i++) {
                out.writeFloat(f.features.keypoints[i][0]);
                out.writeFloat(f.features.keypoints[i][1]);
                if (f.features.descriptors[i].length != 256) throw new IOException("描述子维数不符");
                for (float v : f.features.descriptors[i]) out.writeFloat(v);
                out.writeBoolean(f.points[i] != null);
                if (f.points[i] != null) for (double v : f.points[i]) out.writeDouble(v);
            }
        }
        out.flush();
    }

    public static MapData read(InputStream stream) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(stream));
        if (in.readInt() != MAGIC) throw new IOException("地图格式不支持");
        int version = in.readInt();
        if (version == VERSION_V1) {
            return readBody(in, false);
        }
        if (version == VERSION_V2) {
            long expectedCrc = in.readLong();
            int compLen = bounded(in.readInt(), 1, 64 * 1024 * 1024);
            byte[] compressed = new byte[compLen];
            in.readFully(compressed);
            if (in.read() != -1) throw new IOException("地图存在额外数据");

            byte[] rawBytes;
            try (InflaterInputStream inf = new InflaterInputStream(new ByteArrayInputStream(compressed));
                 ByteArrayOutputStream rawOut = new ByteArrayOutputStream(compLen * 2)) {
                byte[] chunk = new byte[16384];
                int n;
                while ((n = inf.read(chunk)) >= 0) {
                    rawOut.write(chunk, 0, n);
                }
                rawBytes = rawOut.toByteArray();
            } catch (Exception e) {
                throw new IOException("地图解压失败，文件可能已损坏", e);
            }

            CRC32 crc = new CRC32();
            crc.update(rawBytes);
            if (crc.getValue() != expectedCrc) {
                throw new IOException("地图文件完整性校验失败");
            }
            return readBody(new DataInputStream(new ByteArrayInputStream(rawBytes)), true);
        }
        throw new IOException("地图版本不支持：" + version);
    }

    private static void writeHeader(MapData map, DataOutputStream out) throws IOException {
        out.writeUTF(map.id);
        out.writeUTF(map.sessionId == null ? "" : map.sessionId);
        out.writeLong(map.createdWallMs);
        out.writeUTF(map.cloudAnchorId == null ? "" : map.cloudAnchorId);
        out.writeInt(map.frames.size());
    }

    private static void writeKeyframeHeader(MapData.Keyframe f, DataOutputStream out) throws IOException {
        out.writeInt(f.features.width);
        out.writeInt(f.features.height);
        out.writeLong(f.timestampNs);
        for (double v : f.mapFromCamera.m) out.writeDouble(v);
        out.writeDouble(f.fx);
        out.writeDouble(f.fy);
        out.writeDouble(f.cx);
        out.writeDouble(f.cy);
        out.writeInt(f.features.keypoints.length);
    }

    private static MapData readBody(DataInputStream in, boolean quantizedDesc) throws IOException {
        MapData map = new MapData();
        map.id = in.readUTF();
        map.sessionId = in.readUTF();
        map.createdWallMs = in.readLong();
        map.cloudAnchorId = in.readUTF();
        int count = bounded(in.readInt(), 0, MAX_KEYFRAMES);
        for (int j = 0; j < count; j++) {
            int w = bounded(in.readInt(), 8, 4096), h = bounded(in.readInt(), 8, 4096);
            long ts = in.readLong();
            double[] matrix = new double[16];
            for (int i = 0; i < 16; i++) matrix[i] = finite(in.readDouble());
            double fx = finite(in.readDouble()), fy = finite(in.readDouble()),
                    cx = finite(in.readDouble()), cy = finite(in.readDouble());
            if (fx <= 0 || fy <= 0) throw new IOException("相机焦距无效");
            int n = bounded(in.readInt(), 0, 512);
            float[][] keys = new float[n][2], desc = new float[n][256];
            double[][] points = new double[n][];
            for (int i = 0; i < n; i++) {
                keys[i][0] = (float) finite(in.readFloat());
                keys[i][1] = (float) finite(in.readFloat());
                if (quantizedDesc) {
                    for (int d = 0; d < 256; d++) desc[i][d] = in.readShort() / QUANT_SCALE;
                } else {
                    for (int d = 0; d < 256; d++) desc[i][d] = (float) finite(in.readFloat());
                }
                if (in.readBoolean()) {
                    points[i] = new double[]{finite(in.readDouble()), finite(in.readDouble()), finite(in.readDouble())};
                }
            }
            MapData.Keyframe frame = new MapData.Keyframe(new Features(w, h, keys, desc), new Transform(matrix), fx, fy, cx, cy, ts);
            System.arraycopy(points, 0, frame.points, 0, n);
            map.frames.add(frame);
        }
        if (in.read() != -1) throw new IOException("地图存在额外数据");
        map.precomputeAll();
        return map;
    }

    private static int bounded(int v, int min, int max) throws IOException {
        if (v < min || v > max) throw new IOException("地图维度超出范围");
        return v;
    }

    private static double finite(double v) throws IOException {
        if (!Double.isFinite(v)) throw new IOException("地图包含非有限值");
        return v;
    }
}
