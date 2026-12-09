package com.arfind.lab.vision.model;

import com.arfind.lab.spatial.Transform;
import java.io.*;

public final class MapCodec {
    private static final int MAGIC = 0x41524631;
    public static final int MAX_KEYFRAMES = 80;

    private MapCodec() {}

    public static void write(MapData map, OutputStream stream) throws IOException {
        if (map.frames.size() > MAX_KEYFRAMES) {
            throw new IOException("地图关键帧数量超过上限：" + MAX_KEYFRAMES);
        }
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
        out.writeInt(MAGIC);
        out.writeInt(1);
        out.writeUTF(map.id);
        out.writeUTF(map.sessionId);
        out.writeLong(map.createdWallMs);
        out.writeUTF(map.cloudAnchorId == null ? "" : map.cloudAnchorId);
        out.writeInt(map.frames.size());
        for (MapData.Keyframe f : map.frames) {
            out.writeInt(f.features.width);
            out.writeInt(f.features.height);
            out.writeLong(f.timestampNs);
            for (double v : f.mapFromCamera.m) out.writeDouble(v);
            out.writeDouble(f.fx);
            out.writeDouble(f.fy);
            out.writeDouble(f.cx);
            out.writeDouble(f.cy);
            out.writeInt(f.features.keypoints.length);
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
        if (in.readInt() != MAGIC || in.readInt() != 1) throw new IOException("地图格式或版本不支持");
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
                for (int d = 0; d < 256; d++) desc[i][d] = (float) finite(in.readFloat());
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
