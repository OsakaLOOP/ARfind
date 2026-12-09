package com.arfind.lab.data;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.AtomicFile;
import android.util.LruCache;
import java.io.*;
import java.util.*;

/**
 * 地点实景缩略图存储：在用户“记住这里”时保存轻量实景照片，并配备内存缓存，
 * 让列表浏览与暗光/离线寻物场景下用户可“一眼认出”目标收纳位置。
 */
public final class ThumbnailStore {
    private final File directory;
    private final LruCache<String, Bitmap> cache = new LruCache<>(24);

    public ThumbnailStore(Context context) {
        this.directory = new File(context.getFilesDir(), "thumbnails");
    }

    public String save(String key, byte[] jpegBytes) {
        if (key == null || key.isBlank() || jpegBytes == null || jpegBytes.length < 64) return null;
        if (!directory.isDirectory() && !directory.mkdirs()) return null;
        String safe = key.replaceAll("[^a-zA-Z0-9_-]", "");
        File target = new File(directory, safe + ".jpg");
        AtomicFile atomic = new AtomicFile(target);
        FileOutputStream out = null;
        try {
            out = atomic.startWrite();
            out.write(jpegBytes);
            atomic.finishWrite(out);
            cache.remove(target.getAbsolutePath());
            return target.getAbsolutePath();
        } catch (Exception e) {
            if (out != null) atomic.failWrite(out);
            return null;
        }
    }

    public Bitmap load(String path) {
        if (path == null || path.isBlank()) return null;
        Bitmap cached = cache.get(path);
        if (cached != null && !cached.isRecycled()) return cached;
        File f = new File(path);
        if (!f.isFile()) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bmp = BitmapFactory.decodeFile(path, opts);
            if (bmp != null) cache.put(path, bmp);
            return bmp;
        } catch (Exception ignored) {
            return null;
        }
    }

    public long totalBytes() {
        if (!directory.isDirectory()) return 0L;
        File[] files = directory.listFiles();
        if (files == null) return 0L;
        long sum = 0L;
        for (File f : files) if (f.isFile()) sum += f.length();
        return sum;
    }

    public int pruneOrphaned(Set<String> referencedPaths) {
        if (!directory.isDirectory()) return 0;
        File[] files = directory.listFiles();
        if (files == null) return 0;
        Set<String> keep = referencedPaths == null ? Set.of() : referencedPaths;
        int removed = 0;
        for (File f : files) {
            if (f.isFile() && !keep.contains(f.getAbsolutePath())) {
                if (f.delete()) {
                    cache.remove(f.getAbsolutePath());
                    removed++;
                }
            }
        }
        return removed;
    }
}
