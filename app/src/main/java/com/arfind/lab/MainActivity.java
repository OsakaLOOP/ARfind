package com.arfind.lab;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import com.arfind.lab.data.CatalogBackup;
import com.arfind.lab.domain.Item;
import com.arfind.lab.domain.ItemEvent;
import com.arfind.lab.domain.Location;
import com.arfind.lab.domain.SpatialMap;
import com.arfind.lab.feature.AppGraph;
import com.arfind.lab.feature.AppViewModel;
import com.arfind.lab.feature.ArSessionController;
import com.arfind.lab.feature.VisualCoordinator;
import com.arfind.lab.spatial.AbsolutePoseService;
import com.arfind.lab.spatial.Transform;
import com.arfind.lab.ui.*;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.color.DynamicColors;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/**
 * 应用主壳层 Activity：
 * - 启动自动恢复上次使用的房间空间并后台静默预热视觉引擎（开箱即用）；
 * - 串联“找东西”列表、一步随手记录 + 实景缩略图、Precision Finding 精密寻物与本地 JSON 备份恢复。
 */
public final class MainActivity extends AppCompatActivity {
    private static final int REQ_CAMERA = 42;
    private static final int TAB_LIST = 1, TAB_AR = 2, TAB_MINE = 3;

    private AppGraph graph;
    private AppViewModel model;
    private AbsolutePoseService poseService;
    private ArSessionController ar;
    private VisualCoordinator visual;

    private BottomNavigationView bottomNav;
    private ListPageView listPage;
    private ArPageView arPage;
    private MinePageView minePage;

    private int currentTab = TAB_LIST;
    private boolean autoMapRestored;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        DynamicColors.applyToActivityIfAvailable(this);

        graph = AppGraph.get(this);
        poseService = new AbsolutePoseService();
        poseService.start();

        model = new ViewModelProvider(this, new AppViewModel.Factory(graph.catalog)).get(AppViewModel.class);
        visual = new VisualCoordinator(this, graph.maps, poseService);
        ar = new ArSessionController(this);
        ar.setPoseService(poseService);
        ar.setVisualCoordinator(visual);

        buildShell();
        setupCallbacks();

        // 后台静默预热视觉模型，消除首次识别冷启动卡顿
        visual.warmUp();

        model.state().observe(this, s -> {
            if (s != null) {
                autoRestoreLastRoomIfNeeded(s.data().maps());
                listPage.render(s);
                arPage.setCatalogState(s);
                if (currentTab == TAB_MINE) minePage.render();
            }
        });
    }

    private void autoRestoreLastRoomIfNeeded(List<SpatialMap> maps) {
        if (autoMapRestored || maps == null || maps.isEmpty() || visual.scanning()) return;
        String lastId = graph.preferences.lastActiveMapId();
        SpatialMap target = null;
        if (lastId != null) {
            for (SpatialMap m : maps) {
                if (lastId.equals(m.id())) {
                    target = m;
                    break;
                }
            }
        }
        if (target == null) {
            target = maps.get(0);
        }
        autoMapRestored = true;
        visual.select(target);
    }

    private void buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(248, 249, 251));

        FrameLayout pages = new FrameLayout(this);

        listPage = new ListPageView(this, graph.thumbnails, new ListPageView.Listener() {
            @Override public void onQueryChanged(String query) { model.setQuery(query); }
            @Override public void onFilterChanged(String filter) { model.setFilter(filter); }
            @Override public void onViewModeChanged(String mode) { model.setView(mode); }
            @Override public void onCreateLocation() {
                CatalogDialogs.showCreateLocation(MainActivity.this, "新建收纳地点",
                        (name, note) -> model.createLocation(name, note));
            }
            @Override public void onStartRoomScan() { minePage.promptNewRoomName(); }
            @Override public void onNavigateLocation(Location loc) { startNavigateOrRelocate(loc); }
            @Override public void onRefresh() { model.refresh(); }
            @Override public void onOpenDetails(Location location, List<Item> items) { openLocationDetails(location, items); }
            @Override public void onAddItem(String locationId) {
                CatalogDialogs.showAddItem(MainActivity.this, (name, note) -> model.addItem(locationId, name, note));
            }
            @Override public void onToggleItem(Item item) {
                boolean wasTaken = "TAKEN".equals(item.status());
                model.toggleItem(item.id());
                Toast.makeText(MainActivity.this, item.name() + (wasTaken ? " 已放回原处" : " 已标记为取出"), Toast.LENGTH_SHORT).show();
            }
            @Override public void onArchiveLocation(Location location) { model.archive(location.id); }
        });
        pages.addView(listPage.view(), new FrameLayout.LayoutParams(-1, -1));

        arPage = new ArPageView(this, ar.createView(), graph.thumbnails, new ArPageView.Listener() {
            @Override public void onQuickCaptureAtCrosshair() { quickCaptureAtCrosshair(); }
            @Override public void onRelocateAtCrosshair(Location target) { relocateExistingAtCrosshair(target); }
            @Override public void onStartNavigation(Location target) { startNavigateOrRelocate(target); }
            @Override public void onStopNavigation() { arPage.setNavigatingTarget(null); }
            @Override public void onOpenLocationDetails(Location location, List<Item> items) { openLocationDetails(location, items); }
            @Override public void onAddItem(String locationId) {
                CatalogDialogs.showAddItem(MainActivity.this, (name, note) -> model.addItem(locationId, name, note));
            }
            @Override public void onToggleItem(Item item) { model.toggleItem(item.id()); }
            @Override public void onQuickStartScan() { minePage.promptNewRoomName(); }
            @Override public void onFinishScan() { finishMapScan(); }
            @Override public void onCancelScan() {
                visual.cancelScan();
                ar.clearScanAnchors();
                Toast.makeText(MainActivity.this, "已取消扫描", Toast.LENGTH_SHORT).show();
            }
            @Override public void onRecalibrate() {
                poseService.resetReference();
                Toast.makeText(MainActivity.this, "正在重新识别当前房间，请缓慢环顾四周", Toast.LENGTH_SHORT).show();
            }
            @Override public void onRequestCameraPermission() {
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            }
            @Override public void onOpenAppSettings() {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.fromParts("package", getPackageName(), null));
                startActivity(intent);
            }
        });
        arPage.view().setVisibility(View.GONE);
        pages.addView(arPage.view(), new FrameLayout.LayoutParams(-1, -1));

        minePage = new MinePageView(this, new MinePageView.Listener() {
            @Override public AppViewModel.UiState currentState() { return model.state().getValue(); }
            @Override public String activeMapId() { return visual.activeMapId(); }
            @Override public String performanceMode() { return visual.performanceMode(); }
            @Override public long storageBytes() {
                return graph.maps.storageStats().totalBytes() + graph.thumbnails.totalBytes();
            }
            @Override public void onStartNewScan(String roomName) {
                ar.clearScanAnchors();
                visual.begin(null, roomName);
                navigateToTab(TAB_AR);
                Toast.makeText(MainActivity.this, "请缓慢移动并环顾“" + roomName + "”", Toast.LENGTH_SHORT).show();
            }
            @Override public void onRescanMap(SpatialMap existing) {
                ar.clearScanAnchors();
                visual.begin(existing, existing.name());
                navigateToTab(TAB_AR);
                Toast.makeText(MainActivity.this, "正在更新“" + existing.name() + "”的空间记忆", Toast.LENGTH_SHORT).show();
            }
            @Override public void onSelectMap(SpatialMap map) {
                visual.select(map);
                Toast.makeText(MainActivity.this, "已切换至“" + map.name() + "”", Toast.LENGTH_SHORT).show();
                minePage.render();
            }
            @Override public void onSelectPerformanceMode(String mode) {
                visual.setPerformanceMode(mode);
                Toast.makeText(MainActivity.this, "已切换为" + UiKit.performanceModeLabel(mode), Toast.LENGTH_SHORT).show();
            }
            @Override public void onCleanCache() { cleanOrphanedStorage(); }
            @Override public void onExportBackup() { exportBackupToFile(); }
            @Override public void onImportBackup() { importBackupFromFile(); }
            @Override public void onRestoreLocation(String locationId) { model.restore(locationId); }
            @Override public void onRequestCameraPermission() {
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            }
        });
        minePage.view().setVisibility(View.GONE);
        pages.addView(minePage.view(), new FrameLayout.LayoutParams(-1, -1));

        root.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1.0f));

        bottomNav = new BottomNavigationView(this);
        bottomNav.getMenu().add(0, TAB_LIST, 0, "找东西").setIcon(android.R.drawable.ic_menu_search);
        bottomNav.getMenu().add(0, TAB_AR, 1, "AR").setIcon(android.R.drawable.ic_menu_camera);
        bottomNav.getMenu().add(0, TAB_MINE, 2, "我的").setIcon(android.R.drawable.ic_menu_manage);
        bottomNav.setOnItemSelectedListener(item -> {
            switchTabInternal(item.getItemId());
            return true;
        });
        root.addView(bottomNav, new LinearLayout.LayoutParams(-1, UiKit.dp(this, 72)));

        setContentView(root);
    }

    private void setupCallbacks() {
        ar.setStatusListener((statusText, trackingState) -> runOnUiThread(() ->
                arPage.updateHud(statusText, trackingState, poseService.latest(), poseService.signalLevel(),
                        visual.scanning(), visual.hasActiveMap(), visual.activeMapName(), visual.scanGuidance())));
        ar.setProjectionListener((proj, w, h, depth) -> runOnUiThread(() ->
                arPage.updateFrame(poseService.latest(), proj, depth)));
    }

    private void navigateToTab(int tabId) {
        if (bottomNav.getSelectedItemId() != tabId) {
            bottomNav.setSelectedItemId(tabId);
        } else {
            switchTabInternal(tabId);
        }
    }

    private void switchTabInternal(int tabIndex) {
        currentTab = tabIndex;
        if (tabIndex == TAB_AR) {
            listPage.view().setVisibility(View.GONE);
            minePage.view().setVisibility(View.GONE);
            arPage.view().setVisibility(View.VISIBLE);
            resumeArIfPermitted();
        } else {
            ar.pause();
            arPage.view().setVisibility(View.GONE);
            if (tabIndex == TAB_LIST) {
                minePage.view().setVisibility(View.GONE);
                listPage.view().setVisibility(View.VISIBLE);
                listPage.render(model.state().getValue());
            } else if (tabIndex == TAB_MINE) {
                listPage.view().setVisibility(View.GONE);
                minePage.view().setVisibility(View.VISIBLE);
                minePage.render();
            }
        }
    }

    private void resumeArIfPermitted() {
        boolean granted = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        arPage.setCameraPermissionGranted(granted);
        if (!granted) return;
        try {
            ar.resume();
        } catch (Exception e) {
            Toast.makeText(this, "相机启动失败，请稍后重试", Toast.LENGTH_SHORT).show();
        }
    }

    private void startNavigateOrRelocate(Location loc) {
        if (loc == null) return;
        // 若地点关联了特定房间且当前活动房间不同，自动切换过去
        if (loc.mapId != null && !loc.mapId.equals(visual.activeMapId())) {
            AppViewModel.UiState state = model.state().getValue();
            if (state != null) {
                for (SpatialMap m : state.data().maps()) {
                    if (loc.mapId.equals(m.id())) {
                        visual.select(m);
                        break;
                    }
                }
            }
        }
        if (loc.status != Location.Status.LOCATED || loc.mapFromLocation == null) {
            Toast.makeText(this, "请将准心对准“" + loc.name + "”完成位置标注", Toast.LENGTH_SHORT).show();
            arPage.setPendingRelocateLocation(loc);
            navigateToTab(TAB_AR);
            return;
        }
        arPage.setNavigatingTarget(loc);
        navigateToTab(TAB_AR);
    }

    private void openLocationDetails(Location location, List<Item> items) {
        AppViewModel.UiState state = model.state().getValue();
        List<Location> allLocs = state != null ? state.data().locations() : List.of();
        List<SpatialMap> allMaps = state != null ? state.data().maps() : List.of();
        List<ItemEvent> allEvents = state != null ? state.data().events() : List.of();
        CatalogDialogs.showLocationDetails(this, location, items, allLocs, allMaps, allEvents, graph.thumbnails,
                new CatalogDialogs.DetailCallbacks() {
                    @Override public void onNavigate(Location loc) { startNavigateOrRelocate(loc); }
                    @Override public void onEditLocation(Location loc) {
                        CatalogDialogs.showEditLocation(MainActivity.this, loc, (name, note) -> model.editLocation(loc.id, name, note));
                    }
                    @Override public void onRelocateInAr(Location loc) {
                        arPage.setPendingRelocateLocation(loc);
                        navigateToTab(TAB_AR);
                    }
                    @Override public void onAddItem(String locationId) {
                        CatalogDialogs.showAddItem(MainActivity.this, (name, note) -> model.addItem(locationId, name, note));
                    }
                    @Override public void onToggleItem(Item item) { model.toggleItem(item.id()); }
                    @Override public void onEditItem(Item item) {
                        CatalogDialogs.showEditItem(MainActivity.this, item, (name, note) -> model.updateItem(item.id(), name, note));
                    }
                    @Override public void onMoveItem(Item item, String targetLocationId) {
                        model.moveItem(item.id(), targetLocationId);
                        Toast.makeText(MainActivity.this, "已移至新地点", Toast.LENGTH_SHORT).show();
                    }
                    @Override public void onDeleteItem(Item item) {
                        model.deleteItem(item.id());
                        Toast.makeText(MainActivity.this, "已移除“" + item.name() + "”", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    /** 一步随手记录：自动抓拍当前实景封面，空间就绪时同时绑定 3D 坐标，未建图时也能立即留存实景照片。 */
    private void quickCaptureAtCrosshair() {
        final AbsolutePoseService.Snapshot snap = poseService.latest();
        final boolean spaceReady = snap != null && ("TRACKING".equals(snap.status()) || "LOCALIZED".equals(snap.status()));
        final double[] targetPose;
        if (spaceReady) {
            double depth = Math.max(0.3, Math.min(6.0, ar.crosshairDepthM()));
            Transform camFromTarget = Transform.from(new float[]{0f, 0f, (float) -depth}, new float[]{0f, 0f, 0f, 1f});
            targetPose = new Transform(snap.mapFromCamera()).times(camFromTarget).m;
        } else {
            targetPose = null;
        }

        // 先抓拍当前实景缩略图，再弹出一步录入框
        ar.captureThumbnail(jpegBytes -> runOnUiThread(() -> {
            String coverUri = jpegBytes != null ? graph.thumbnails.save(UUID.randomUUID().toString(), jpegBytes) : null;
            CatalogDialogs.showQuickCapture(this, spaceReady, (locName, locNote, itemName, itemNote) ->
                    model.quickCapture(locName, locNote, coverUri, itemName, itemNote,
                            spaceReady ? snap : null, targetPose, () -> {
                                String msg = itemName.isBlank()
                                        ? "已记住“" + locName + "”"
                                        : "已记住“" + itemName + "”在“" + locName + "”";
                                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                            }));
        }));
    }

    private void relocateExistingAtCrosshair(Location existing) {
        AbsolutePoseService.Snapshot snap = poseService.latest();
        boolean poseReady = snap != null && ("TRACKING".equals(snap.status()) || "LOCALIZED".equals(snap.status()));
        if (!poseReady) {
            Toast.makeText(this, "请先环顾房间等待识别就绪，或先建立房间空间记忆", Toast.LENGTH_LONG).show();
            return;
        }
        double depth = Math.max(0.3, Math.min(6.0, ar.crosshairDepthM()));
        Transform camFromTarget = Transform.from(new float[]{0f, 0f, (float) -depth}, new float[]{0f, 0f, 0f, 1f});
        Transform mapFromTarget = new Transform(snap.mapFromCamera()).times(camFromTarget);

        ar.captureThumbnail(jpegBytes -> runOnUiThread(() -> {
            String coverUri = jpegBytes != null ? graph.thumbnails.save(existing.id, jpegBytes) : null;
            model.locateWithCover(existing.id, existing.name, existing.metadata, coverUri, snap, mapFromTarget.m, () -> {
                arPage.setPendingRelocateLocation(null);
                Toast.makeText(this, "已更新“" + existing.name() + "”的空间位置", Toast.LENGTH_SHORT).show();
            });
        }));
    }

    private void finishMapScan() {
        Toast.makeText(this, "正在整理房间空间记忆，请稍候…", Toast.LENGTH_SHORT).show();
        ar.collectScanAnchorPoses(anchorPoses ->
                visual.finish(anchorPoses, null,
                        savedMap -> runOnUiThread(() -> {
                            ar.clearScanAnchors();
                            model.saveMap(savedMap, () -> {
                                pruneUnusedAssetsAsync();
                                Toast.makeText(this, "“" + savedMap.name() + "”空间记忆已建立，现在可以标注收纳位置了", Toast.LENGTH_LONG).show();
                            });
                        }),
                        err -> runOnUiThread(() -> Toast.makeText(this, err, Toast.LENGTH_LONG).show())));
    }

    private void cleanOrphanedStorage() {
        AppViewModel.UiState state = model.state().getValue();
        if (state == null) return;
        new Thread(() -> {
            Set<String> activeMapAssets = new HashSet<>();
            for (SpatialMap m : state.data().maps()) {
                if (m.assetPath() != null) activeMapAssets.add(m.assetPath());
            }
            Set<String> activeThumbs = new HashSet<>();
            for (Location l : state.data().locations()) {
                if (l.coverImageUri != null) activeThumbs.add(l.coverImageUri);
            }
            int removedMaps = graph.maps.pruneOrphanedAssets(activeMapAssets);
            int removedThumbs = graph.thumbnails.pruneOrphaned(activeThumbs);
            runOnUiThread(() -> {
                Toast.makeText(this,
                        (removedMaps + removedThumbs) > 0
                                ? "已清理 " + (removedMaps + removedThumbs) + " 个冗余文件"
                                : "存储空间很整洁，暂无可清理冗余",
                        Toast.LENGTH_SHORT).show();
                minePage.render();
            });
        }).start();
    }

    private void pruneUnusedAssetsAsync() {
        AppViewModel.UiState state = model.state().getValue();
        if (state == null) return;
        new Thread(() -> {
            Set<String> activeMapAssets = new HashSet<>();
            for (SpatialMap m : state.data().maps()) {
                if (m.assetPath() != null) activeMapAssets.add(m.assetPath());
            }
            graph.maps.pruneOrphanedAssets(activeMapAssets);
        }).start();
    }

    private File backupFile() {
        File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        return new File(dir, "arfind-backup.json");
    }

    private void exportBackupToFile() {
        AppViewModel.UiState state = model.state().getValue();
        if (state == null) return;
        new Thread(() -> {
            try {
                String json = CatalogBackup.exportJson(state.data());
                File out = backupFile();
                Files.writeString(out.toPath(), json, StandardCharsets.UTF_8);
                runOnUiThread(() -> Toast.makeText(this, "备份已导出至：" + out.getName(), Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "导出失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void importBackupFromFile() {
        new Thread(() -> {
            try {
                File in = backupFile();
                if (!in.isFile()) {
                    runOnUiThread(() -> Toast.makeText(this, "未找到本地备份文件（arfind-backup.json）", Toast.LENGTH_LONG).show());
                    return;
                }
                String raw = Files.readString(in.toPath(), StandardCharsets.UTF_8);
                CatalogBackup.BackupData parsed = CatalogBackup.parseJson(raw);
                runOnUiThread(() -> model.importBackup(parsed, () ->
                        Toast.makeText(this, "已恢复 " + parsed.locations().size() + " 个地点与 "
                                + parsed.items().size() + " 件物品", Toast.LENGTH_LONG).show()));
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "恢复失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            arPage.setCameraPermissionGranted(granted);
            if (granted && currentTab == TAB_AR) {
                resumeArIfPermitted();
            }
            if (currentTab == TAB_MINE) minePage.render();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (currentTab == TAB_AR) resumeArIfPermitted();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (ar != null) ar.pause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (ar != null) ar.destroy();
        if (poseService != null) poseService.stop();
        if (visual != null) visual.close();
    }
}
