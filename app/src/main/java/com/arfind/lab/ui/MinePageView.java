package com.arfind.lab.ui;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.provider.Settings;
import android.view.View;
import android.widget.*;
import com.arfind.lab.data.AppPreferences;
import com.arfind.lab.domain.Location;
import com.arfind.lab.domain.SpatialMap;
import com.arfind.lab.feature.AppViewModel;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import java.util.*;

/**
 * 消费级“我的”页面：收敛为 4 项高实用价值管理入口（房间空间、性能模式、存储与备份、权限与指南），
 * 彻底移除实验室术语、模型文件名、数据库名、裸推理后端枚举与归档实验地图入口。
 */
public final class MinePageView {
    public interface Listener {
        AppViewModel.UiState currentState();
        String activeMapId();
        String performanceMode();
        long storageBytes();
        void onStartNewScan(String roomName);
        void onRescanMap(SpatialMap existing);
        void onSelectMap(SpatialMap map);
        void onSelectPerformanceMode(String mode);
        void onCleanCache();
        void onExportBackup();
        void onImportBackup();
        void onRestoreLocation(String locationId);
        void onRequestCameraPermission();
    }

    private final Context context;
    private final Listener listener;
    private final ScrollView root;
    private final LinearLayout content;

    public MinePageView(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
        root = new ScrollView(context);
        root.setFillViewport(true);
        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(UiKit.dp(context, 18), UiKit.dp(context, 18), UiKit.dp(context, 18), UiKit.dp(context, 18));
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
    }

    public View view() { return root; }

    public void render() {
        content.removeAllViews();

        TextView header = UiKit.text(context, "我的空间", 26);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(header);

        TextView sub = UiKit.text(context, "管理房间记忆、数据备份与使用偏好", 13);
        sub.setTextColor(Color.rgb(100, 108, 118));
        content.addView(sub);

        View spacer = new View(context);
        content.addView(spacer, new LinearLayout.LayoutParams(-1, UiKit.dp(context, 14)));

        AppViewModel.UiState state = listener.currentState();
        int roomCount = state != null ? state.data().maps().size() : 0;
        String activeName = resolveActiveRoomName(state, listener.activeMapId());
        boolean hasCamera = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;

        String[][] items = {
                {"房间空间管理", roomCount == 0
                        ? "还没有建立房间记忆 · 点击添加第一个房间"
                        : "当前房间：" + activeName + "（共 " + roomCount + " 个房间）"},
                {"性能与省电", "当前：" + UiKit.performanceModeLabel(listener.performanceMode()) + " · 按需平衡流畅度与电量"},
                {"存储与数据备份", "已占用 " + UiKit.formatBytes(listener.storageBytes()) + " · 支持一键清理、备份导出与归档恢复"},
                {"权限与使用指南", "相机权限：" + (hasCamera ? "已开启" : "未开启") + " · 查看 3 步快速上手说明"}
        };

        for (String[] it : items) {
            MaterialCardView card = new MaterialCardView(context);
            card.setRadius(UiKit.dp(context, 14));
            card.setCardBackgroundColor(Color.WHITE);
            card.setStrokeColor(Color.rgb(230, 233, 238));
            card.setStrokeWidth(UiKit.dp(context, 1));

            LinearLayout box = new LinearLayout(context);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(UiKit.dp(context, 18), UiKit.dp(context, 15), UiKit.dp(context, 18), UiKit.dp(context, 15));

            TextView title = UiKit.text(context, it[0], 17);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            box.addView(title);

            TextView subtitle = UiKit.text(context, it[1], 13);
            subtitle.setTextColor(Color.rgb(112, 120, 128));
            box.addView(subtitle);

            card.addView(box);
            card.setOnClickListener(v -> onCardClicked(it[0]));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, 0, 0, UiKit.dp(context, 12));
            content.addView(card, lp);
        }
    }

    private static String resolveActiveRoomName(AppViewModel.UiState state, String activeId) {
        if (state == null || activeId == null) return "未选择";
        for (SpatialMap m : state.data().maps()) {
            if (activeId.equals(m.id())) return m.name();
        }
        return "未选择";
    }

    private void onCardClicked(String title) {
        switch (title) {
            case "房间空间管理" -> showRoomManagerDialog();
            case "性能与省电" -> showPerformanceDialog();
            case "存储与数据备份" -> showStorageAndBackupDialog();
            case "权限与使用指南" -> showGuideAndPermissionDialog();
        }
    }

    private void showRoomManagerDialog() {
        AppViewModel.UiState state = listener.currentState();
        List<SpatialMap> maps = state != null ? state.data().maps() : List.of();
        String activeId = listener.activeMapId();

        List<String> labels = new ArrayList<>();
        for (SpatialMap m : maps) {
            boolean isCurrent = m.id().equals(activeId);
            labels.add((isCurrent ? "✓ " : "") + m.name() + (isCurrent ? "（当前使用）" : ""));
        }
        int newRoomIndex = labels.size();
        labels.add("+ 扫描添加新房间");

        new MaterialAlertDialogBuilder(context)
                .setTitle("房间空间管理")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == newRoomIndex) {
                        promptNewRoomName();
                    } else {
                        showSingleRoomActions(maps.get(which));
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showSingleRoomActions(SpatialMap map) {
        String[] actions = {
                "切换为当前房间",
                "重新扫描更新该房间（家具变动后使用）"
        };
        new MaterialAlertDialogBuilder(context)
                .setTitle(map.name())
                .setItems(actions, (d, which) -> {
                    if (which == 0) listener.onSelectMap(map);
                    else if (which == 1) listener.onRescanMap(map);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    public void promptNewRoomName() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(UiKit.dp(context, 20), UiKit.dp(context, 10), UiKit.dp(context, 20), UiKit.dp(context, 10));

        TextInputLayout field = new TextInputLayout(context);
        field.setHint("房间名称（如：客厅、卧室、书房）");
        TextInputEditText input = new TextInputEditText(context);
        input.setText("客厅");
        field.addView(input);
        layout.addView(field);

        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, UiKit.dp(context, 6), 0, 0);
        for (String preset : new String[]{"客厅", "卧室", "书房", "厨房", "玄关", "储物间"}) {
            com.google.android.material.button.MaterialButton chip =
                    new com.google.android.material.button.MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            chip.setText(preset);
            chip.setTextSize(12);
            chip.setBackgroundColor(Color.rgb(236, 242, 252));
            chip.setTextColor(Color.rgb(28, 92, 210));
            chip.setOnClickListener(v -> {
                input.setText(preset);
                input.setSelection(preset.length());
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, UiKit.dp(context, 32));
            lp.setMargins(0, 0, UiKit.dp(context, 6), 0);
            row.addView(chip, lp);
        }
        scroll.addView(row);
        layout.addView(scroll);

        new MaterialAlertDialogBuilder(context)
                .setTitle("建立房间空间记忆")
                .setView(layout)
                .setNegativeButton("取消", null)
                .setPositiveButton("开始扫描", (d, w) -> {
                    String name = input.getText() == null ? "我的房间" : input.getText().toString().trim();
                    listener.onStartNewScan(name.isBlank() ? "我的房间" : name);
                })
                .show();
    }

    private void showPerformanceDialog() {
        String[] modes = {
                AppPreferences.MODE_AUTO,
                AppPreferences.MODE_POWER_SAVER,
                AppPreferences.MODE_HIGH_PERFORMANCE
        };
        String[] labels = {
                "智能自动（推荐）· 流畅度与续航最佳平衡",
                "省电模式 · 降低发热，适合长时间整理收纳",
                "高性能模式 · 更快识别复杂房间环境"
        };
        int checked = 0;
        String current = listener.performanceMode();
        for (int i = 0; i < modes.length; i++) {
            if (modes[i].equals(current)) { checked = i; break; }
        }
        final int[] selected = {checked};
        new MaterialAlertDialogBuilder(context)
                .setTitle("性能与省电模式")
                .setSingleChoiceItems(labels, checked, (d, which) -> selected[0] = which)
                .setNegativeButton("取消", null)
                .setPositiveButton("应用", (d, w) -> {
                    listener.onSelectPerformanceMode(modes[selected[0]]);
                    render();
                })
                .show();
    }

    private void showStorageAndBackupDialog() {
        AppViewModel.UiState s = listener.currentState();
        List<Location> locs = s != null ? s.data().locations() : List.of();
        int itemCount = s != null ? s.data().items().size() : 0;
        int roomCount = s != null ? s.data().maps().size() : 0;

        List<Location> archived = new ArrayList<>();
        for (Location l : locs) if (l.status == Location.Status.ARCHIVED) archived.add(l);

        List<String> actions = new ArrayList<>();
        actions.add("导出数据备份（本地 JSON 文件）");
        actions.add("从备份恢复数据");
        actions.add("清理冗余缓存空间（当前占用 " + UiKit.formatBytes(listener.storageBytes()) + "）");
        int restoreIdx = -1;
        if (!archived.isEmpty()) {
            restoreIdx = actions.size();
            actions.add("恢复已归档地点（共 " + archived.size() + " 个）");
        }

        final int finalRestoreIdx = restoreIdx;
        new MaterialAlertDialogBuilder(context)
                .setTitle("存储与备份（" + (locs.size() - archived.size()) + " 地点 · " + itemCount + " 物品 · " + roomCount + " 房间）")
                .setItems(actions.toArray(new String[0]), (d, which) -> {
                    if (which == 0) listener.onExportBackup();
                    else if (which == 1) listener.onImportBackup();
                    else if (which == 2) listener.onCleanCache();
                    else if (which == finalRestoreIdx) {
                        for (Location l : archived) listener.onRestoreLocation(l.id);
                        Toast.makeText(context, "已恢复 " + archived.size() + " 个归档地点", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showGuideAndPermissionDialog() {
        boolean hasCamera = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        String msg = "相机权限：" + (hasCamera ? "已开启" : "未开启") + "\n"
                + "隐私说明：所有房间记忆、实景照片与物品清单均保存在你的手机本地，完全支持离线使用。\n\n"
                + "3 步快速上手：\n"
                + "1. 建立空间：在 AR 页花 10 秒缓慢环顾房间，记住空间结构。\n"
                + "2. 随手记录：对准抽屉或柜子点“记住这里”，一步保存物品与实景照片。\n"
                + "3. 极速找物：在“找东西”页搜物品名，点“AR 找它”跟着箭头直达目标。";

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context)
                .setTitle("权限与使用指南")
                .setMessage(msg);
        if (!hasCamera) {
            builder.setPositiveButton("开启相机权限", (d, w) -> listener.onRequestCameraPermission());
            builder.setNeutralButton("系统设置", (d, w) -> {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.fromParts("package", context.getPackageName(), null));
                context.startActivity(intent);
            });
        } else {
            builder.setPositiveButton("知道了", null);
        }
        builder.show();
    }
}
