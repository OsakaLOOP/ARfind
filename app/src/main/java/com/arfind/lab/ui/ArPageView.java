package com.arfind.lab.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.opengl.GLSurfaceView;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.*;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import com.arfind.lab.data.ThumbnailStore;
import com.arfind.lab.domain.Item;
import com.arfind.lab.domain.Location;
import com.arfind.lab.feature.AppViewModel;
import com.arfind.lab.feature.VisualCoordinator;
import com.arfind.lab.spatial.AbsolutePoseService;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.ar.core.TrackingState;
import java.util.*;

/**
 * 消费级 AR 页面：
 * - 极简顶部状态胶囊（房间名 + 就绪状态灯 + 一键重新校准），彻底零内部参数暴露；
 * - 无空间记忆时原地展示“建立房间记忆”引导卡片，一键开启扫描或先拍照记录；
 * - 扫描期展示直观的 0–100% 空间覆盖进度条与实时动作指引；
 * - Find My 级精密寻物卡片（含实景参考照片、方向提示、到达震动反馈与一键“已找到”）；
 * - 底部最小收纳态 BottomSheet 采用增量刷新，杜绝高频视图树重建。
 */
public final class ArPageView {
    public interface Listener {
        void onQuickCaptureAtCrosshair();
        void onRelocateAtCrosshair(Location target);
        void onStartNavigation(Location target);
        void onStopNavigation();
        void onOpenLocationDetails(Location location, List<Item> items);
        void onAddItem(String locationId);
        void onToggleItem(Item item);
        void onQuickStartScan();
        void onFinishScan();
        void onCancelScan();
        void onRecalibrate();
        void onRequestCameraPermission();
        void onOpenAppSettings();
    }

    private final Context context;
    private final Listener listener;
    private final ThumbnailStore thumbnails;
    private final FrameLayout root;
    private final ArOverlayView overlay;

    // 顶部极简状态胶囊
    private final TextView hudTitle;
    private final TextView hudHint;
    private final MaterialButton recalibrateBtn;

    // 扫描覆盖进度卡片
    private final MaterialCardView scanCard;
    private final TextView scanTitle;
    private final ProgressBar scanProgress;
    private final TextView scanHintText;
    private final MaterialButton finishScanBtn;

    // 首次无地图引导卡片
    private final MaterialCardView emptyMapCard;

    // 精密寻物浮层卡片（含实景照片对照与到达操作）
    private final MaterialCardView navCard;
    private final ImageView navThumb;
    private final TextView navTitle;
    private final TextView navSub;

    // 相机权限引导层
    private final LinearLayout permissionOverlay;

    // 底部最小收纳态 BottomSheet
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
    private boolean arrivalHapticFired;

    // O(1) 引用级增量刷新标记，消除对全量目录列表执行 O(N) hashCode() 与字符串拼接
    private String lastExpandedLocId = "";
    private com.arfind.lab.domain.CatalogUseCases.State lastExpandedData;

    public ArPageView(Context context, GLSurfaceView cameraView, ThumbnailStore thumbnails, Listener listener) {
        this.context = context;
        this.thumbnails = thumbnails;
        this.listener = listener;

        root = new FrameLayout(context);
        root.setBackgroundColor(Color.BLACK);

        // 1. 全屏相机表面
        root.addView(cameraView, new FrameLayout.LayoutParams(-1, -1));

        // 2. AR 地点叠加与准心层
        overlay = new ArOverlayView(context);
        overlay.setFocusListener((loc, dist) -> {
            focusedLocation = loc;
            focusedDistance = dist;
            refreshBottomSheet(false);
        });
        overlay.setProximityListener((target, dist, yawDeg, arrived) -> updatePrecisionNavCard(target, dist, yawDeg, arrived));
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        // 3. 顶部浮层栈（状态胶囊 + 扫描进度 + 精密寻物卡片 + 空房间引导）
        LinearLayout topStack = new LinearLayout(context);
        topStack.setOrientation(LinearLayout.VERTICAL);

        MaterialCardView hudCard = new MaterialCardView(context);
        hudCard.setCardBackgroundColor(Color.argb(200, 18, 22, 28));
        hudCard.setRadius(UiKit.dp(context, 14));
        hudCard.setStrokeColor(Color.argb(65, 255, 255, 255));
        hudCard.setStrokeWidth(UiKit.dp(context, 1));

        LinearLayout hudRow = UiKit.row(context);
        hudRow.setPadding(UiKit.dp(context, 14), UiKit.dp(context, 8), UiKit.dp(context, 10), UiKit.dp(context, 8));

        LinearLayout hudTextCol = new LinearLayout(context);
        hudTextCol.setOrientation(LinearLayout.VERTICAL);
        hudTitle = UiKit.text(context, "● 准备就绪", 14);
        hudTitle.setTextColor(Color.rgb(120, 228, 150));
        hudTitle.setTypeface(Typeface.DEFAULT_BOLD);
        hudTextCol.addView(hudTitle);

        hudHint = UiKit.text(context, "对准收纳区域即可标注或找物", 12);
        hudHint.setTextColor(Color.rgb(200, 208, 218));
        hudTextCol.addView(hudHint);
        hudRow.addView(hudTextCol, new LinearLayout.LayoutParams(0, -2, 1f));

        recalibrateBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
        recalibrateBtn.setText("校准");
        recalibrateBtn.setTextColor(Color.rgb(160, 210, 255));
        recalibrateBtn.setTextSize(12);
        recalibrateBtn.setVisibility(View.GONE);
        recalibrateBtn.setOnClickListener(v -> listener.onRecalibrate());
        hudRow.addView(recalibrateBtn, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 34)));

        hudCard.addView(hudRow);
        topStack.addView(hudCard, new LinearLayout.LayoutParams(-1, -2));

        // 3.1 扫描空间记忆进度卡片
        scanCard = new MaterialCardView(context);
        scanCard.setCardBackgroundColor(Color.argb(232, 16, 48, 86));
        scanCard.setRadius(UiKit.dp(context, 14));
        scanCard.setStrokeColor(Color.rgb(88, 175, 255));
        scanCard.setStrokeWidth(UiKit.dp(context, 1));
        scanCard.setVisibility(View.GONE);

        LinearLayout scanBox = new LinearLayout(context);
        scanBox.setOrientation(LinearLayout.VERTICAL);
        scanBox.setPadding(UiKit.dp(context, 14), UiKit.dp(context, 10), UiKit.dp(context, 14), UiKit.dp(context, 10));

        scanTitle = UiKit.text(context, "正在建立空间记忆 · 0%", 14);
        scanTitle.setTextColor(Color.WHITE);
        scanTitle.setTypeface(Typeface.DEFAULT_BOLD);
        scanBox.addView(scanTitle);

        scanProgress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        scanProgress.setMax(100);
        scanProgress.setProgress(0);
        LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(-1, UiKit.dp(context, 8));
        progLp.setMargins(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 6));
        scanBox.addView(scanProgress, progLp);

        scanHintText = UiKit.text(context, "请缓慢移动并环顾收纳区域", 12);
        scanHintText.setTextColor(Color.rgb(210, 232, 255));
        scanBox.addView(scanHintText);

        LinearLayout scanActions = UiKit.row(context);
        finishScanBtn = new MaterialButton(context);
        finishScanBtn.setText("完成建立");
        finishScanBtn.setTextSize(12);
        finishScanBtn.setOnClickListener(v -> listener.onFinishScan());
        scanActions.addView(finishScanBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 38), 1f));

        MaterialButton cancelScanBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
        cancelScanBtn.setText("取消");
        cancelScanBtn.setTextColor(Color.rgb(255, 195, 195));
        cancelScanBtn.setTextSize(12);
        cancelScanBtn.setOnClickListener(v -> listener.onCancelScan());
        scanActions.addView(cancelScanBtn, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 38)));
        scanBox.addView(scanActions);

        scanCard.addView(scanBox);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(-1, -2);
        scLp.setMargins(0, UiKit.dp(context, 8), 0, 0);
        topStack.addView(scanCard, scLp);

        // 3.2 首次无房间地图引导卡片（开箱即用）
        emptyMapCard = new MaterialCardView(context);
        emptyMapCard.setCardBackgroundColor(Color.argb(228, 22, 34, 52));
        emptyMapCard.setRadius(UiKit.dp(context, 14));
        emptyMapCard.setStrokeColor(Color.argb(120, 120, 190, 255));
        emptyMapCard.setStrokeWidth(UiKit.dp(context, 1));
        emptyMapCard.setVisibility(View.GONE);

        LinearLayout emptyBox = new LinearLayout(context);
        emptyBox.setOrientation(LinearLayout.VERTICAL);
        emptyBox.setPadding(UiKit.dp(context, 14), UiKit.dp(context, 12), UiKit.dp(context, 14), UiKit.dp(context, 12));
        TextView emptyTitle = UiKit.text(context, "还没有记住这个房间", 14);
        emptyTitle.setTextColor(Color.WHITE);
        emptyTitle.setTypeface(Typeface.DEFAULT_BOLD);
        emptyBox.addView(emptyTitle);
        TextView emptyDesc = UiKit.text(context, "花 10 秒环顾房间建立空间记忆，之后就能用 AR 直接导航找东西。", 12);
        emptyDesc.setTextColor(Color.rgb(200, 215, 232));
        emptyBox.addView(emptyDesc);
        MaterialButton quickScanBtn = new MaterialButton(context);
        quickScanBtn.setText("开始记住这个房间");
        quickScanBtn.setTextSize(12);
        quickScanBtn.setOnClickListener(v -> listener.onQuickStartScan());
        LinearLayout.LayoutParams qsLp = new LinearLayout.LayoutParams(-1, UiKit.dp(context, 38));
        qsLp.setMargins(0, UiKit.dp(context, 8), 0, 0);
        emptyBox.addView(quickScanBtn, qsLp);
        emptyMapCard.addView(emptyBox);
        LinearLayout.LayoutParams emLp = new LinearLayout.LayoutParams(-1, -2);
        emLp.setMargins(0, UiKit.dp(context, 8), 0, 0);
        topStack.addView(emptyMapCard, emLp);

        // 3.3 Find My 级精密寻物浮层卡片（含实景参考照片 + 距离方向 + 一键“已找到”）
        navCard = new MaterialCardView(context);
        navCard.setCardBackgroundColor(Color.argb(232, 16, 62, 40));
        navCard.setRadius(UiKit.dp(context, 14));
        navCard.setStrokeColor(Color.rgb(76, 217, 100));
        navCard.setStrokeWidth(UiKit.dp(context, 1));
        navCard.setVisibility(View.GONE);

        LinearLayout navRow = UiKit.row(context);
        navRow.setPadding(UiKit.dp(context, 12), UiKit.dp(context, 10), UiKit.dp(context, 10), UiKit.dp(context, 10));

        navThumb = new ImageView(context);
        navThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        navThumb.setBackgroundColor(Color.rgb(24, 48, 36));
        navThumb.setVisibility(View.GONE);
        LinearLayout.LayoutParams ntLp = new LinearLayout.LayoutParams(UiKit.dp(context, 52), UiKit.dp(context, 52));
        ntLp.setMargins(0, 0, UiKit.dp(context, 10), 0);
        navRow.addView(navThumb, ntLp);

        LinearLayout navTextCol = new LinearLayout(context);
        navTextCol.setOrientation(LinearLayout.VERTICAL);
        navTitle = UiKit.text(context, "正在寻找…", 14);
        navTitle.setTextColor(Color.WHITE);
        navTitle.setTypeface(Typeface.DEFAULT_BOLD);
        navTextCol.addView(navTitle);

        navSub = UiKit.text(context, "请环顾四周以显示方向指引", 12);
        navSub.setTextColor(Color.rgb(195, 245, 210));
        navTextCol.addView(navSub);
        navRow.addView(navTextCol, new LinearLayout.LayoutParams(0, -2, 1f));

        MaterialButton foundBtn = new MaterialButton(context);
        foundBtn.setText("已找到");
        foundBtn.setTextSize(12);
        foundBtn.setOnClickListener(v -> listener.onStopNavigation());
        navRow.addView(foundBtn, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 36)));

        navCard.addView(navRow);
        LinearLayout.LayoutParams nvLp = new LinearLayout.LayoutParams(-1, -2);
        nvLp.setMargins(0, UiKit.dp(context, 8), 0, 0);
        topStack.addView(navCard, nvLp);

        FrameLayout.LayoutParams topParams = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        topParams.setMargins(UiKit.dp(context, 14), UiKit.dp(context, 14), UiKit.dp(context, 14), 0);
        root.addView(topStack, topParams);

        // 4. 底部导航栏上方的可拖拽 BottomSheet（最小收纳态 + 展开详情态）
        CoordinatorLayout coordinator = new CoordinatorLayout(context);
        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackgroundColor(Color.argb(246, 251, 252, 254));
        sheet.setPadding(UiKit.dp(context, 16), UiKit.dp(context, 8), UiKit.dp(context, 16), UiKit.dp(context, 14));
        sheet.setElevation(UiKit.dp(context, 8));

        View handle = new View(context);
        handle.setBackgroundColor(Color.rgb(195, 200, 208));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(UiKit.dp(context, 36), UiKit.dp(context, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.setMargins(0, UiKit.dp(context, 2), 0, UiKit.dp(context, 8));
        sheet.addView(handle, handleLp);

        LinearLayout peekHeader = new LinearLayout(context);
        peekHeader.setOrientation(LinearLayout.VERTICAL);
        sheetTitle = UiKit.text(context, "对准收纳处，随时记住物品", 15);
        sheetTitle.setTypeface(Typeface.DEFAULT_BOLD);
        peekHeader.addView(sheetTitle);

        sheetSubtitle = UiKit.text(context, "上滑查看附近收纳地点", 12);
        sheetSubtitle.setTextColor(Color.rgb(100, 108, 118));
        peekHeader.addView(sheetSubtitle);

        LinearLayout quickRow = UiKit.row(context);
        primaryActionBtn = new MaterialButton(context);
        primaryActionBtn.setText("记住这里 / 放物品");
        primaryActionBtn.setTextSize(12);
        primaryActionBtn.setOnClickListener(v -> onPrimaryActionClicked());
        quickRow.addView(primaryActionBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 40), 1f));

        secondaryActionBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        secondaryActionBtn.setText("地点列表");
        secondaryActionBtn.setTextSize(12);
        secondaryActionBtn.setOnClickListener(v -> onSecondaryActionClicked());
        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(0, UiKit.dp(context, 40), 1f);
        secLp.setMargins(UiKit.dp(context, 8), 0, 0, 0);
        quickRow.addView(secondaryActionBtn, secLp);
        peekHeader.addView(quickRow);
        sheet.addView(peekHeader);

        ScrollView expandedScroll = new ScrollView(context);
        sheetExpandedContent = new LinearLayout(context);
        sheetExpandedContent.setOrientation(LinearLayout.VERTICAL);
        sheetExpandedContent.setPadding(0, UiKit.dp(context, 8), 0, UiKit.dp(context, 8));
        expandedScroll.addView(sheetExpandedContent);
        sheet.addView(expandedScroll, new LinearLayout.LayoutParams(-1, UiKit.dp(context, 235)));

        CoordinatorLayout.LayoutParams sheetLp = new CoordinatorLayout.LayoutParams(-1, -2);
        sheetBehavior = new BottomSheetBehavior<>();
        sheetBehavior.setPeekHeight(UiKit.dp(context, 122));
        sheetBehavior.setHideable(false);
        sheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
        sheetLp.setBehavior(sheetBehavior);
        coordinator.addView(sheet, sheetLp);

        handle.setOnClickListener(v -> toggleSheetState());
        sheetTitle.setOnClickListener(v -> toggleSheetState());
        root.addView(coordinator, new FrameLayout.LayoutParams(-1, -1));

        // 5. 相机权限引导层
        permissionOverlay = new LinearLayout(context);
        permissionOverlay.setOrientation(LinearLayout.VERTICAL);
        permissionOverlay.setGravity(Gravity.CENTER);
        permissionOverlay.setBackgroundColor(Color.rgb(20, 24, 28));
        permissionOverlay.setPadding(UiKit.dp(context, 28), UiKit.dp(context, 28), UiKit.dp(context, 28), UiKit.dp(context, 28));
        permissionOverlay.setVisibility(View.GONE);

        TextView permTitle = UiKit.text(context, "开启相机权限，用 AR 找东西", 18);
        permTitle.setTextColor(Color.WHITE);
        permTitle.setTypeface(Typeface.DEFAULT_BOLD);
        permTitle.setGravity(Gravity.CENTER);
        permissionOverlay.addView(permTitle);

        TextView permDesc = UiKit.text(context, "ARfind 仅在本地使用相机识别房间空间与收纳位置，画面不会上传至云端。", 13);
        permDesc.setTextColor(Color.rgb(190, 198, 206));
        permDesc.setGravity(Gravity.CENTER);
        permDesc.setPadding(0, UiKit.dp(context, 8), 0, UiKit.dp(context, 20));
        permissionOverlay.addView(permDesc);

        MaterialButton grantBtn = new MaterialButton(context);
        grantBtn.setText("允许使用相机");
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

    public void setCameraPermissionGranted(boolean granted) {
        permissionOverlay.setVisibility(granted ? View.GONE : View.VISIBLE);
    }

    public void setCatalogState(AppViewModel.UiState state) {
        this.latestUiState = state;
        if (state != null) {
            overlay.setLocations(state.data().locations());
            if (navigatingLocation != null) {
                navigatingLocation = findById(state.data().locations(), navigatingLocation.id);
                overlay.setNavigatingTarget(navigatingLocation);
                syncNavCardStaticInfo();
            }
            if (pendingRelocateLocation != null) {
                pendingRelocateLocation = findById(state.data().locations(), pendingRelocateLocation.id);
            }
        }
        refreshBottomSheet(true);
    }

    public void setNavigatingTarget(Location target) {
        this.navigatingLocation = target;
        this.arrivalHapticFired = false;
        overlay.setNavigatingTarget(target);
        syncNavCardStaticInfo();
        refreshBottomSheet(true);
    }

    private void syncNavCardStaticInfo() {
        if (navigatingLocation == null) {
            navCard.setVisibility(View.GONE);
            return;
        }
        navCard.setVisibility(View.VISIBLE);
        navTitle.setText("正在寻找：" + navigatingLocation.name);
        navSub.setText("请缓慢环顾房间，定位后将显示方向指引");
        Bitmap cover = thumbnails != null ? thumbnails.load(navigatingLocation.coverImageUri) : null;
        if (cover != null) {
            navThumb.setImageBitmap(cover);
            navThumb.setVisibility(View.VISIBLE);
        } else {
            navThumb.setVisibility(View.GONE);
        }
    }

    private void updatePrecisionNavCard(Location target, double distMeters, double yawDeg, boolean arrived) {
        if (navigatingLocation == null || !navigatingLocation.id.equals(target.id)) return;
        if (arrived) {
            navTitle.setText("已到达附近 · " + target.name);
            navSub.setText("就在眼前，可点击右侧“已找到”结束指引");
            if (!arrivalHapticFired) {
                arrivalHapticFired = true;
                root.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            }
        } else {
            String dir;
            if (Math.abs(yawDeg) > 135) dir = "请转身向后";
            else if (yawDeg > 20) dir = "向右转 " + Math.round(yawDeg) + "°";
            else if (yawDeg < -20) dir = "向左转 " + Math.round(-yawDeg) + "°";
            else dir = "沿正前方靠近";
            navTitle.setText("寻找：" + target.name + " · " + UiKit.formatDistance(distMeters));
            navSub.setText(dir);
        }
    }

    public void setPendingRelocateLocation(Location target) {
        this.pendingRelocateLocation = target;
        refreshBottomSheet(true);
    }

    public Location pendingRelocateLocation() { return pendingRelocateLocation; }

    public void updateFrame(AbsolutePoseService.Snapshot snap, float[] projMatrix, double depthM) {
        this.crosshairDepthM = depthM;
        overlay.updateFrame(snap, projMatrix);
    }

    public void updateHud(String trackingDesc, TrackingState state, AbsolutePoseService.Snapshot snap,
                          AbsolutePoseService.SignalLevel signal, boolean scanning,
                          boolean hasActiveMap, String roomName, VisualCoordinator.ScanGuidance guidance) {
        if (scanning) {
            hudTitle.setText("● 正在记住“" + roomName + "”");
            hudTitle.setTextColor(Color.rgb(110, 195, 255));
            hudHint.setText(state == TrackingState.TRACKING ? "画面稳定" : trackingDesc);
            recalibrateBtn.setVisibility(View.GONE);
            emptyMapCard.setVisibility(View.GONE);

            scanCard.setVisibility(View.VISIBLE);
            int pct = guidance != null ? guidance.coveragePercent() : 0;
            boolean ready = guidance != null && guidance.readyToFinish();
            scanTitle.setText("空间覆盖进度 " + pct + "%");
            scanProgress.setProgress(pct);
            scanHintText.setText(guidance != null ? guidance.hint() : "请缓慢环顾四周");
            finishScanBtn.setEnabled(ready);
            finishScanBtn.setAlpha(ready ? 1.0f : 0.55f);
            return;
        }

        scanCard.setVisibility(View.GONE);

        boolean hasAnyMap = latestUiState != null && !latestUiState.data().maps().isEmpty();
        emptyMapCard.setVisibility(!hasAnyMap && navigatingLocation == null ? View.VISIBLE : View.GONE);

        if (!hasActiveMap && !hasAnyMap) {
            hudTitle.setText("● 尚未建立房间记忆");
            hudTitle.setTextColor(Color.rgb(255, 210, 110));
            hudHint.setText("可先拍照记住物品，或点击下方建立空间记忆");
            recalibrateBtn.setVisibility(View.GONE);
            return;
        }

        if (state != TrackingState.TRACKING) {
            hudTitle.setText("● " + trackingDesc);
            hudTitle.setTextColor(Color.rgb(255, 200, 90));
            hudHint.setText("请保持手机平稳并对准光线充足的区域");
            recalibrateBtn.setVisibility(View.GONE);
            return;
        }

        if (snap != null && (signal == AbsolutePoseService.SignalLevel.EXCELLENT || signal == AbsolutePoseService.SignalLevel.GOOD)) {
            hudTitle.setText("● " + roomName + " · 已就绪");
            hudTitle.setTextColor(Color.rgb(92, 224, 134));
            hudHint.setText(signal == AbsolutePoseService.SignalLevel.EXCELLENT ? "空间识别精准，可随时标注或找物" : "空间已对齐，缓慢移动可进一步提升精度");
            recalibrateBtn.setVisibility(View.VISIBLE);
        } else {
            hudTitle.setText("● 正在识别“" + roomName + "”…");
            hudTitle.setTextColor(Color.rgb(255, 208, 96));
            hudHint.setText("请缓慢环顾房间内熟悉的家具或柜体");
            recalibrateBtn.setVisibility(View.GONE);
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
            listener.onAddItem(focusedLocation.id);
            return;
        }
        listener.onQuickCaptureAtCrosshair();
    }

    private void onSecondaryActionClicked() {
        if (pendingRelocateLocation != null) {
            pendingRelocateLocation = null;
            refreshBottomSheet(true);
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
        toggleSheetState();
    }

    private void refreshBottomSheet(boolean forceExpandedRebuild) {
        Location activeLoc = focusedLocation != null ? focusedLocation : navigatingLocation;

        if (pendingRelocateLocation != null) {
            sheetTitle.setText("对准并标注：" + pendingRelocateLocation.name);
            sheetSubtitle.setText("将准心对准真实收纳位置后点击确认");
            primaryActionBtn.setText("确认标注这里");
            secondaryActionBtn.setText("取消");
        } else if (focusedLocation != null) {
            sheetTitle.setText(focusedLocation.name + " · " + UiKit.formatDistance(focusedDistance));
            sheetSubtitle.setText("点击右侧导航，或上滑查看里面存放的物品");
            primaryActionBtn.setText("往这里放物品");
            boolean isNav = navigatingLocation != null && navigatingLocation.id.equals(focusedLocation.id);
            secondaryActionBtn.setText(isNav ? "结束寻找" : "AR 找它");
        } else if (navigatingLocation != null) {
            sheetTitle.setText("正在寻找：" + navigatingLocation.name);
            sheetSubtitle.setText("上滑查看该地点内的物品清单");
            primaryActionBtn.setText("记住新位置");
            secondaryActionBtn.setText(sheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED ? "收起" : "查看物品");
        } else {
            sheetTitle.setText("对准收纳处，随时记住物品");
            sheetSubtitle.setText("将自动留存实景画面 · 上滑查看已有地点");
            primaryActionBtn.setText("记住这里 / 放物品");
            secondaryActionBtn.setText(sheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED ? "收起" : "地点列表");
        }

        String activeLocId = activeLoc != null ? activeLoc.id : "NONE";
        com.arfind.lab.domain.CatalogUseCases.State currentData = latestUiState != null ? latestUiState.data() : null;
        if (!forceExpandedRebuild && currentData == lastExpandedData && activeLocId.equals(lastExpandedLocId)) {
            return;
        }
        lastExpandedLocId = activeLocId;
        lastExpandedData = currentData;

        sheetExpandedContent.removeAllViews();
        if (latestUiState == null) return;

        List<Item> allItems = latestUiState.data().items();
        if (activeLoc != null) {
            List<Item> locItems = new ArrayList<>();
            for (Item it : allItems) if (activeLoc.id.equals(it.locationId())) locItems.add(it);

            LinearLayout ops = UiKit.row(context);
            MaterialButton detailBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            detailBtn.setText("完整详情");
            detailBtn.setTextSize(12);
            detailBtn.setOnClickListener(v -> listener.onOpenLocationDetails(activeLoc, locItems));
            ops.addView(detailBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 36), 1f));

            MaterialButton addItemBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            addItemBtn.setText("放入物品");
            addItemBtn.setTextSize(12);
            addItemBtn.setOnClickListener(v -> listener.onAddItem(activeLoc.id));
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, UiKit.dp(context, 36), 1f);
            aLp.setMargins(UiKit.dp(context, 6), 0, 0, 0);
            ops.addView(addItemBtn, aLp);

            MaterialButton relocBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            relocBtn.setText("更新位置");
            relocBtn.setTextSize(12);
            relocBtn.setOnClickListener(v -> {
                pendingRelocateLocation = activeLoc;
                sheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
                refreshBottomSheet(true);
            });
            ops.addView(relocBtn, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 36)));
            sheetExpandedContent.addView(ops);

            TextView itemsTitle = UiKit.text(context, "存放物品 (" + locItems.size() + ")", 13);
            itemsTitle.setTypeface(Typeface.DEFAULT_BOLD);
            sheetExpandedContent.addView(itemsTitle);

            if (locItems.isEmpty()) {
                TextView none = UiKit.text(context, "还没有放入物品", 12);
                none.setTextColor(Color.GRAY);
                sheetExpandedContent.addView(none);
            } else {
                for (Item it : locItems) {
                    LinearLayout row = UiKit.row(context);
                    boolean taken = "TAKEN".equals(it.status());
                    TextView name = UiKit.text(context, (taken ? "已取出 · " : "") + it.name(), 13);
                    name.setTextColor(taken ? Color.rgb(195, 82, 22) : Color.rgb(28, 31, 34));
                    row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
                    MaterialButton toggle = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
                    toggle.setText(taken ? "放回" : "取出");
                    toggle.setTextSize(11);
                    toggle.setOnClickListener(v -> listener.onToggleItem(it));
                    row.addView(toggle, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 32)));
                    sheetExpandedContent.addView(row);
                }
            }
        } else {
            TextView header = UiKit.text(context, "快速寻找或标注", 13);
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
                    action.setText("AR 找它");
                    action.setOnClickListener(v -> {
                        listener.onStartNavigation(l);
                        sheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
                    });
                } else {
                    action.setText("去标注");
                    action.setOnClickListener(v -> {
                        pendingRelocateLocation = l;
                        sheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
                        refreshBottomSheet(true);
                    });
                }
                action.setTextSize(12);
                row.addView(action, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 34)));
                sheetExpandedContent.addView(row);
                if (++shown >= 8) break;
            }
            if (shown == 0) {
                TextView empty = UiKit.text(context, "暂无收纳地点，对准柜子或抽屉点击“记住这里 / 放物品”即可开始。", 12);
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
