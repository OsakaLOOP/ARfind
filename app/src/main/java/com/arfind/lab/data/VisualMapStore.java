package com.arfind.lab.data;

import android.content.Context;
import android.util.AtomicFile;
import com.arfind.lab.vision.model.*;
import java.io.*;
import java.util.*;

/**
 * 视觉空间地图存储：支持原子写入、内存 LRU 缓存（切回房间秒开）、存储统计与孤立旧版本资产自动清理。
 */
public final class VisualMapStore {
    public record StorageStats(int fileCount, long totalBytes) {}

    private static final int MEMORY_CACHE_LIMIT = 3;
    private final File directory;
    private final Map<String, MapData> memoryCache =
            Collections.synchronizedMap(new LinkedHashMap<>(4, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, MapData> eldest) {
                    return size() > MEMORY_CACHE_LIMIT;
                }
            });

    public VisualMapStore(Context context) {
        directory = new File(context.getFilesDir(), "spatial-maps");
    }

    public String save(MapData map, int version) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("地图目录创建失败");
        File target = new File(directory, map.id + "-v" + version + ".bin");
        if (version < 1 || !target.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile())) {
            throw new IOException("地图路径或版本无效");
        }
        AtomicFile file = new AtomicFile(target);
        FileOutputStream stream = file.startWrite();
        try {
            MapCodec.write(map, stream);
            file.finishWrite(stream);
        } catch (Exception e) {
            file.failWrite(stream);
            throw e;
        }
        memoryCache.put(target.getName(), map);
        return target.getName();
    }

    public MapData load(String name) throws IOException {
        MapData cached = memoryCache.get(name);
        if (cached != null) return cached;

        File target = new File(directory, name);
        if (!target.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile())) {
            throw new IOException("地图路径无效");
        }
        try (InputStream in = new AtomicFile(target).openRead()) {
            MapData loaded = MapCodec.read(in);
            memoryCache.put(name, loaded);
            return loaded;
        }
    }

    public MapData importExperiment(InputStream stream) throws IOException {
        return MapCodec.read(stream);
    }

    public StorageStats storageStats() {
        if (!directory.isDirectory()) return new StorageStats(0, 0L);
        File[] files = directory.listFiles((d, name) -> name.endsWith(".bin"));
        if (files == null) return new StorageStats(0, 0L);
        long bytes = 0L;
        int count = 0;
        for (File f : files) {
            if (f.isFile()) {
                count++;
                bytes += f.length();
            }
        }
        return new StorageStats(count, bytes);
    }

    /** 清理不再被任何房间引用的旧版本地图资产，释放存储空间。 */
    public int pruneOrphanedAssets(Set<String> referencedAssets) {
        if (!directory.isDirectory()) return 0;
        File[] files = directory.listFiles((d, name) -> name.endsWith(".bin"));
        if (files == null) return 0;
        Set<String> keep = referencedAssets == null ? Set.of() : referencedAssets;
        int removed = 0;
        for (File f : files) {
            if (f.isFile() && !keep.contains(f.getName())) {
                if (f.delete()) {
                    memoryCache.remove(f.getName());
                    removed++;
                }
            }
        }
        return removed;
    }

    public void clearMemoryCache() {
        memoryCache.clear();
    }
}
