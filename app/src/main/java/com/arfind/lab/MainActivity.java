package com.arfind.lab;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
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
import com.arfind.lab.data.ExperimentMapAdapter;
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
import com.arfind.lab.vision.LightGlueEngine;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.color.DynamicColors;
import java.util.List;

/**
 * 应用主壳层 Activity：协调三级导航、生命周期、权限与网络状态，并将界面委托给 com.arfind.lab.ui 分层视图。
 */
public final class MainActivity extends AppCompatActivity {
    private static final int REQ_CAMERA = 42;
    private static final int TAB_LIST = 1, TAB_AR = 2, TAB_MINE = 3;

    private AppViewModel model;
    private AbsolutePoseService poseService;
    private ArSessionController ar;
    private VisualCoordinator visual;

    private BottomNavigationView bottomNav;
    private ListPageView listPage;
    private ArPageView arPage;
    private MinePageView minePage;

    private int currentTab = TAB_LIST;
    private boolean offline;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        DynamicColors.applyToActivityIfAvailable(this);

        AppGraph graph = AppGraph.get(this);
        poseService = new AbsolutePoseService();
        poseService.start();

        model = new ViewModelProvider(this, new AppViewModel.Factory(graph.catalog)).get(AppViewModel.class);
        visual = new VisualCoordinator(this, graph.maps, poseService);
        ar = new ArSessionController(this);
        ar.setPoseService(poseService);
        ar.setVisualCoordinator(visual);

        buildShell();
        setupCallbacks();
        setupNetworkMonitor();

        model.state().observe(this, s -> {
            if (s != null) {
                listPage.render(s);
                arPage.setCatalogState(s);
                if (currentTab == TAB_MINE) minePage.render();
            }
        });
    }

    private void buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(248, 249, 250));

        FrameLayout pages = new FrameLayout(this);

        listPage = new ListPageView(this, new ListPageView.Listener() {
            @Override public void onQueryChanged(String query) { model.setQuery(query); }
            @Override public void onFilterChanged(String filter) { model.setFilter(filter); }
            @Override public void onViewModeChanged(String mode) { model.setView(mode); }
            @Override public void onCreateLocation() {
                CatalogDialogs.showCreateLocation(MainActivity.this, "新建地点",
                        (name, note) -> model.createLocation(name, note));
            }
            @Override public void onRefresh() { model.refresh(); }
            @Override public void onOpenDetails(Location location, List<Item> items) { openLocationDetails(location, items); }
            @Override public void onAddItem(String locationId) {
                CatalogDialogs.showAddItem(MainActivity.this, (name, note) -> model.addItem(locationId, name, note));
            }
            @Override public void onToggleItem(Item item) {
                boolean wasTaken = "TAKEN".equals(item.status());
                model.toggleItem(item.id());
                Toast.makeText(MainActivity.this, item.name() + (wasTaken ? " 已归还" : " 已取用"), Toast.LENGTH_SHORT).show();
            }
            @Override public void onArchiveLocation(Location location) { model.archive(location.id); }
        });
        pages.addView(listPage.view(), new FrameLayout.LayoutParams(-1, -1));

        arPage = new ArPageView(this, ar.createView(), new ArPageView.Listener() {
            @Override public void onCreateAtCrosshair() { createOrRelocateAtCrosshair(null); }
            @Override public void onRelocateAtCrosshair(Location target) { createOrRelocateAtCrosshair(target); }
            @Override public void onStartNavigation(Location target) {
                if (target.status != Location.Status.LOCATED || target.mapFromLocation == null) {
                    Toast.makeText(MainActivity.this, "该地点尚未定位，请先在 AR 中定位", Toast.LENGTH_SHORT).show();
                    return;
                }
                arPage.setNavigatingTarget(target);
            }
            @Override public void onStopNavigation() { arPage.setNavigatingTarget(null); }
            @Override public void onOpenLocationDetails(Location location, List<Item> items) { openLocationDetails(location, items); }
            @Override public void onAddItem(String locationId) {
                CatalogDialogs.showAddItem(MainActivity.this, (name, note) -> model.addItem(locationId, name, note));
            }
            @Override public void onToggleItem(Item item) { model.toggleItem(item.id()); }
            @Override public void onFinishScan() { finishMapScan(); }
            @Override public void onCancelScan() {
                visual.cancelScan();
                ar.clearScanAnchors();
                Toast.makeText(MainActivity.this, "已取消扫描", Toast.LENGTH_SHORT).show();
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
            @Override public AbsolutePoseService poseService() { return poseService; }
            @Override public LightGlueEngine.Backend currentBackend() { return visual.backend(); }
            @Override public boolean isOffline() { return offline; }
            @Override public List<ExperimentMapAdapter.ReadOnlyMapInfo> discoverExperimentMaps() {
                return AppGraph.get(MainActivity.this).experimentMaps.discover();
            }
            @Override public void onStartNewScan(String mapName) {
                ar.clearScanAnchors();
                visual.begin(null, mapName);
                navigateToTab(TAB_AR);
                Toast.makeText(MainActivity.this, "已开始扫描“" + mapName + "”，请缓慢横向移动镜头", Toast.LENGTH_SHORT).show();
            }
            @Override public void onRescanMap(SpatialMap existing) {
                ar.clearScanAnchors();
                visual.begin(existing, existing.name());
                navigateToTab(TAB_AR);
                Toast.makeText(MainActivity.this, "正在重扫“" + existing.name() + "”升级至 v" + (existing.coordinateVersion() + 1), Toast.LENGTH_SHORT).show();
            }
            @Override public void onResetPoseReference() {
                poseService.resetReference();
                Toast.makeText(MainActivity.this, "已重置空间位姿参考", Toast.LENGTH_SHORT).show();
            }
            @Override public void onSelectMap(SpatialMap map) {
                visual.select(map);
                Toast.makeText(MainActivity.this, "已切换活动地图：" + map.name() + " (v" + map.coordinateVersion() + ")", Toast.LENGTH_SHORT).show();
            }
            @Override public void onImportExperimentMap(ExperimentMapAdapter.ReadOnlyMapInfo info) {
                new Thread(() -> {
                    try {
                        SpatialMap imported = AppGraph.get(MainActivity.this).experimentMaps.importReadOnly(info.file(), null);
                        runOnUiThread(() -> model.saveMap(imported, () -> {
                            visual.select(imported);
                            Toast.makeText(MainActivity.this, "已只读导入实验地图：" + imported.name(), Toast.LENGTH_SHORT).show();
                        }));
                    } catch (Exception e) {
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, "导入失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
                    }
                }).start();
            }
            @Override public void onHostCloudAnchor(SpatialMap map) {
                if (offline) {
                    Toast.makeText(MainActivity.this, "当前离线，无法托管 Cloud Anchor", Toast.LENGTH_SHORT).show();
                    return;
                }
                ar.hostCloudAnchor(new ArSessionController.CloudAnchorCallback() {
                    @Override public void onSuccess(String cloudId) {
                        SpatialMap updated = new SpatialMap(map.id(), map.name(), map.coordinateVersion(),
                                map.keyframes(), map.points(), map.quality(), map.assetPath(), cloudId,
                                map.createdAt(), System.currentTimeMillis());
                        runOnUiThread(() -> model.saveMap(updated, () ->
                                Toast.makeText(MainActivity.this, "Cloud Anchor 托管成功", Toast.LENGTH_SHORT).show()));
                    }
                    @Override public void onError(String message) {
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
                    }
                });
            }
            @Override public void onResolveCloudAnchor(SpatialMap map) {
                if (offline) {
                    Toast.makeText(MainActivity.this, "当前离线，无法解析 Cloud Anchor", Toast.LENGTH_SHORT).show();
                    return;
                }
                visual.select(map);
                navigateToTab(TAB_AR);
                ar.resolveCloudAnchor(map.cloudAnchorId(), new ArSessionController.CloudAnchorCallback() {
                    @Override public void onSuccess(String cloudId) {
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, "Cloud Anchor 解析成功，位姿已对齐", Toast.LENGTH_SHORT).show());
                    }
                    @Override public void onError(String message) {
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
                    }
                });
            }
            @Override public void onRequestCameraPermission() {
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            }
            @Override public void onRefreshStorage() {
                model.refresh();
                Toast.makeText(MainActivity.this, "本地存储缓存已刷新", Toast.LENGTH_SHORT).show();
            }
            @Override public void onRestoreLocation(String locationId) { model.restore(locationId); }
            @Override public void onSelectBackend(LightGlueEngine.Backend backend) {
                visual.setBackend(backend);
                Toast.makeText(MainActivity.this, "推理后端已切换为 " + backend.name(), Toast.LENGTH_SHORT).show();
            }
        });
        minePage.view().setVisibility(View.GONE);
        pages.addView(minePage.view(), new FrameLayout.LayoutParams(-1, -1));

        root.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1.0f));

        bottomNav = new BottomNavigationView(this);
        bottomNav.getMenu().add(0, TAB_LIST, 0, "列表").setIcon(android.R.drawable.ic_menu_sort_by_size);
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
                arPage.updateHud(statusText, trackingState, poseService.latest(), visual.scanning(), visual.status())));
        ar.setProjectionListener((proj, w, h, depth) -> runOnUiThread(() ->
                arPage.updateFrame(poseService.latest(), proj, depth)));
    }

    private void setupNetworkMonitor() {
        connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        updateOfflineState(checkOffline());
        if (connectivityManager != null) {
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(@NonNull Network network) { runOnUiThread(() -> updateOfflineState(false)); }
                @Override public void onLost(@NonNull Network network) { runOnUiThread(() -> updateOfflineState(checkOffline())); }
            };
            try {
                connectivityManager.registerDefaultNetworkCallback(networkCallback);
            } catch (Exception ignored) {}
        }
    }

    private boolean checkOffline() {
        if (connectivityManager == null) return false;
        Network active = connectivityManager.getActiveNetwork();
        if (active == null) return true;
        NetworkCapabilities caps = connectivityManager.getNetworkCapabilities(active);
        return caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    private void updateOfflineState(boolean isOffline) {
        this.offline = isOffline;
        listPage.setOffline(isOffline);
        arPage.setOffline(isOffline);
        if (currentTab == TAB_MINE) minePage.render();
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
            Toast.makeText(this, "AR 初始化失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void openLocationDetails(Location location, List<Item> items) {
        AppViewModel.UiState state = model.state().getValue();
        List<Location> allLocs = state != null ? state.data().locations() : List.of();
        List<ItemEvent> allEvents = state != null ? state.data().events() : List.of();
        CatalogDialogs.showLocationDetails(this, location, items, allLocs, allEvents, new CatalogDialogs.DetailCallbacks() {
            @Override public void onNavigate(Location loc) {
                if (loc.status != Location.Status.LOCATED || loc.mapFromLocation == null) {
                    Toast.makeText(MainActivity.this, "该地点尚未定位，已为您切换至 AR 准心定位模式", Toast.LENGTH_SHORT).show();
                    arPage.setPendingRelocateLocation(loc);
                    navigateToTab(TAB_AR);
                    return;
                }
                arPage.setNavigatingTarget(loc);
                navigateToTab(TAB_AR);
            }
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
                Toast.makeText(MainActivity.this, "已移动“" + item.name() + "”", Toast.LENGTH_SHORT).show();
            }
            @Override public void onDeleteItem(Item item) {
                model.deleteItem(item.id());
                Toast.makeText(MainActivity.this, "已删除“" + item.name() + "”", Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** 在准心前方估计深度处计算地图坐标位姿，并创建新地点或更新已有地点的空间定位。 */
    private void createOrRelocateAtCrosshair(Location existingOrNull) {
        AbsolutePoseService.Snapshot snap = poseService.latest();
        boolean poseReady = snap != null && ("TRACKING".equals(snap.status()) || "LOCALIZED".equals(snap.status()));
        if (!poseReady) {
            Toast.makeText(this, "请先选择地图并等待视觉/空间位姿对齐后再定位", Toast.LENGTH_LONG).show();
            return;
        }
        // 在相机坐标系正前方 -Z 方向放置准心目标点
        double depth = Math.max(0.3, Math.min(6.0, ar.crosshairDepthM()));
        Transform camFromTarget = Transform.from(new float[]{0f, 0f, (float) -depth}, new float[]{0f, 0f, 0f, 1f});
        Transform mapFromTarget = new Transform(snap.mapFromCamera()).times(camFromTarget);

        if (existingOrNull != null) {
            model.locate(existingOrNull.id, existingOrNull.name, existingOrNull.metadata, snap, mapFromTarget.m, () -> {
                arPage.setPendingRelocateLocation(null);
                Toast.makeText(this, "已更新“" + existingOrNull.name + "”的空间定位", Toast.LENGTH_SHORT).show();
            });
        } else {
            CatalogDialogs.showCreateLocation(this, "在准心处创建地点", (name, note) ->
                    model.locate(null, name, note, snap, mapFromTarget.m, () ->
                            Toast.makeText(this, "已创建并定位“" + name + "”", Toast.LENGTH_SHORT).show()));
        }
    }

    private void finishMapScan() {
        Toast.makeText(this, "正在优化关键帧与空间点云，请稍候…", Toast.LENGTH_SHORT).show();
        ar.collectScanAnchorPoses(anchorPoses ->
                visual.finish(anchorPoses, null,
                        savedMap -> runOnUiThread(() -> {
                            ar.clearScanAnchors();
                            model.saveMap(savedMap, () ->
                                    Toast.makeText(this, "地图“" + savedMap.name() + "”(v" + savedMap.coordinateVersion() + ") 保存成功", Toast.LENGTH_LONG).show());
                        }),
                        err -> runOnUiThread(() -> Toast.makeText(this, err, Toast.LENGTH_LONG).show())));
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
        if (connectivityManager != null && networkCallback != null) {
            try { connectivityManager.unregisterNetworkCallback(networkCallback); } catch (Exception ignored) {}
        }
        if (ar != null) ar.destroy();
        if (poseService != null) poseService.stop();
        if (visual != null) visual.close();
    }
}
