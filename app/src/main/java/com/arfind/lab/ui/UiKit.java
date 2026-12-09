package com.arfind.lab.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.arfind.lab.data.AppPreferences;
import com.arfind.lab.domain.Location;
import java.util.Locale;

/** 消费级 UI 公共样式、尺寸换算与自然语言状态文案工具。 */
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

    public static ImageView thumbnailView(Context context, Bitmap bitmap, int widthDp, int heightDp) {
        ImageView iv = new ImageView(context);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(Color.rgb(236, 239, 243));
        iv.setImageBitmap(bitmap);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(context, widthDp), dp(context, heightDp));
        iv.setLayoutParams(lp);
        return iv;
    }

    public static String statusLabel(Location l) {
        return switch (l.status) {
            case DRAFT -> "待标注位置";
            case LOCATED -> "已定位";
            case NEEDS_RELOCALIZATION -> "需重新校准";
            case ARCHIVED -> "已归档";
        };
    }

    public static int statusColor(Location l) {
        return switch (l.status) {
            case DRAFT -> Color.rgb(105, 112, 120);
            case LOCATED -> Color.rgb(22, 138, 62);
            case NEEDS_RELOCALIZATION -> Color.rgb(205, 122, 18);
            case ARCHIVED -> Color.rgb(150, 150, 150);
        };
    }

    public static int statusBgColor(Location l) {
        return switch (l.status) {
            case DRAFT -> Color.rgb(240, 242, 245);
            case LOCATED -> Color.rgb(232, 247, 237);
            case NEEDS_RELOCALIZATION -> Color.rgb(255, 244, 228);
            case ARCHIVED -> Color.rgb(245, 245, 245);
        };
    }

    public static String formatDistance(double meters) {
        if (!Double.isFinite(meters) || meters < 0) return "--";
        if (meters < 0.65) {
            return "就在眼前";
        }
        if (meters < 1.0) {
            return Math.round(meters * 100) + " 厘米";
        }
        return String.format(Locale.getDefault(), "%.1f 米", meters);
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0);
        return String.format(Locale.getDefault(), "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    public static String performanceModeLabel(String mode) {
        if (AppPreferences.MODE_POWER_SAVER.equals(mode)) return "省电模式";
        if (AppPreferences.MODE_HIGH_PERFORMANCE.equals(mode)) return "高性能模式";
        return "智能自动（推荐）";
    }

    public static String eventTypeLabel(String type) {
        return switch (type) {
            case "ADDED" -> "放入";
            case "EDITED" -> "编辑";
            case "MOVED" -> "移至他处";
            case "TAKEN" -> "取出";
            case "RETURNED" -> "放回";
            case "DELETED" -> "移除";
            default -> type;
        };
    }
}
