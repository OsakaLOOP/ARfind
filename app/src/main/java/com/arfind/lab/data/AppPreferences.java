package com.arfind.lab.data;

import android.content.Context;
import android.content.SharedPreferences;

/** 应用级轻量偏好设置：持久化上次使用的房间地图与性能模式，实现开箱即用。 */
public final class AppPreferences {
    public static final String MODE_AUTO = "AUTO";
    public static final String MODE_POWER_SAVER = "POWER_SAVER";
    public static final String MODE_HIGH_PERFORMANCE = "HIGH_PERFORMANCE";

    private static final String PREF_NAME = "arfind";
    private static final String KEY_LAST_MAP_ID = "last_active_map_id";
    private static final String KEY_PERF_MODE = "performance_mode";

    private final SharedPreferences prefs;

    public AppPreferences(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public String lastActiveMapId() {
        return prefs.getString(KEY_LAST_MAP_ID, null);
    }

    public void setLastActiveMapId(String mapId) {
        prefs.edit().putString(KEY_LAST_MAP_ID, mapId).apply();
    }

    public String performanceMode() {
        String mode = prefs.getString(KEY_PERF_MODE, MODE_AUTO);
        if (MODE_POWER_SAVER.equals(mode) || MODE_HIGH_PERFORMANCE.equals(mode)) return mode;
        return MODE_AUTO;
    }

    public void setPerformanceMode(String mode) {
        prefs.edit().putString(KEY_PERF_MODE, mode == null ? MODE_AUTO : mode).apply();
    }
}
