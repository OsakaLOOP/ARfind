package com.arfind.lab.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.opengl.GLSurfaceView;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import com.arfind.lab.domain.Item;
import com.arfind.lab.domain.Location;
import com.arfind.lab.feature.AppViewModel;
import com.arfind.lab.spatial.AbsolutePoseService;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.ar.core.TrackingState;
import java.util.*;

/**
 * AR 顶级页面：以相机为主要内容，叠加地点实体与导航箭头、中央准心交互、
 * 扫描控制条、权限引导状态，以及位于底部导航栏上方、具有最小收纳状态的 BottomSheet。
 */
public final class ArPageView {
    public interface Listener {
        void onCreateAtCrosshair();
        void onRelocateAtCrosshair(Location target);
        void onStartNavigation(Location target);
        void onStopNavigation();
        void onOpenLocationDetails(Location location, List<Item> items);
        void onAddItem(String locationId);
        void onToggleItem(Item item);
        void onFinishScan();
        void onCancelScan();
        void onRequestCameraPermission();
        void onOpenAppSettings();
    }

    private final Context context;
    private final Listener listener;
    private final FrameLayout root;
    private final ArOverlayView overlay;

    // 顶部 HUD 与扫描条
    private final TextView statusText;
    private final TextView poseText;
    private final TextView offlineTag;
    private final MaterialCardView scanCard;
    private final TextView scanInfoText;

    // 权限引导空态
    private final LinearLayout permissionOverlay;

    // BottomSheet（位于底部导航栏上方，支持最小收纳与展开态）
    private final BottomSheetBehavior<LinearLayout> sheetBehavior;
    private final TextView sheetTitle;
    private final TextView sheetSubtitle;
    private final MaterialButton primaryActionBtn;
    private final MaterialButton secondaryActionBtn;
    private final LinearLayout sheetExpandedContent;

    private AppViewModel.UiState latestUiState;
    private Location focusedLocation;
    private double focusedDistance = Double.NaN;
    private Location navigatingLocation;
    private Location pendingRelocateLocation;
    private double crosshairDepthM = 1.0;

    public ArPageView(Context context, GLSurfaceView cameraView, Listener listener) {
        this.context = context;
        this.listener = listener;

        root = new FrameLayout(context);
        root.setBackgroundColor(Color.BLACK);

        // 1. 全屏相机表面
        root.addView(cameraView, new FrameLayout.LayoutParams(-1, -1));

        // 2. 地点实体投影、准心与导航箭头叠加层
        overlay = new ArOverlayView(context);
        overlay.setFocusListener((loc, dist) -> {
            focusedLocation = loc;
            focusedDistance = dist;
            refreshBottomSheet();
        });
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        // 3. 顶部紧凑 HUD 状态卡片 + 扫描建图控制栏
        LinearLayout topStack = new LinearLayout(context);
        topStack.setOrientation(LinearLayout.VERTICAL);

        MaterialCardView hudCard = new MaterialCardView(context);
        hudCard.setCardBackgroundColor(Color.argb(205, 22, 26, 30));
        hudCard.setRadius(UiKit.dp(context, 12));
        hudCard.setStrokeColor(Color.argb(75, 255, 255, 255));
        hudCard.setStrokeWidth(UiKit.dp(context, 1));

        LinearLayout hudBox = new LinearLayout(context);
        hudBox.setOrientation(LinearLayout.VERTICAL);
        hudBox.setPadding(UiKit.dp(context, 14), UiKit.dp(context, 10), UiKit.dp(context, 14), UiKit.dp(context, 10));

        LinearLayout statusRow = UiKit.row(context);
        statusText = UiKit.text(context, "● ARCore 会话就绪", 14);
        statusText.setTextColor(Color.rgb(130, 220, 130));
        statusText.setTypeface(Typeface.DEFAULT_BOLD);
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, -2, 1f));

        offlineTag = UiKit.text(context, "离线", 11);
        offlineTag.setTextColor(Color.rgb(255, 210, 120));
        offlineTag.setBackgroundColor(Color.argb(180, 120, 65, 10));
        offlineTag.setPadding(UiKit.dp(context, 8), UiKit.dp(context, 2), UiKit.dp(context, 8), UiKit.dp(context, 2));
        offlineTag.setVisibility(View.GONE);
        statusRow.addView(offlineTag);
        hudBox.addView(statusRow);

        poseText = UiKit.text(context, "空间位姿服务：等待地图对齐或开始扫描", 12);
        poseText.setTextColor(Color.rgb(205, 212, 220));
        hudBox.addView(poseText);

        hudCard.addView(hudBox);
        topStack.addView(hudCard, new LinearLayout.LayoutParams(-1, -2));

        // 扫描控制条（仅在扫描建图期间显示）
        scanCard = new MaterialCardView(context);
        scanCard.setCardBackgroundColor(Color.argb(225, 18, 52, 92));
        scanCard.setRadius(UiKit.dp(context, 12));
        scanCard.setStrokeColor(Color.rgb(90, 175, 255));
        scanCard.setStrokeWidth(UiKit.dp(context, 1));
        scanCard.setVisibility(View.GONE);

        LinearLayout scanBox = new LinearLayout(context);
        scanBox.setOrientation(LinearLayout.VERTICAL);
        scanBox.setPadding(UiKit.dp(context, 14), UiKit.dp(context, 10), UiKit.dp(context, 14), UiKit.dp(context, 10));

        scanInfoText = UiKit.text(context, "扫描建图中…", 13);
        scanInfoText.setTextColor(Color.WHITE);
        scanInfoText.setTypeface(Typeface.DEFAULT_BOLD);
        scanBox.addView(scanInfoText);

        LinearLayout scanActions = UiKit.row(context);
        MaterialButton finishScanBtn = new MaterialButton(context);
        finishScanBtn.setText("完成并保存地图");
        finishScanBtn.setTextSize(12);
        finishScanBtn.setOnClickListener(v -> listener.onFinishScan());
        scanActions.addView(finishScanBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 38), 1f));

        MaterialButton cancelScanBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
        cancelScanBtn.setText("取消");
        cancelScanBtn.setTextColor(Color.rgb(255, 190, 190));
        cancelScanBtn.setTextSize(12);
        cancelScanBtn.setOnClickListener(v -> listener.onCancelScan());
        scanActions.addView(cancelScanBtn, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 38)));
        scanBox.addView(scanActions);

        scanCard.addView(scanBox);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(-1, -2);
        scLp.setMargins(0, UiKit.dp(context, 8), 0, 0);
        topStack.addView(scanCard, scLp);

        FrameLayout.LayoutParams topParams = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        topParams.setMargins(UiKit.dp(context, 14), UiKit.dp(context, 16), UiKit.dp(context, 14), 0);
        root.addView(topStack, topParams);

        // 4. 底部导航栏上方的可拖拽 BottomSheet（最小收纳态 + 展开详情态）
        CoordinatorLayout coordinator = new CoordinatorLayout(context);
        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackgroundColor(Color.argb(244, 250, 251, 252));
        sheet.setPadding(UiKit.dp(context, 16), UiKit.dp(context, 8), UiKit.dp(context, 16), UiKit.dp(context, 14));
        sheet.setElevation(UiKit.dp(context, 8));

        // 拖拽把手
        View handle = new View(context);
        handle.setBackgroundColor(Color.rgb(195, 200, 206));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(UiKit.dp(context, 36), UiKit.dp(context, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.setMargins(0, UiKit.dp(context, 2), 0, UiKit.dp(context, 8));
        sheet.addView(handle, handleLp);

        // 最小收纳态头部（始终可见）：准心上下文 + 快捷操作
        LinearLayout peekHeader = new LinearLayout(context);
        peekHeader.setOrientation(LinearLayout.VERTICAL);
        sheetTitle = UiKit.text(context, "对准收纳地点以查看、创建或导航", 15);
        sheetTitle.setTypeface(Typeface.DEFAULT_BOLD);
        peekHeader.addView(sheetTitle);

        sheetSubtitle = UiKit.text(context, "上滑展开地点详情与快捷重定位列表", 12);
        sheetSubtitle.setTextColor(Color.rgb(100, 108, 118));
        peekHeader.addView(sheetSubtitle);

        LinearLayout quickRow = UiKit.row(context);
        primaryActionBtn = new MaterialButton(context);
        primaryActionBtn.setText("在准心处创建地点");
        primaryActionBtn.setTextSize(12);
        primaryActionBtn.setOnClickListener(v -> onPrimaryActionClicked());
        quickRow.addView(primaryActionBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 40), 1f));

        secondaryActionBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        secondaryActionBtn.setText("展开详情");
        secondaryActionBtn.setTextSize(12);
        secondaryActionBtn.setOnClickListener(v -> onSecondaryActionClicked());
        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(0, UiKit.dp(context, 40), 1f);
        secLp.setMargins(UiKit.dp(context, 8), 0, 0, 0);
        quickRow.addView(secondaryActionBtn, secLp);
        peekHeader.addView(quickRow);
        sheet.addView(peekHeader);

        // 展开态内容区（地点详情、物品列表或待定位/附近地点快捷入口）
        ScrollView expandedScroll = new ScrollView(context);
        sheetExpandedContent = new LinearLayout(context);
        sheetExpandedContent.setOrientation(LinearLayout.VERTICAL);
        sheetExpandedContent.setPadding(0, UiKit.dp(context, 8), 0, UiKit.dp(context, 8));
        expandedScroll.addView(sheetExpandedContent);
        sheet.addView(expandedScroll, new LinearLayout.LayoutParams(-1, UiKit.dp(context, 240)));

        CoordinatorLayout.LayoutParams sheetLp = new CoordinatorLayout.LayoutParams(-1, -2);
        sheetBehavior = new BottomSheetBehavior<>();
        sheetBehavior.setPeekHeight(UiKit.dp(context, 122));
        sheetBehavior.setHideable(false);
        sheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
        sheetLp.setBehavior(sheetBehavior);
        coordinator.addView(sheet, sheetLp);

        // 点击拖拽把手在最小收纳态与展开态之间切换
        handle.setOnClickListener(v -> toggleSheetState());
        sheetTitle.setOnClickListener(v -> toggleSheetState());

        root.addView(coordinator, new FrameLayout.LayoutParams(-1, -1));

        // 5. 相机权限缺失引导空态层
        permissionOverlay = new LinearLayout(context);
        permissionOverlay.setOrientation(LinearLayout.VERTICAL);
        permissionOverlay.setGravity(Gravity.CENTER);
        permissionOverlay.setBackgroundColor(Color.rgb(20, 24, 28));
        permissionOverlay.setPadding(UiKit.dp(context, 28), UiKit.dp(context, 28), UiKit.dp(context, 28), UiKit.dp(context, 28));
        permissionOverlay.setVisibility(View.GONE);

        TextView permTitle = UiKit.text(context, "需要相机权限以开启 AR 叠加与定位", 18);
        permTitle.setTextColor(Color.WHITE);
        permTitle.setTypeface(Typeface.DEFAULT_BOLD);
        permTitle.setGravity(Gravity.CENTER);
        permissionOverlay.addView(permTitle);

        TextView permDesc = UiKit.text(context, "ARfind 需要使用相机运行 ARCore 追踪、空间建图与收纳地点叠加导航。", 13);
        permDesc.setTextColor(Color.rgb(190, 198, 206));
        permDesc.setGravity(Gravity.CENTER);
        permDesc.setPadding(0, UiKit.dp(context, 8), 0, UiKit.dp(context, 20));
        permissionOverlay.addView(permDesc);

        MaterialButton grantBtn = new MaterialButton(context);
        grantBtn.setText("授予相机权限");
        grantBtn.setOnClickListener(v -> listener.onRequestCameraPermission());
        permissionOverlay.addView(grantBtn, new LinearLayout.LayoutParams(-1, UiKit.dp(context, 46)));

        MaterialButton settingsBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
        settingsBtn.setText("前往系统设置");
        settingsBtn.setTextColor(Color.rgb(150, 200, 255));
        settingsBtn.setOnClickListener(v -> listener.onOpenAppSettings());
        permissionOverlay.addView(settingsBtn);

        root.addView(permissionOverlay, new FrameLayout.LayoutParams(-1, -1));
    }

    public View view() { return root; }

    public void setOffline(boolean offline) {
        offlineTag.setVisibility(offline ? View.VISIBLE : View.GONE);
    }

    public void setCameraPermissionGranted(boolean granted) {
        permissionOverlay.setVisibility(granted ? View.GONE : View.VISIBLE);
    }

    public void setCatalogState(AppViewModel.UiState state) {
        this.latestUiState = state;
        if (state != null) {
            overlay.setLocations(state.data().locations());
            // 同步更新正在导航或聚焦的地点引用
            if (navigatingLocation != null) {
                navigatingLocation = findById(state.data().locations(), navigatingLocation.id);
                overlay.setNavigatingTarget(navigatingLocation);
            }
            if (pendingRelocateLocation != null) {
                pendingRelocateLocation = findById(state.data().locations(), pendingRelocateLocation.id);
            }
        }
        refreshBottomSheet();
    }

    public void setNavigatingTarget(Location target) {
        this.navigatingLocation = target;
        overlay.setNavigatingTarget(target);
        refreshBottomSheet();
    }

    public void setPendingRelocateLocation(Location target) {
        this.pendingRelocateLocation = target;
        refreshBottomSheet();
    }

    public Location pendingRelocateLocation() { return pendingRelocateLocation; }

    public void updateFrame(AbsolutePoseService.Snapshot snap, float[] projMatrix, double depthM) {
        this.crosshairDepthM = depthM;
        overlay.updateFrame(snap, projMatrix);
    }

    public void updateHud(String trackingDesc, TrackingState state, AbsolutePoseService.Snapshot snap,
                          boolean scanning, String visualStatus) {
        statusText.setText("● " + trackingDesc);
        if (state == TrackingState.TRACKING) {
            statusText.setTextColor(Color.rgb(100, 220, 130));
        } else if (state == TrackingState.PAUSED) {
            statusText.setTextColor(Color.rgb(255, 200, 80));
        } else {
            statusText.setTextColor(Color.rgb(240, 100, 100));
        }

        if (snap != null) {
            int conf = (int) Math.round(snap.confidence() * 100);
            poseText.setText("地图 " + (snap.mapId() != null ? snap.mapId().substring(0, Math.min(8, snap.mapId().length())) : "默认")
                    + " · v" + snap.referenceVersion() + " · 置信度 " + conf + "% · " + snap.status());
        } else {
            poseText.setText(visualStatus != null ? visualStatus : "空间位姿服务：等待对齐");
        }

        scanCard.setVisibility(scanning ? View.VISIBLE : View.GONE);
        if (scanning) {
            scanInfoText.setText(visualStatus != null ? visualStatus : "扫描建图中…");
        }
    }

    private void toggleSheetState() {
        int next = sheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED
                ? BottomSheetBehavior.STATE_COLLAPSED
                : BottomSheetBehavior.STATE_EXPANDED;
        sheetBehavior.setState(next);
    }

    private void onPrimaryActionClicked() {
        if (pendingRelocateLocation != null) {
            listener.onRelocateAtCrosshair(pendingRelocateLocation);
            return;
        }
        if (focusedLocation != null) {
            if (navigatingLocation != null && navigatingLocation.id.equals(focusedLocation.id)) {
                listener.onStopNavigation();
            } else {
                listener.onStartNavigation(focusedLocation);
            }
            return;
        }
        listener.onCreateAtCrosshair();
    }

    private void onSecondaryActionClicked() {
        if (pendingRelocateLocation != null) {
            pendingRelocateLocation = null;
            refreshBottomSheet();
            return;
        }
        if (navigatingLocation != null && focusedLocation == null) {
            listener.onStopNavigation();
            return;
        }
        toggleSheetState();
    }

    private void refreshBottomSheet() {
        Location activeLoc = focusedLocation != null ? focusedLocation : navigatingLocation;

        if (pendingRelocateLocation != null) {
            sheetTitle.setText("准备在准心处定位：" + pendingRelocateLocation.name);
            sheetSubtitle.setText("对准真实收纳位置（估计深度 " + UiKit.formatDistance(crosshairDepthM) + "）后点击确认");
            primaryActionBtn.setText("确认定位到此准心");
            secondaryActionBtn.setText("取消定位模式");
        } else if (focusedLocation != null) {
            sheetTitle.setText("准心命中：" + focusedLocation.name + " · " + UiKit.formatDistance(focusedDistance));
            sheetSubtitle.setText(UiKit.statusLabel(focusedLocation) + " · 来源 "
                    + (focusedLocation.poseSource == null ? "未知" : focusedLocation.poseSource) + " · 上滑查看物品");
            boolean isNav = navigatingLocation != null && navigatingLocation.id.equals(focusedLocation.id);
            primaryActionBtn.setText(isNav ? "结束导航" : "导航到此地点");
            secondaryActionBtn.setText(sheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED ? "收起" : "展开详情");
        } else if (navigatingLocation != null) {
            sheetTitle.setText("正在导航：" + navigatingLocation.name);
            sheetSubtitle.setText("请按屏幕方向箭头移动 · 上滑查看该地点物品");
            primaryActionBtn.setText("在准心处新建地点");
            secondaryActionBtn.setText("结束导航");
        } else {
            sheetTitle.setText("准心未命中地点 · 深度 " + UiKit.formatDistance(crosshairDepthM));
            sheetSubtitle.setText("可在此创建已定位地点，或上滑选择待定位/已有地点");
            primaryActionBtn.setText("在准心处创建地点");
            secondaryActionBtn.setText(sheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED ? "收起" : "地点列表");
        }

        // 重建展开态内容
        sheetExpandedContent.removeAllViews();
        if (latestUiState == null) return;

        List<Item> allItems = latestUiState.data().items();
        if (activeLoc != null) {
            List<Item> locItems = new ArrayList<>();
            for (Item it : allItems) if (activeLoc.id.equals(it.locationId())) locItems.add(it);

            TextView info = UiKit.text(context,
                    "质量 " + Math.round(activeLoc.poseConfidence * 100) + "% · 坐标版本 v" + activeLoc.coordinateVersion
                            + " · 来源 " + (activeLoc.poseSource == null ? "未定位" : activeLoc.poseSource), 12);
            info.setTextColor(Color.rgb(90, 96, 104));
            sheetExpandedContent.addView(info);

            LinearLayout ops = UiKit.row(context);
            MaterialButton detailBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            detailBtn.setText("完整详情");
            detailBtn.setTextSize(12);
            detailBtn.setOnClickListener(v -> listener.onOpenLocationDetails(activeLoc, locItems));
            ops.addView(detailBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 36), 1f));

            MaterialButton addItemBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            addItemBtn.setText("添加物品");
            addItemBtn.setTextSize(12);
            addItemBtn.setOnClickListener(v -> listener.onAddItem(activeLoc.id));
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, UiKit.dp(context, 36), 1f);
            aLp.setMargins(UiKit.dp(context, 6), 0, 0, 0);
            ops.addView(addItemBtn, aLp);

            MaterialButton relocBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            relocBtn.setText("重定位");
            relocBtn.setTextSize(12);
            relocBtn.setOnClickListener(v -> {
                pendingRelocateLocation = activeLoc;
                sheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
                refreshBottomSheet();
            });
            ops.addView(relocBtn, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 36)));
            sheetExpandedContent.addView(ops);

            TextView itemsTitle = UiKit.text(context, "收纳物品 (" + locItems.size() + ")", 13);
            itemsTitle.setTypeface(Typeface.DEFAULT_BOLD);
            sheetExpandedContent.addView(itemsTitle);

            if (locItems.isEmpty()) {
                TextView none = UiKit.text(context, "暂无物品", 12);
                none.setTextColor(Color.GRAY);
                sheetExpandedContent.addView(none);
            } else {
                for (Item it : locItems) {
                    LinearLayout row = UiKit.row(context);
                    boolean taken = "TAKEN".equals(it.status());
                    TextView name = UiKit.text(context, (taken ? "[已取用] " : "[在库] ") + it.name(), 13);
                    row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
                    MaterialButton toggle = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
                    toggle.setText(taken ? "归还" : "取用");
                    toggle.setTextSize(11);
                    toggle.setOnClickListener(v -> listener.onToggleItem(it));
                    row.addView(toggle, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 32)));
                    sheetExpandedContent.addView(row);
                }
            }
        } else {
            TextView header = UiKit.text(context, "快捷定位或导航", 13);
            header.setTypeface(Typeface.DEFAULT_BOLD);
            sheetExpandedContent.addView(header);

            int shown = 0;
            for (Location l : latestUiState.data().locations()) {
                if (l.status == Location.Status.ARCHIVED) continue;
                LinearLayout row = UiKit.row(context);
                TextView name = UiKit.text(context, l.name + "（" + UiKit.statusLabel(l) + "）", 13);
                row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));

                MaterialButton action = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
                if (l.status == Location.Status.LOCATED) {
                    action.setText("导航");
                    action.setOnClickListener(v -> {
                        listener.onStartNavigation(l);
                        sheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
                    });
                } else {
                    action.setText("准心定位");
                    action.setOnClickListener(v -> {
                        pendingRelocateLocation = l;
                        sheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
                        refreshBottomSheet();
                    });
                }
                action.setTextSize(12);
                row.addView(action, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 34)));
                sheetExpandedContent.addView(row);
                if (++shown >= 8) break;
            }
            if (shown == 0) {
                TextView empty = UiKit.text(context, "暂无收纳地点，对准目标位置点击“在准心处创建地点”。", 12);
                empty.setTextColor(Color.GRAY);
                sheetExpandedContent.addView(empty);
            }
        }
    }

    private static Location findById(List<Location> list, String id) {
        for (Location l : list) if (l.id.equals(id)) return l;
        return null;
    }
}
