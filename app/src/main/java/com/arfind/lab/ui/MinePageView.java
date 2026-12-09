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
import com.arfind.lab.BuildConfig;
import com.arfind.lab.data.ExperimentMapAdapter;
import com.arfind.lab.domain.Location;
import com.arfind.lab.domain.SpatialMap;
import com.arfind.lab.feature.AppViewModel;
import com.arfind.lab.spatial.AbsolutePoseService;
import com.arfind.lab.vision.LightGlueEngine;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.ar.core.ArCoreApk;
import java.util.*;

/**
 * “我的”顶级页面：集中提供扫描建图、地图管理（含只读实验地图导入与 Cloud Anchor）、
 * 权限状态、存储管理、推理后端切换与系统诊断入口。
 */
public final class MinePageView {
    public interface Listener {
        AppViewModel.UiState currentState();
        AbsolutePoseService poseService();
        LightGlueEngine.Backend currentBackend();
        boolean isOffline();
        List<ExperimentMapAdapter.ReadOnlyMapInfo> discoverExperimentMaps();
        void onStartNewScan(String mapName);
        void onRescanMap(SpatialMap existing);
        void onResetPoseReference();
        void onSelectMap(SpatialMap map);
        void onImportExperimentMap(ExperimentMapAdapter.ReadOnlyMapInfo info);
        void onHostCloudAnchor(SpatialMap map);
        void onResolveCloudAnchor(SpatialMap map);
        void onRequestCameraPermission();
        void onRefreshStorage();
        void onRestoreLocation(String locationId);
        void onSelectBackend(LightGlueEngine.Backend backend);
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
        content.setPadding(UiKit.dp(context, 20), UiKit.dp(context, 20), UiKit.dp(context, 20), UiKit.dp(context, 20));
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
    }

    public View view() { return root; }

    public void render() {
        content.removeAllViews();

        if (listener.isOffline()) {
            TextView banner = UiKit.offlineBanner(context);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
            blp.setMargins(0, 0, 0, UiKit.dp(context, 12));
            content.addView(banner, blp);
        }

        TextView header = UiKit.text(context, "设置与管理", 26);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(header);

        TextView sub = UiKit.text(context, "管理空间地图、系统权限、存储与推理后端", 14);
        sub.setTextColor(Color.rgb(100, 105, 110));
        content.addView(sub);

        View spacer = new View(context);
        content.addView(spacer, new LinearLayout.LayoutParams(-1, UiKit.dp(context, 12)));

        AppViewModel.UiState state = listener.currentState();
        int mapCount = state != null ? state.data().maps().size() : 0;
        boolean hasCamera = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;

        String[][] items = {
                {"扫描与建图", "新建室内基准地图，或重扫已有地图以升级坐标版本"},
                {"地图管理", "已保存 " + mapCount + " 张地图 · 支持切换、Cloud Anchor 与实验只读导入"},
                {"权限状态", "相机权限：" + (hasCamera ? "已授予" : "未授予") + " · 网络：" + (listener.isOffline() ? "离线" : "在线")},
                {"存储管理", "查看本地 Room 数据统计、刷新缓存与恢复归档地点"},
                {"推理后端", "当前后端：" + listener.currentBackend().name() + " · 点击切换硬件加速引擎"},
                {"系统诊断", "检查 ARCore、模型资产、位姿服务与 Cloud Anchor 配置"}
        };

        for (String[] it : items) {
            MaterialCardView card = new MaterialCardView(context);
            card.setRadius(UiKit.dp(context, 12));
            card.setCardBackgroundColor(Color.WHITE);
            card.setStrokeColor(Color.rgb(230, 233, 236));
            card.setStrokeWidth(UiKit.dp(context, 1));

            LinearLayout box = new LinearLayout(context);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(UiKit.dp(context, 18), UiKit.dp(context, 14), UiKit.dp(context, 18), UiKit.dp(context, 14));

            TextView title = UiKit.text(context, it[0], 17);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            box.addView(title);

            TextView subtitle = UiKit.text(context, it[1], 13);
            subtitle.setTextColor(Color.rgb(120, 125, 130));
            box.addView(subtitle);

            card.addView(box);
            card.setOnClickListener(v -> onCardClicked(it[0]));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, 0, 0, UiKit.dp(context, 12));
            content.addView(card, lp);
        }
    }

    private void onCardClicked(String title) {
        switch (title) {
            case "扫描与建图" -> showScanDialog();
            case "地图管理" -> showMapDialog();
            case "权限状态" -> showPermissionDialog();
            case "存储管理" -> showStorageDialog();
            case "推理后端" -> showBackendDialog();
            case "系统诊断" -> showDiagnosticDialog();
        }
    }

    private void showScanDialog() {
        AbsolutePoseService.Snapshot snap = listener.poseService().latest();
        String msg = "当前活动地图：" + (snap != null && snap.mapId() != null ? snap.mapId() : "未选择")
                + "\n位姿状态：" + (snap != null ? snap.status() : "等待定位")
                + "\n\n说明：扫描至少采集 3 个不同视角（每次横向移动 ≥ 8 cm）并生成 ≥ 30 个空间点。";

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context)
                .setTitle("扫描与建图")
                .setMessage(msg)
                .setPositiveButton("新建地图扫描", (d, w) -> promptNewMapName())
                .setNeutralButton("重置位姿参考", (d, w) -> listener.onResetPoseReference())
                .setNegativeButton("关闭", null);
        builder.show();
    }

    private void promptNewMapName() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(UiKit.dp(context, 20), UiKit.dp(context, 10), UiKit.dp(context, 20), UiKit.dp(context, 10));
        TextInputLayout field = new TextInputLayout(context);
        field.setHint("地图名称（如：客厅、书房）");
        TextInputEditText input = new TextInputEditText(context);
        input.setText("室内地图");
        field.addView(input);
        layout.addView(field);

        new MaterialAlertDialogBuilder(context)
                .setTitle("开始新地图扫描")
                .setView(layout)
                .setNegativeButton("取消", null)
                .setPositiveButton("进入 AR 扫描", (d, w) -> {
                    String name = input.getText() == null ? "室内地图" : input.getText().toString().trim();
                    listener.onStartNewScan(name.isBlank() ? "室内地图" : name);
                })
                .show();
    }

    private void showMapDialog() {
        AppViewModel.UiState state = listener.currentState();
        List<SpatialMap> maps = state != null ? state.data().maps() : List.of();
        List<ExperimentMapAdapter.ReadOnlyMapInfo> expMaps = listener.discoverExperimentMaps();

        List<String> labels = new ArrayList<>();
        for (SpatialMap m : maps) {
            labels.add(m.name() + " (v" + m.coordinateVersion() + ") · "
                    + m.keyframes() + "帧 · 质量 " + Math.round(m.quality() * 100) + "%"
                    + (m.cloudAnchorId() != null ? " · 已托管云锚点" : ""));
        }
        int importIndex = labels.size();
        labels.add("导入归档实验只读地图（发现 " + expMaps.size() + " 个）");

        new MaterialAlertDialogBuilder(context)
                .setTitle("地图管理")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == importIndex) {
                        showImportExperimentDialog(expMaps);
                    } else {
                        showSingleMapActions(maps.get(which));
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showSingleMapActions(SpatialMap map) {
        String[] actions = {
                "切换为当前活动地图",
                "重扫并升级版本（v" + map.coordinateVersion() + " → v" + (map.coordinateVersion() + 1) + "）",
                "托管 Cloud Anchor（需要网络与 API Key）",
                "解析已绑定的 Cloud Anchor"
        };
        new MaterialAlertDialogBuilder(context)
                .setTitle(map.name() + " (v" + map.coordinateVersion() + ")")
                .setItems(actions, (d, which) -> {
                    switch (which) {
                        case 0 -> listener.onSelectMap(map);
                        case 1 -> listener.onRescanMap(map);
                        case 2 -> listener.onHostCloudAnchor(map);
                        case 3 -> listener.onResolveCloudAnchor(map);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showImportExperimentDialog(List<ExperimentMapAdapter.ReadOnlyMapInfo> expMaps) {
        if (expMaps.isEmpty()) {
            new MaterialAlertDialogBuilder(context)
                    .setTitle("导入归档实验只读地图")
                    .setMessage("未在应用实验目录（experiments/*.bin）中发现只读地图文件。\n可将历史实验的 map.bin 放入应用外部文件目录的 experiments 文件夹后重试。")
                    .setPositiveButton("确定", null)
                    .show();
            return;
        }
        String[] names = new String[expMaps.size()];
        for (int i = 0; i < expMaps.size(); i++) {
            var info = expMaps.get(i);
            names[i] = info.displayName() + "（" + (info.sizeBytes() / 1024) + " KB，只读）";
        }
        new MaterialAlertDialogBuilder(context)
                .setTitle("选择只读实验地图导入")
                .setItems(names, (d, which) -> listener.onImportExperimentMap(expMaps.get(which)))
                .setNegativeButton("取消", null)
                .show();
    }

    private void showPermissionDialog() {
        boolean hasCamera = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        String status = "相机权限 (CAMERA)：" + (hasCamera ? "已授予" : "未授予")
                + "\n网络权限 (INTERNET)：已配置"
                + "\n网络连通状态：" + (listener.isOffline() ? "离线（仅本地模式）" : "在线")
                + "\n\n" + (hasCamera ? "核心 AR 追踪与视觉建图权限均已就绪。" : "AR 叠加与空间建图需要相机权限，请授权。");

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context)
                .setTitle("权限状态")
                .setMessage(status);
        if (!hasCamera) {
            builder.setPositiveButton("立即申请", (d, w) -> listener.onRequestCameraPermission());
            builder.setNeutralButton("系统设置", (d, w) -> {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.fromParts("package", context.getPackageName(), null));
                context.startActivity(intent);
            });
        } else {
            builder.setPositiveButton("确定", null);
        }
        builder.show();
    }

    private void showStorageDialog() {
        AppViewModel.UiState s = listener.currentState();
        List<Location> locs = s != null ? s.data().locations() : List.of();
        int itemCount = s != null ? s.data().items().size() : 0;
        int mapCount = s != null ? s.data().maps().size() : 0;
        int eventCount = s != null ? s.data().events().size() : 0;

        List<Location> archived = new ArrayList<>();
        for (Location l : locs) if (l.status == Location.Status.ARCHIVED) archived.add(l);

        String msg = "本地数据库（Room / arfind.db）：\n"
                + "· 有效地点：" + (locs.size() - archived.size()) + " 个\n"
                + "· 已归档地点：" + archived.size() + " 个\n"
                + "· 物品记录：" + itemCount + " 件\n"
                + "· 空间地图：" + mapCount + " 张\n"
                + "· 物品事件历史：" + eventCount + " 条";

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context)
                .setTitle("存储管理")
                .setMessage(msg)
                .setPositiveButton("刷新缓存", (d, w) -> listener.onRefreshStorage());

        if (!archived.isEmpty()) {
            builder.setNeutralButton("恢复归档地点 (" + archived.size() + ")", (d, w) -> {
                for (Location l : archived) listener.onRestoreLocation(l.id);
                Toast.makeText(context, "已恢复 " + archived.size() + " 个归档地点", Toast.LENGTH_SHORT).show();
            });
        }
        builder.setNegativeButton("关闭", null).show();
    }

    private void showBackendDialog() {
        LightGlueEngine.Backend[] backends = LightGlueEngine.Backend.values();
        String[] labels = {
                "CPU（通用默认回退）",
                "XNNPACK（ARM CPU 浮点加速）",
                "NNAPI（Android 神经网络接口）",
                "QNN_GPU（高通 Adreno GPU 加速）"
        };
        int checked = 0;
        LightGlueEngine.Backend current = listener.currentBackend();
        for (int i = 0; i < backends.length; i++) {
            if (backends[i] == current) { checked = i; break; }
        }
        final int[] selected = {checked};
        new MaterialAlertDialogBuilder(context)
                .setTitle("选择推理后端（持久化保存）")
                .setSingleChoiceItems(labels, checked, (d, which) -> selected[0] = which)
                .setNegativeButton("取消", null)
                .setPositiveButton("应用", (d, w) -> {
                    listener.onSelectBackend(backends[selected[0]]);
                    render();
                })
                .show();
    }

    private void showDiagnosticDialog() {
        ArCoreApk.Availability arAvail = ArCoreApk.getInstance().checkAvailability(context);
        boolean spOk = false, lgOk = false;
        long spLen = 0, lgLen = 0;
        try (var in = context.getAssets().open("models/superpoint_512.onnx")) {
            spLen = in.available();
            spOk = spLen > 100_000;
        } catch (Exception ignored) {}
        try (var in = context.getAssets().open("models/superpoint_lightglue.onnx")) {
            lgLen = in.available();
            lgOk = lgLen > 1_000_000;
        } catch (Exception ignored) {}

        AbsolutePoseService poses = listener.poseService();
        AbsolutePoseService.Snapshot snap = poses.latest();
        String abi = android.os.Build.SUPPORTED_ABIS.length > 0 ? android.os.Build.SUPPORTED_ABIS[0] : "unknown";

        String diag = "1. ARCore 支持：" + arAvail.name() + "\n"
                + "2. Cloud Anchor 配置：" + (BuildConfig.CLOUD_CONFIGURED ? "已配置 API Key" : "未配置（仅本地视觉定位）") + "\n"
                + "3. 网络状态：" + (listener.isOffline() ? "离线" : "在线") + "\n"
                + "4. 当前推理后端：" + listener.currentBackend().name() + "\n"
                + "5. 模型资产检查：\n"
                + "   - superpoint_512.onnx：" + (spOk ? "正常 (" + (spLen / 1024) + " KB)" : "缺失") + "\n"
                + "   - superpoint_lightglue.onnx：" + (lgOk ? "正常 (" + (lgLen / 1024) + " KB)" : "缺失") + "\n"
                + "6. 空间位姿服务：" + (poses.isRunning() ? "运行中" : "已停止") + "\n"
                + "   - 最新位姿：" + (snap != null ? snap.status() + " (置信度 " + Math.round(snap.confidence() * 100) + "%)" : "暂无输入") + "\n"
                + "7. 运行环境：Android API " + android.os.Build.VERSION.SDK_INT + " (" + abi + ")";

        new MaterialAlertDialogBuilder(context)
                .setTitle("系统诊断报告")
                .setMessage(diag)
                .setPositiveButton("确定", null)
                .show();
    }
}
