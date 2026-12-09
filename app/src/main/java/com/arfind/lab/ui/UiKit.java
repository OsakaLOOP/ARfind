package com.arfind.lab.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.arfind.lab.domain.Location;
import java.util.Locale;

/** UI 公共样式、尺寸换算与状态展示辅助工具。 */
public final class UiKit {
    private UiKit() {}

    public static int dp(Context context, float value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static TextView text(Context context, String value, float sp) {
        TextView t = new TextView(context);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(Color.rgb(28, 31, 34));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(0, dp(context, 2), 0, dp(context, 2));
        return t;
    }

    public static LinearLayout row(Context context) {
        LinearLayout r = new LinearLayout(context);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(context, 4), 0, dp(context, 4));
        return r;
    }

    public static TextView offlineBanner(Context context) {
        TextView banner = text(context, "当前处于离线状态：本地收纳与视觉定位可正常使用，Cloud Anchor 暂不可用", 12);
        banner.setTextColor(Color.rgb(145, 75, 10));
        banner.setBackgroundColor(Color.rgb(255, 243, 224));
        banner.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
        banner.setTypeface(Typeface.DEFAULT_BOLD);
        return banner;
    }

    public static String statusLabel(Location l) {
        return switch (l.status) {
            case DRAFT -> "草稿 · 未定位";
            case LOCATED -> "已定位 " + Math.round(l.poseConfidence * 100) + "%";
            case NEEDS_RELOCALIZATION -> "需更新定位";
            case ARCHIVED -> "已归档";
        };
    }

    public static int statusColor(Location l) {
        return switch (l.status) {
            case DRAFT -> Color.rgb(110, 115, 120);
            case LOCATED -> Color.rgb(20, 140, 50);
            case NEEDS_RELOCALIZATION -> Color.rgb(210, 130, 20);
            case ARCHIVED -> Color.rgb(150, 150, 150);
        };
    }

    public static int statusBgColor(Location l) {
        return switch (l.status) {
            case DRAFT -> Color.rgb(240, 242, 244);
            case LOCATED -> Color.rgb(235, 248, 238);
            case NEEDS_RELOCALIZATION -> Color.rgb(255, 245, 230);
            case ARCHIVED -> Color.rgb(245, 245, 245);
        };
    }

    public static String formatDistance(double meters) {
        if (!Double.isFinite(meters) || meters < 0) return "--";
        if (meters < 1.0) {
            return Math.round(meters * 100) + " cm";
        }
        return String.format(Locale.getDefault(), "%.2f m", meters);
    }

    public static String eventTypeLabel(String type) {
        return switch (type) {
            case "ADDED" -> "添加";
            case "EDITED" -> "编辑";
            case "MOVED" -> "移动";
            case "TAKEN" -> "取出";
            case "RETURNED" -> "归还";
            case "DELETED" -> "删除";
            default -> type;
        };
    }
}
