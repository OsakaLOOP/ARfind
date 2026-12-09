package com.arfind.lab.data;

import android.content.Context;
import com.arfind.lab.domain.SpatialMap;
import com.arfind.lab.vision.model.MapData;
import java.io.*;
import java.util.*;

/**
 * 归档实验地图只读适配器：只读扫描与导入历史实验 map.bin，不修改任何实验目录文件。
 */
public final class ExperimentMapAdapter {
    public record ReadOnlyMapInfo(String displayName, File file, long sizeBytes) {}

    private final Context context;
    private final VisualMapStore store;

    public ExperimentMapAdapter(Context context, VisualMapStore store) {
        this.context = context.getApplicationContext();
        this.store = store;
    }

    /** 扫描应用私有目录与外部文件目录下历史实验只读地图文件（严格只读，不写入源目录）。 */
    public List<ReadOnlyMapInfo> discover() {
        List<ReadOnlyMapInfo> found = new ArrayList<>();
        List<File> roots = new ArrayList<>();
        roots.add(new File(context.getFilesDir(), "experiments"));
        File ext = context.getExternalFilesDir(null);
        if (ext != null) roots.add(new File(ext, "experiments"));
        for (File dir : roots) {
            if (!dir.isDirectory()) continue;
            File[] files = dir.listFiles((d, name) -> name.endsWith(".bin"));
            if (files == null) continue;
            for (File f : files) {
                if (f.isFile() && f.canRead()) {
                    found.add(new ReadOnlyMapInfo(f.getName(), f, f.length()));
                }
            }
        }
        found.sort(Comparator.comparing(ReadOnlyMapInfo::displayName));
        return found;
    }

    /** 只读加载实验地图并复制导入至应用空间地图存储，返回对应的 SpatialMap 领域实体。 */
    public SpatialMap importReadOnly(File sourceFile, String customName) throws IOException {
        if (sourceFile == null || !sourceFile.isFile() || !sourceFile.canRead()) {
            throw new IOException("只读实验地图文件不可读");
        }
        try (InputStream in = new FileInputStream(sourceFile)) {
            return importStream(in, customName == null || customName.isBlank()
                    ? "实验导入 · " + sourceFile.getName()
                    : customName.trim());
        }
    }

    public SpatialMap importStream(InputStream stream, String mapName) throws IOException {
        MapData map = store.importExperiment(stream);
        String asset = store.save(map, 1);
        int frames = map.frames.size();
        int points = map.pointCount();
        double quality = Math.min(1.0, points / 300.0) * Math.min(1.0, frames / 6.0);
        long now = System.currentTimeMillis();
        long created = map.createdWallMs > 0 ? map.createdWallMs : now;
        String cloud = (map.cloudAnchorId == null || map.cloudAnchorId.isBlank()) ? null : map.cloudAnchorId;
        return new SpatialMap(map.id, mapName, 1, frames, points, quality, asset, cloud, created, now);
    }
}
