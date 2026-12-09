package com.arfind.lab;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.ar.core.ArCoreApk;
import com.google.ar.core.TrackingState;
import com.arfind.lab.data.CatalogDatabase;
import com.arfind.lab.data.RoomCatalogRepository;
import com.arfind.lab.domain.CatalogUseCases;
import com.arfind.lab.domain.Item;
import com.arfind.lab.domain.Location;
import com.arfind.lab.domain.SpatialMap;
import com.arfind.lab.feature.AppViewModel;
import com.arfind.lab.feature.ArSessionController;
import com.arfind.lab.feature.AppGraph;
import com.arfind.lab.feature.VisualCoordinator;
import com.arfind.lab.spatial.AbsolutePoseService;
import com.arfind.lab.spatial.Transform;

import java.text.SimpleDateFormat;
import java.util.*;

/**
 * 主界面 Activity，承载“列表”、“AR”、“我的”三个顶级页面的纯代码构建与交互管理。
 */
public final class MainActivity extends AppCompatActivity {
    private AppViewModel model;
    private AbsolutePoseService poseService;
    private ArSessionController ar;
    private VisualCoordinator visual;
    private FrameLayout arOverlay;
    private TextView arContext;
    private Location focusedLocation;

    // 顶级页面容器
    private ScrollView listPage;
    private LinearLayout listContent;
    private FrameLayout arPage;
    private ScrollView minePage;
    private LinearLayout mineContent;

    // AR HUD 视图组件
    private TextView arStatusText;
    private TextView arPoseText;
    private TextView arHintText;

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        DynamicColors.applyToActivityIfAvailable(this);

        // 初始化空间位姿服务
        poseService = new AbsolutePoseService();
        poseService.start();

        // 初始化数据库与 ViewModel
        model = new ViewModelProvider(this,
                new AppViewModel.Factory(AppGraph.get(this).catalog))
                .get(AppViewModel.class);
        // 初始化 AR 会话控制器并注入位姿服务
        ar = new ArSessionController(this);
        ar.setPoseService(poseService);
        ar.setStatusListener((statusText, trackingState) -> runOnUiThread(() -> updateArHud(statusText, trackingState)));
        visual = new VisualCoordinator(this, AppGraph.get(this).maps, poseService);
        ar.setVisualCoordinator(visual);

        // 构建页面框架
        shell();

        // 观察数据状态
        model.state().observe(this, s -> {
            if (s != null) {
                renderList(s);
            }
        });
    }

    /**
     * 构建顶层导航框架与三页面常驻容器，杜绝反复销毁重建引起的 GL 竞态。
     */
    private void shell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(248, 249, 250));

        FrameLayout pagesContainer = new FrameLayout(this);

        // 1. 列表页面容器
        listPage = new ScrollView(this);
        listPage.setFillViewport(true);
        listContent = new LinearLayout(this);
        listContent.setOrientation(LinearLayout.VERTICAL);
        listContent.setPadding(dp(20), dp(18), dp(20), dp(16));
        listPage.addView(listContent, new FrameLayout.LayoutParams(-1, -1));
        pagesContainer.addView(listPage, new FrameLayout.LayoutParams(-1, -1));

        // 2. AR 页面容器（常驻 GLSurfaceView 与 HUD）
        arPage = new FrameLayout(this);
        arPage.setVisibility(View.GONE);
        GLSurfaceView glView = ar.createView();
        arPage.addView(glView, new FrameLayout.LayoutParams(-1, -1));
        buildArHud(arPage);
        arOverlay = new FrameLayout(this);
        arPage.addView(arOverlay, new FrameLayout.LayoutParams(-1, -1));
        buildArInteraction();
        pagesContainer.addView(arPage, new FrameLayout.LayoutParams(-1, -1));

        // 3. “我的”页面容器
        minePage = new ScrollView(this);
        minePage.setFillViewport(true);
        minePage.setVisibility(View.GONE);
        mineContent = new LinearLayout(this);
        mineContent.setOrientation(LinearLayout.VERTICAL);
        mineContent.setPadding(dp(20), dp(20), dp(20), dp(20));
        minePage.addView(mineContent, new FrameLayout.LayoutParams(-1, -1));
        pagesContainer.addView(minePage, new FrameLayout.LayoutParams(-1, -1));

        root.addView(pagesContainer, new LinearLayout.LayoutParams(-1, 0, 1.0f));

        // 底部导航栏
        BottomNavigationView nav = new BottomNavigationView(this);
        nav.getMenu().add(0, 1, 0, "列表").setIcon(android.R.drawable.ic_menu_sort_by_size);
        nav.getMenu().add(0, 2, 1, "AR").setIcon(android.R.drawable.ic_menu_camera);
        nav.getMenu().add(0, 3, 2, "我的").setIcon(android.R.drawable.ic_menu_manage);
        nav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == 1) {
                switchTab(1);
            } else if (id == 2) {
                switchTab(2);
            } else if (id == 3) {
                switchTab(3);
            }
            return true;
        });
        root.addView(nav, new LinearLayout.LayoutParams(-1, dp(72)));

        setContentView(root);
    }

    /**
     * 平滑切换页面 Tab，精确管理 AR 会话暂停与恢复，避免重复销毁 Surface。
     */
    private void switchTab(int tabIndex) {
        if (tabIndex == 2) {
            // 切入 AR
            listPage.setVisibility(View.GONE);
            minePage.setVisibility(View.GONE);
            arPage.setVisibility(View.VISIBLE);
            try {
                ar.resume();
            } catch (Exception e) {
                Toast.makeText(this, "AR 初始化失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        } else {
            // 切离 AR，暂停相机以节省资源
            if (ar != null) {
                ar.pause();
            }
            arPage.setVisibility(View.GONE);
            if (tabIndex == 1) {
                minePage.setVisibility(View.GONE);
                listPage.setVisibility(View.VISIBLE);
                AppViewModel.UiState s = model.state().getValue();
                if (s != null) renderList(s);
            } else if (tabIndex == 3) {
                listPage.setVisibility(View.GONE);
                minePage.setVisibility(View.VISIBLE);
                renderMine();
            }
        }
    }

    // =========================================================================
    // AR 页面与 HUD 构建
    // =========================================================================

    private void buildArHud(FrameLayout container) {
        // 顶部 HUD 状态栏
        MaterialCardView topCard = new MaterialCardView(this);
        topCard.setCardBackgroundColor(Color.argb(210, 24, 26, 28));
        topCard.setRadius(dp(12));
        topCard.setStrokeColor(Color.argb(80, 255, 255, 255));
        topCard.setStrokeWidth(dp(1));

        LinearLayout topLayout = new LinearLayout(this);
        topLayout.setOrientation(LinearLayout.VERTICAL);
        topLayout.setPadding(dp(16), dp(10), dp(16), dp(10));

        arStatusText = text("● ARCore 会话就绪", 14);
        arStatusText.setTextColor(Color.rgb(130, 220, 130));
        arStatusText.setTypeface(Typeface.DEFAULT_BOLD);
        topLayout.addView(arStatusText);

        arPoseText = text("空间位姿服务: 准备就绪 · 等待有效解算", 12);
        arPoseText.setTextColor(Color.rgb(200, 205, 210));
        topLayout.addView(arPoseText);

        topCard.addView(topLayout);
        FrameLayout.LayoutParams topParams = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        topParams.setMargins(dp(16), dp(24), dp(16), 0);
        container.addView(topCard, topParams);

        // 底部提示栏（通用指示文本，不添加准心）
        MaterialCardView bottomCard = new MaterialCardView(this);
        bottomCard.setCardBackgroundColor(Color.argb(200, 24, 26, 28));
        bottomCard.setRadius(dp(12));
        bottomCard.setStrokeColor(Color.argb(60, 255, 255, 255));
        bottomCard.setStrokeWidth(dp(1));

        LinearLayout bottomLayout = new LinearLayout(this);
        bottomLayout.setOrientation(LinearLayout.VERTICAL);
        bottomLayout.setPadding(dp(16), dp(12), dp(16), dp(12));

        arHintText = text("平移镜头扫描室内环境，空间服务将自动解算并对齐绝对位姿", 13);
        arHintText.setTextColor(Color.WHITE);
        arHintText.setGravity(Gravity.CENTER);
        bottomLayout.addView(arHintText);

        bottomCard.addView(bottomLayout);
        FrameLayout.LayoutParams bottomParams = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        bottomParams.setMargins(dp(16), 0, dp(16), dp(20));
        container.addView(bottomCard, bottomParams);
    }

    private void buildArInteraction() {
        View crosshair = new View(this) {
            private final android.graphics.Paint paint = new android.graphics.Paint(1);
            @Override protected void onDraw(android.graphics.Canvas c) {
                super.onDraw(c); paint.setColor(Color.WHITE); paint.setStrokeWidth(dp(2));
                float x=getWidth()/2f,y=getHeight()/2f; c.drawLine(x-dp(14),y,x+dp(14),y,paint); c.drawLine(x,y-dp(14),x,y+dp(14),paint);
            }
        };
        arOverlay.addView(crosshair,new FrameLayout.LayoutParams(-1,-1));
        arContext=text("对准收纳地点以创建或导航",13); arContext.setTextColor(Color.WHITE); arContext.setBackgroundColor(Color.argb(190,20,22,24)); arContext.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams cp=new FrameLayout.LayoutParams(-1,dp(42),Gravity.CENTER_HORIZONTAL|Gravity.CENTER_VERTICAL); cp.setMargins(dp(32),dp(42),dp(32),0); arOverlay.addView(arContext,cp);
        LinearLayout actions=row();
        MaterialButton create=new MaterialButton(this); create.setText("在准心处创建地点"); create.setIconResource(android.R.drawable.ic_input_add); create.setOnClickListener(v -> createAtCrosshair());
        MaterialButton navigate=new MaterialButton(this); navigate.setText("导航到最近地点"); navigate.setIconResource(android.R.drawable.ic_media_play); navigate.setOnClickListener(v -> navigateToFocused());
        actions.addView(create,new LinearLayout.LayoutParams(0,dp(46),1)); actions.addView(navigate,new LinearLayout.LayoutParams(0,dp(46),1));
        FrameLayout.LayoutParams ap=new FrameLayout.LayoutParams(-1,dp(52),Gravity.BOTTOM); ap.setMargins(dp(16),0,dp(16),dp(86)); arOverlay.addView(actions,ap);
        arOverlay.setOnTouchListener((v,e) -> { if(e.getAction()==android.view.MotionEvent.ACTION_UP) updateArContext(); return true; });
    }
    private void updateArContext() {
        focusedLocation=null; AppViewModel.UiState s=model.state().getValue(); AbsolutePoseService.Snapshot snap=poseService.latest();
        if(s==null||snap==null) { arContext.setText("正在获取空间位姿…"); return; }
        double best=Double.MAX_VALUE;
        for(Location l:s.data().locations()) if(l.status==Location.Status.LOCATED && l.mapFromLocation!=null) {
            double d=new Transform(snap.mapFromCamera()).distance(new Transform(l.mapFromLocation));
            if(d<best) {best=d; focusedLocation=l;}
        }
        arContext.setText(focusedLocation==null ? "准心处暂无地点 · 可创建新地点" : focusedLocation.name+" · 距离 "+String.format(Locale.getDefault(),"%.1f m",best));
    }
    private void createAtCrosshair() {
        AbsolutePoseService.Snapshot s=poseService.latest();
        if(s==null||s.status()==null||!"TRACKING".equals(s.status())) { Toast.makeText(this,"等待 AR 追踪稳定后再创建",Toast.LENGTH_SHORT).show(); return; }
        locationDialog();
    }
    private void navigateToFocused() {
        if(focusedLocation==null) { updateArContext(); if(focusedLocation==null) { Toast.makeText(this,"准心范围内没有已定位地点",Toast.LENGTH_SHORT).show(); return; } }
        AbsolutePoseService.Snapshot s=poseService.latest(); if(s==null) return;
        double d=new Transform(s.mapFromCamera()).distance(new Transform(focusedLocation.mapFromLocation));
        arContext.setText("导航："+focusedLocation.name+" · "+String.format(Locale.getDefault(),"%.1f m",d)+" · 请沿准心方向移动");
    }

    private void updateArHud(String statusText, TrackingState state) {
        if (arStatusText == null) return;
        arStatusText.setText(statusText);
        if (state == TrackingState.TRACKING) {
            arStatusText.setTextColor(Color.rgb(100, 220, 130));
        } else if (state == TrackingState.PAUSED) {
            arStatusText.setTextColor(Color.rgb(255, 200, 80));
        } else {
            arStatusText.setTextColor(Color.rgb(240, 100, 100));
        }

        AbsolutePoseService.Snapshot snapshot = poseService != null ? poseService.latest() : null;
        if (snapshot != null) {
            int conf = (int) Math.round(snapshot.confidence() * 100);
            arPoseText.setText("地图: " + (snapshot.mapId() != null ? snapshot.mapId() : "默认")
                    + " · 置信度: " + conf + "% · 状态: " + snapshot.status());
        } else {
            arPoseText.setText("空间位姿服务: 正在接收帧数据…");
        }
    }

    // =========================================================================
    // 列表页面构建（三种视图模式、状态筛选与物品展示）
    // =========================================================================

    private void renderList(AppViewModel.UiState s) {
        if (listContent == null) return;
        listContent.removeAllViews();

        // 1. 标题与说明
        listContent.addView(text("我的空间", 26));
        listContent.addView(text("长期记录收纳地点与物品", 14));

        // 2. 统计指标栏
        LinearLayout metrics = row();
        metrics.addView(metric("地点", s.data().locations().size()));
        metrics.addView(metric("物品", s.data().items().size()));
        metrics.addView(metric("地图", s.data().maps().size()));
        listContent.addView(metrics);

        // 3. 搜索框
        TextInputLayout search = new TextInputLayout(this);
        search.setHint("搜索地点或物品名称");
        TextInputEditText input = new TextInputEditText(this);
        input.setSingleLine();
        input.setText(s.query());
        input.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence x, int a, int b, int c) {}
            public void onTextChanged(CharSequence x, int a, int b, int c) {
                if (!x.toString().equals(model.state().getValue().query())) {
                    model.setQuery(x.toString());
                }
            }
            public void afterTextChanged(android.text.Editable e) {}
        });
        search.addView(input);
        listContent.addView(search, new LinearLayout.LayoutParams(-1, dp(62)));

        // 4. 视图模式切换控件
        LinearLayout viewRow = row();
        String currentView = s.view() == null ? "FOLDERS" : s.view();
        String[][] viewModes = {{"文件夹", "FOLDERS"}, {"时间线", "TIMELINE"}, {"紧凑网格", "GRID"}};
        for (String[] pair : viewModes) {
            MaterialButton b = new MaterialButton(this, null,
                    pair[1].equals(currentView)
                            ? com.google.android.material.R.attr.materialButtonOutlinedStyle
                            : android.R.attr.borderlessButtonStyle);
            b.setText(pair[0]);
            b.setTextSize(13);
            if (pair[1].equals(currentView)) {
                b.setStrokeColor(android.content.res.ColorStateList.valueOf(Color.rgb(24, 100, 240)));
                b.setStrokeWidth(dp(2));
            }
            b.setOnClickListener(v -> model.setView(pair[1]));
            viewRow.addView(b, new LinearLayout.LayoutParams(0, dp(42), 1.0f));
        }
        listContent.addView(viewRow);

        // 5. 状态筛选栏（全部 / 草稿 / 已定位 / 需更新）
        HorizontalScrollView filterScroll = new HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setPadding(0, dp(4), 0, dp(6));

        String currentFilter = s.filter() == null ? "ALL" : s.filter();
        String[][] filters = {
                {"全部", "ALL"},
                {"草稿", "DRAFT"},
                {"已定位", "LOCATED"},
                {"需更新", "NEEDS_RELOCALIZATION"}
        };
        for (String[] f : filters) {
            MaterialButton fb = new MaterialButton(this, null,
                    f[1].equals(currentFilter)
                            ? com.google.android.material.R.attr.materialButtonOutlinedStyle
                            : android.R.attr.borderlessButtonStyle);
            fb.setText(f[0]);
            fb.setTextSize(12);
            if (f[1].equals(currentFilter)) {
                fb.setBackgroundColor(Color.rgb(230, 240, 255));
                fb.setTextColor(Color.rgb(20, 80, 220));
            }
            fb.setOnClickListener(v -> model.setFilter(f[1]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(38));
            lp.setMargins(0, 0, dp(8), 0);
            filterRow.addView(fb, lp);
        }
        filterScroll.addView(filterRow);
        listContent.addView(filterScroll, new LinearLayout.LayoutParams(-1, -2));

        // 6. 新建地点按钮
        MaterialButton add = new MaterialButton(this);
        add.setText("新建地点");
        add.setIconResource(android.R.drawable.ic_input_add);
        add.setOnClickListener(v -> locationDialog());
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(-1, dp(48));
        addLp.setMargins(0, dp(4), 0, dp(10));
        listContent.addView(add, addLp);

        // 7. 加载与错误状态处理
        if (s.loading()) {
            listContent.addView(text("正在加载数据…", 15));
            return;
        }
        if (s.error() != null) {
            listContent.addView(text("加载失败：" + s.error(), 15));
            MaterialButton retry = new MaterialButton(this);
            retry.setText("重试");
            retry.setOnClickListener(v -> model.refresh());
            listContent.addView(retry);
            return;
        }

        // 8. 数据过滤（过滤已归档、筛选状态、搜索关键词）
        String q = s.query().toLowerCase(Locale.ROOT).trim();
        List<Location> filteredLocations = new ArrayList<>();
        Map<String, List<Item>> itemsByLoc = new HashMap<>();
        for (Item item : s.data().items()) {
            itemsByLoc.computeIfAbsent(item.locationId(), k -> new ArrayList<>()).add(item);
        }

        for (Location l : s.data().locations()) {
            if (l.status == Location.Status.ARCHIVED) continue;
            if (!currentFilter.equals("ALL") && !l.status.name().equals(currentFilter)) {
                continue;
            }
            if (!q.isEmpty()) {
                boolean matchLoc = l.name.toLowerCase(Locale.ROOT).contains(q);
                boolean matchItem = itemsByLoc.getOrDefault(l.id, List.of()).stream()
                        .anyMatch(i -> i.name().toLowerCase(Locale.ROOT).contains(q));
                if (!matchLoc && !matchItem) continue;
            }
            filteredLocations.add(l);
        }

        if (filteredLocations.isEmpty()) {
            TextView emptyHint = text(q.isEmpty() && currentFilter.equals("ALL")
                    ? "当前暂无收纳地点，点击上方按钮创建新地点。"
                    : "没有找到符合条件的地点。", 15);
            emptyHint.setTextColor(Color.GRAY);
            emptyHint.setGravity(Gravity.CENTER);
            emptyHint.setPadding(0, dp(30), 0, dp(30));
            listContent.addView(emptyHint);
            return;
        }

        // 9. 根据视图模式进行分支渲染
        switch (currentView) {
            case "TIMELINE" -> renderTimelineView(filteredLocations, itemsByLoc);
            case "GRID" -> renderGridView(filteredLocations, itemsByLoc);
            case "FOLDERS" -> renderFoldersView(filteredLocations, itemsByLoc);
            default -> renderFoldersView(filteredLocations, itemsByLoc);
        }
    }

    /**
     * 文件夹视图：标准卡片，展示地点、所属物品标签列表（可交互）与快捷操作。
     */
    private void renderFoldersView(List<Location> locations, Map<String, List<Item>> itemsByLoc) {
        for (Location l : locations) {
            MaterialCardView card = new MaterialCardView(this);
            card.setRadius(dp(12));
            card.setStrokeColor(Color.rgb(230, 233, 236));
            card.setStrokeWidth(dp(1));
            card.setCardBackgroundColor(Color.WHITE);

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(16), dp(14), dp(16), dp(14));

            // 地点名称与状态胶囊
            LinearLayout header = row();
            TextView title = text(l.name, 18);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            header.addView(title, new LinearLayout.LayoutParams(0, -2, 1.0f));

            TextView statusBadge = text(statusLabel(l), 12);
            statusBadge.setTextColor(statusColor(l));
            statusBadge.setBackgroundColor(statusBgColor(l));
            statusBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
            header.addView(statusBadge);
            box.addView(header);

            // 地点备注
            if (l.metadata != null && !l.metadata.isBlank()) {
                TextView note = text(l.metadata, 13);
                note.setTextColor(Color.rgb(120, 125, 130));
                box.addView(note);
            }

            // 所属物品列表展示
            List<Item> items = itemsByLoc.getOrDefault(l.id, List.of());
            LinearLayout itemsBox = new LinearLayout(this);
            itemsBox.setOrientation(LinearLayout.VERTICAL);
            itemsBox.setPadding(0, dp(8), 0, dp(8));

            TextView itemsTitle = text("收纳物品 (" + items.size() + ")：", 13);
            itemsTitle.setTextColor(Color.rgb(100, 105, 110));
            itemsBox.addView(itemsTitle);

            if (items.isEmpty()) {
                TextView noneText = text("暂无物品，点击下方按钮添加", 12);
                noneText.setTextColor(Color.GRAY);
                itemsBox.addView(noneText);
            } else {
                // 物品标签流
                LinearLayout itemFlow = new LinearLayout(this);
                itemFlow.setOrientation(LinearLayout.HORIZONTAL);
                itemFlow.setPadding(0, dp(4), 0, dp(4));

                for (Item it : items) {
                    MaterialButton itemChip = new MaterialButton(this, null,
                            android.R.attr.borderlessButtonStyle);
                    boolean isTaken = "TAKEN".equals(it.status());
                    itemChip.setText((isTaken ? "[已取用] " : "[在库] ") + it.name());
                    itemChip.setTextSize(11);
                    itemChip.setBackgroundColor(isTaken ? Color.rgb(255, 240, 230) : Color.rgb(235, 248, 238));
                    itemChip.setTextColor(isTaken ? Color.rgb(200, 80, 20) : Color.rgb(30, 140, 60));
                    itemChip.setOnClickListener(v -> {
                        model.toggleItem(it.id());
                        Toast.makeText(this, it.name() + (isTaken ? " 已放回" : " 已取出"), Toast.LENGTH_SHORT).show();
                    });
                    LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(-2, dp(34));
                    chipLp.setMargins(0, 0, dp(6), 0);
                    itemFlow.addView(itemChip, chipLp);
                }

                HorizontalScrollView itemScroll = new HorizontalScrollView(this);
                itemScroll.setHorizontalScrollBarEnabled(false);
                itemScroll.addView(itemFlow);
                itemsBox.addView(itemScroll);
            }
            box.addView(itemsBox);

            // 操作按钮栏
            LinearLayout actions = row();
            MaterialButton addItemBtn = new MaterialButton(this, null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle);
            addItemBtn.setText("添加物品");
            addItemBtn.setTextSize(12);
            addItemBtn.setOnClickListener(v -> itemDialog(l.id));
            actions.addView(addItemBtn, new LinearLayout.LayoutParams(0, dp(38), 1.0f));

            View spacer = new View(this);
            actions.addView(spacer, new LinearLayout.LayoutParams(dp(8), 1));

            MaterialButton archiveBtn = new MaterialButton(this, null,
                    android.R.attr.borderlessButtonStyle);
            archiveBtn.setText("归档");
            archiveBtn.setTextSize(12);
            archiveBtn.setTextColor(Color.rgb(160, 40, 40));
            archiveBtn.setOnClickListener(v -> {
                new MaterialAlertDialogBuilder(this)
                        .setTitle("确认归档")
                        .setMessage("确定要归档地点“" + l.name + "”吗？归档后可在存储管理中恢复。")
                        .setPositiveButton("归档", (d, w) -> model.archive(l.id))
                        .setNegativeButton("取消", null)
                        .show();
            });
            actions.addView(archiveBtn, new LinearLayout.LayoutParams(-2, dp(38)));

            box.addView(actions);
            card.addView(box);
            card.setOnClickListener(v -> showLocationDetails(l, items));

            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
            cardLp.setMargins(0, 0, 0, dp(12));
            listContent.addView(card, cardLp);
        }
    }

    /**
     * 时间线视图：按创建时间倒序排布，左侧时间轴，右侧详情卡片。
     */
    private void renderTimelineView(List<Location> locations, Map<String, List<Item>> itemsByLoc) {
        List<Location> sorted = new ArrayList<>(locations);
        sorted.sort((a, b) -> Long.compare(b.createdAt, a.createdAt));
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault());

        for (Location l : sorted) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(4), 0, dp(4));

            // 左侧时间轴节点
            LinearLayout axis = new LinearLayout(this);
            axis.setOrientation(LinearLayout.VERTICAL);
            axis.setGravity(Gravity.CENTER_HORIZONTAL);
            axis.setPadding(0, dp(4), dp(12), 0);

            View dot = new View(this);
            dot.setBackgroundColor(Color.rgb(24, 100, 240));
            axis.addView(dot, new LinearLayout.LayoutParams(dp(10), dp(10)));

            View line = new View(this);
            line.setBackgroundColor(Color.rgb(210, 215, 220));
            axis.addView(line, new LinearLayout.LayoutParams(dp(2), -1, 1.0f));

            row.addView(axis, new LinearLayout.LayoutParams(dp(24), -1));

            // 右侧时间线卡片
            MaterialCardView card = new MaterialCardView(this);
            card.setRadius(dp(10));
            card.setCardBackgroundColor(Color.WHITE);
            card.setStrokeColor(Color.rgb(230, 233, 236));
            card.setStrokeWidth(dp(1));

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(14), dp(10), dp(14), dp(10));

            TextView timeText = text(sdf.format(new Date(l.createdAt)), 12);
            timeText.setTextColor(Color.rgb(130, 135, 140));
            box.addView(timeText);

            TextView title = text(l.name, 16);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            box.addView(title);

            List<Item> items = itemsByLoc.getOrDefault(l.id, List.of());
            TextView summary = text("状态: " + statusLabel(l) + " · 存放物品: " + items.size() + " 件", 13);
            summary.setTextColor(Color.rgb(80, 85, 90));
            box.addView(summary);

            // 操作入口
            LinearLayout actions = row();
            MaterialButton addBtn = new MaterialButton(this, null,
                    android.R.attr.borderlessButtonStyle);
            addBtn.setText("添加物品");
            addBtn.setTextSize(12);
            addBtn.setOnClickListener(v -> itemDialog(l.id));
            actions.addView(addBtn);

            MaterialButton archiveBtn = new MaterialButton(this, null,
                    android.R.attr.borderlessButtonStyle);
            archiveBtn.setText("归档");
            archiveBtn.setTextSize(12);
            archiveBtn.setTextColor(Color.rgb(160, 40, 40));
            archiveBtn.setOnClickListener(v -> model.archive(l.id));
            actions.addView(archiveBtn);

            box.addView(actions);
            card.addView(box);
            card.setOnClickListener(v -> showLocationDetails(l, items));
            row.addView(card, new LinearLayout.LayoutParams(0, -2, 1.0f));

            listContent.addView(row);
        }
    }

    /**
     * 紧凑网格视图：双列卡片排列，高密度展示关键指标，防止溢出。
     */
    private void renderGridView(List<Location> locations, Map<String, List<Item>> itemsByLoc) {
        for (int i = 0; i < locations.size(); i += 2) {
            LinearLayout gridRow = new LinearLayout(this);
            gridRow.setOrientation(LinearLayout.HORIZONTAL);
            gridRow.setPadding(0, 0, 0, dp(10));

            Location left = locations.get(i);
            gridRow.addView(buildGridCard(left, itemsByLoc.getOrDefault(left.id, List.of())),
                    new LinearLayout.LayoutParams(0, -2, 1.0f));

            if (i + 1 < locations.size()) {
                View spacer = new View(this);
                gridRow.addView(spacer, new LinearLayout.LayoutParams(dp(10), 1));
                Location right = locations.get(i + 1);
                gridRow.addView(buildGridCard(right, itemsByLoc.getOrDefault(right.id, List.of())),
                        new LinearLayout.LayoutParams(0, -2, 1.0f));
            } else {
                View placeholder = new View(this);
                gridRow.addView(placeholder, new LinearLayout.LayoutParams(0, 1, 1.0f));
            }

            listContent.addView(gridRow);
        }
    }

    private View buildGridCard(Location l, List<Item> items) {
        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(dp(10));
        card.setCardBackgroundColor(Color.WHITE);
        card.setStrokeColor(Color.rgb(230, 233, 236));
        card.setStrokeWidth(dp(1));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));

        TextView title = text(l.name, 15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        box.addView(title);

        TextView badge = text(statusLabel(l), 11);
        badge.setTextColor(statusColor(l));
        box.addView(badge);

        TextView count = text("物品: " + items.size() + " 件", 12);
        count.setTextColor(Color.rgb(100, 105, 110));
        box.addView(count);

        LinearLayout actions = row();
        MaterialButton addBtn = new MaterialButton(this, null,
                android.R.attr.borderlessButtonStyle);
        addBtn.setText("添加");
        addBtn.setTextSize(11);
        addBtn.setOnClickListener(v -> itemDialog(l.id));
        actions.addView(addBtn, new LinearLayout.LayoutParams(0, dp(34), 1.0f));

        MaterialButton arcBtn = new MaterialButton(this, null,
                android.R.attr.borderlessButtonStyle);
        arcBtn.setText("归档");
        arcBtn.setTextSize(11);
        arcBtn.setTextColor(Color.rgb(160, 40, 40));
        arcBtn.setOnClickListener(v -> model.archive(l.id));
        actions.addView(arcBtn, new LinearLayout.LayoutParams(0, dp(34), 1.0f));

        box.addView(actions);
        card.addView(box);
        card.setOnClickListener(v -> showLocationDetails(l, items));
        return card;
    }

    private void showLocationDetails(Location location, List<Item> items) {
        StringBuilder message = new StringBuilder();
        message.append("状态：").append(statusLabel(location)).append('\n');
        message.append("坐标来源：").append(location.poseSource == null ? "未定位" : location.poseSource).append('\n');
        message.append("坐标版本：v").append(location.coordinateVersion).append('\n');
        message.append("位置质量：").append(Math.round(location.poseConfidence * 100)).append("%\n\n物品：");
        if (items.isEmpty()) message.append("暂无");
        else for (Item item : items) message.append("\n· ").append(item.name()).append("（").append(item.status()).append("）");
        new MaterialAlertDialogBuilder(this).setTitle(location.name).setMessage(message)
                .setPositiveButton("导航", (d,w) -> { focusedLocation=location; switchTab(2); updateArContext(); })
                .setNeutralButton("编辑", (d,w) -> editLocationDialog(location))
                .setNegativeButton("关闭", null).show();
    }
    private void editLocationDialog(Location location) {
        LinearLayout layout=new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL); layout.setPadding(dp(20),dp(8),dp(20),dp(8));
        TextInputLayout name=new TextInputLayout(this); name.setHint("地点名称"); TextInputEditText ni=new TextInputEditText(this); ni.setText(location.name); name.addView(ni); layout.addView(name);
        TextInputLayout note=new TextInputLayout(this); note.setHint("备注"); TextInputEditText no=new TextInputEditText(this); no.setText(location.metadata); note.addView(no); layout.addView(note);
        new MaterialAlertDialogBuilder(this).setTitle("编辑地点").setView(layout).setNegativeButton("取消",null)
                .setPositiveButton("保存",(d,w)->model.editLocation(location.id,ni.getText()==null?location.name:ni.getText().toString().trim(),no.getText()==null?"":no.getText().toString().trim())).show();
    }

    private String statusLabel(Location l) {
        return switch (l.status) {
            case DRAFT -> "草稿 · 未定位";
            case LOCATED -> "已定位 " + Math.round(l.poseConfidence * 100) + "%";
            case NEEDS_RELOCALIZATION -> "需更新定位";
            case ARCHIVED -> "已归档";
        };
    }

    private int statusColor(Location l) {
        return switch (l.status) {
            case DRAFT -> Color.rgb(110, 115, 120);
            case LOCATED -> Color.rgb(20, 140, 50);
            case NEEDS_RELOCALIZATION -> Color.rgb(210, 130, 20);
            case ARCHIVED -> Color.rgb(150, 150, 150);
        };
    }

    private int statusBgColor(Location l) {
        return switch (l.status) {
            case DRAFT -> Color.rgb(240, 242, 244);
            case LOCATED -> Color.rgb(235, 248, 238);
            case NEEDS_RELOCALIZATION -> Color.rgb(255, 245, 230);
            case ARCHIVED -> Color.rgb(245, 245, 245);
        };
    }

    // =========================================================================
    // “我的”页面构建（6 项功能真实业务逻辑）
    // =========================================================================

    private void renderMine() {
        if (mineContent == null) return;
        mineContent.removeAllViews();

        mineContent.addView(text("设置与管理", 26));
        mineContent.addView(text("管理空间地图、系统权限与推理后端", 14));

        LinearLayout spacer = new LinearLayout(this);
        spacer.setPadding(0, dp(12), 0, 0);
        mineContent.addView(spacer);

        // 6 项核心功能入口
        String[][] items = {
                {"扫描与建图", "查看室内空间地图状态，创建或保存基准地图"},
                {"地图管理", "浏览已保存空间地图版本与定位质量"},
                {"权限状态", "检查并管理相机与空间定位必要权限"},
                {"存储管理", "查看本地数据条目与清理/恢复归档数据"},
                {"推理后端", "配置与查看 ONNX Runtime 硬件加速引擎"},
                {"系统诊断", "查看传感器、模型资产与 ARCore 追踪状态"}
        };

        for (String[] it : items) {
            MaterialCardView card = new MaterialCardView(this);
            card.setRadius(dp(12));
            card.setCardBackgroundColor(Color.WHITE);
            card.setStrokeColor(Color.rgb(230, 233, 236));
            card.setStrokeWidth(dp(1));

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(18), dp(14), dp(18), dp(14));

            TextView title = text(it[0], 17);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            box.addView(title);

            TextView subtitle = text(it[1], 13);
            subtitle.setTextColor(Color.rgb(120, 125, 130));
            box.addView(subtitle);

            card.addView(box);
            card.setOnClickListener(v -> onMineItemClicked(it[0]));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, 0, 0, dp(12));
            mineContent.addView(card, lp);
        }
    }

    private void onMineItemClicked(String title) {
        switch (title) {
            case "扫描与建图" -> showScanMappingDialog();
            case "地图管理" -> showMapManagementDialog();
            case "权限状态" -> showPermissionDialog();
            case "存储管理" -> showStorageManagementDialog();
            case "推理后端" -> showInferenceBackendDialog();
            case "诊断", "系统诊断" -> showDiagnosticDialog();
        }
    }

    /**
     * 1. 扫描与建图：查看当前地图状态，支持创建/保存基准地图与重置位姿参考。
     */
    private void showScanMappingDialog() {
        AbsolutePoseService.Snapshot s = poseService.latest();
        String currentMap = s != null && s.mapId() != null ? s.mapId() : "默认地图";
        long version = s != null ? s.referenceVersion() : 1L;

        String msg = "当前活动地图: " + currentMap + "\n"
                + "坐标版本: v" + version + "\n"
                + "位姿解算状态: " + (s != null ? s.status() : "等待相机帧") + "\n\n"
                + "建图说明：ARfind 采用 SuperPoint + LightGlue 视觉管线与 ARCore 联合对齐。您可创建新的基准地图或重置当前位姿对齐。";

        new MaterialAlertDialogBuilder(this)
                .setTitle("扫描与建图")
                .setMessage(msg)
                .setPositiveButton("开始扫描", (d, w) -> {
                    visual.begin();
                    Toast.makeText(this, "扫描已开始，请在 AR 页面移动镜头", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("重置位姿基准", (d, w) -> {
                    poseService.resetReference();
                    Toast.makeText(this, "已重置空间位姿参考", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /**
     * 2. 地图管理：展示数据库中已存地图，支持切换活动地图。
     */
    private void showMapManagementDialog() {
        AppViewModel.UiState state = model.state().getValue();
        List<SpatialMap> maps = state != null ? state.data().maps() : List.of();

        if (maps.isEmpty()) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("地图管理")
                    .setMessage("当前数据库中暂无保存的 SpatialMap。\n可通过“扫描与建图”生成默认基准地图。")
                    .setPositiveButton("确定", null)
                    .show();
            return;
        }

        String[] items = new String[maps.size()];
        for (int i = 0; i < maps.size(); i++) {
            SpatialMap m = maps.get(i);
            items[i] = m.id() + " (v" + m.coordinateVersion() + ") · 质量 " + Math.round(m.quality() * 100) + "%";
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle("已保存地图列表")
                .setItems(items, (dialog, which) -> {
                    SpatialMap selected = maps.get(which);
                    poseService.selectMap(selected.id(), selected.coordinateVersion());
                    Toast.makeText(this, "已切换活动地图为: " + selected.id(), Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 3. 权限状态：动态检查相机与存储权限，支持直接申请或跳转系统设置。
     */
    private void showPermissionDialog() {
        boolean hasCamera = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        String status = "相机权限 (CAMERA): " + (hasCamera ? "✅ 已授予" : "❌ 未授予") + "\n"
                + "网络权限 (INTERNET): ✅ 已在清单配置\n\n"
                + (hasCamera ? "所有核心定位与拍摄权限均已就绪。" : "AR 空间定位需要相机权限，请立即授权。");

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle("权限状态")
                .setMessage(status);

        if (!hasCamera) {
            builder.setPositiveButton("立即申请", (d, w) -> {
                requestPermissions(new String[]{Manifest.permission.CAMERA}, 42);
            });
            builder.setNeutralButton("前往系统设置", (d, w) -> {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.fromParts("package", getPackageName(), null));
                startActivity(intent);
            });
        } else {
            builder.setPositiveButton("确定", null);
        }
        builder.show();
    }

    /**
     * 4. 存储管理：展示数据统计指标，提供数据刷新与归档恢复功能。
     */
    private void showStorageManagementDialog() {
        AppViewModel.UiState s = model.state().getValue();
        int locCount = s != null ? s.data().locations().size() : 0;
        int itemCount = s != null ? s.data().items().size() : 0;
        int mapCount = s != null ? s.data().maps().size() : 0;
        int eventCount = s != null ? s.data().events().size() : 0;

        long archivedCount = s != null ? s.data().locations().stream()
                .filter(l -> l.status == Location.Status.ARCHIVED).count() : 0;

        String msg = "本地数据库 (Room / arfind.db)：\n"
                + "· 地点总数: " + locCount + " (含 " + archivedCount + " 个已归档)\n"
                + "· 物品总数: " + itemCount + "\n"
                + "· 地图记录: " + mapCount + "\n"
                + "· 空间变动事件: " + eventCount + "\n\n"
                + "存储策略：数据采用 JSON payload 字段与外键完整性约束持久化。";

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle("存储管理")
                .setMessage(msg)
                .setPositiveButton("刷新缓存", (d, w) -> {
                    model.refresh();
                    Toast.makeText(this, "数据已刷新", Toast.LENGTH_SHORT).show();
                });

        if (archivedCount > 0) {
            builder.setNeutralButton("恢复所有归档地点", (d, w) -> {
                if (s != null) {
                    for (Location l : s.data().locations()) {
                        if (l.status == Location.Status.ARCHIVED) {
                            model.restore(l.id);
                        }
                    }
                    Toast.makeText(this, "已恢复 " + archivedCount + " 个地点", Toast.LENGTH_SHORT).show();
                }
            });
        }
        builder.setNegativeButton("关闭", null).show();
    }

    /**
     * 5. 推理后端：展示 ONNX Runtime 执行提供程序支持与模型参数。
     */
    private void showInferenceBackendDialog() {
        String msg = "已配置推理提供程序 (Execution Provider)：\n"
                + "· CPU Execution Provider (内置回退)\n"
                + "· XNNPACK (ARM 浮点优化)\n"
                + "· NNAPI (Android 硬件神经网络)\n"
                + "· QNN GPU (高通神经处理单元)\n\n"
                + "模型特征与管线参数：\n"
                + "· 特征提取: SuperPoint FP32 (固定 512 关键点)\n"
                + "· 匹配引擎: LightGlue FP32 (9 层自注意力/交叉注意力)\n"
                + "· 预处理分辨率: 640×480 单通道灰度";

        new MaterialAlertDialogBuilder(this)
                .setTitle("推理后端与模型")
                .setMessage(msg)
                .setPositiveButton("确定", null)
                .show();
    }

    /**
     * 6. 系统诊断：全面检查 ARCore、模型文件完整性与位姿服务。
     */
    private void showDiagnosticDialog() {
        // 检查 ARCore 支持
        ArCoreApk.Availability arAvail = ArCoreApk.getInstance().checkAvailability(this);

        // 检查模型文件是否存在于 assets
        boolean spOk = false, lgOk = false;
        long spLen = 0, lgLen = 0;
        try (var in = getAssets().open("models/superpoint_512.onnx")) {
            spLen = in.available();
            spOk = spLen > 100_000;
        } catch (Exception ignored) {}
        try (var in = getAssets().open("models/superpoint_lightglue.onnx")) {
            lgLen = in.available();
            lgOk = lgLen > 1_000_000;
        } catch (Exception ignored) {}

        AbsolutePoseService.Snapshot snap = poseService.latest();

        String diag = "1. ARCore 支持状态: " + arAvail.name() + "\n"
                + "2. 模型资产检查:\n"
                + "   - superpoint_512.onnx: " + (spOk ? "✅ 正常 (" + (spLen / 1024) + " KB)" : "❌ 缺失") + "\n"
                + "   - superpoint_lightglue.onnx: " + (lgOk ? "✅ 正常 (" + (lgLen / 1024) + " KB)" : "❌ 缺失") + "\n"
                + "3. 空间位姿服务: " + (poseService.isRunning() ? "✅ 正在运行" : "❌ 未启动") + "\n"
                + "   - 最新位姿: " + (snap != null ? "已捕获 (" + snap.status() + ")" : "暂无输入") + "\n"
                + "4. 运行环境: Android API " + android.os.Build.VERSION.SDK_INT + " (" + android.os.Build.SUPPORTED_ABIS[0] + ")";

        new MaterialAlertDialogBuilder(this)
                .setTitle("系统诊断报告")
                .setMessage(diag)
                .setPositiveButton("确定", null)
                .show();
    }

    // =========================================================================
    // 对话框与辅助方法
    // =========================================================================

    private void locationDialog() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(10), dp(20), dp(10));

        TextInputLayout nameField = new TextInputLayout(this);
        nameField.setHint("地点名称 (必填)");
        TextInputEditText nameInput = new TextInputEditText(this);
        nameField.addView(nameInput);
        layout.addView(nameField);

        TextInputLayout noteField = new TextInputLayout(this);
        noteField.setHint("备注说明 (可选)");
        TextInputEditText noteInput = new TextInputEditText(this);
        noteField.addView(noteInput);
        layout.addView(noteField);

        new MaterialAlertDialogBuilder(this)
                .setTitle("新建地点")
                .setView(layout)
                .setNegativeButton("取消", null)
                .setPositiveButton("创建", (d, w) -> {
                    String name = nameInput.getText() == null ? "" : nameInput.getText().toString().trim();
                    String note = noteInput.getText() == null ? "" : noteInput.getText().toString().trim();
                    model.createLocation(name.isBlank() ? "未命名地点" : name, note);
                })
                .show();
    }

    private void itemDialog(String locationId) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(10), dp(20), dp(10));

        TextInputLayout nameField = new TextInputLayout(this);
        nameField.setHint("物品名称 (必填)");
        TextInputEditText nameInput = new TextInputEditText(this);
        nameField.addView(nameInput);
        layout.addView(nameField);

        TextInputLayout noteField = new TextInputLayout(this);
        noteField.setHint("物品备注 (可选)");
        TextInputEditText noteInput = new TextInputEditText(this);
        noteField.addView(noteInput);
        layout.addView(noteField);

        new MaterialAlertDialogBuilder(this)
                .setTitle("添加物品")
                .setView(layout)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String name = nameInput.getText() == null ? "" : nameInput.getText().toString().trim();
                    String note = noteInput.getText() == null ? "" : noteInput.getText().toString().trim();
                    if (!name.isBlank()) {
                        model.addItem(locationId, name, note);
                    }
                })
                .show();
    }

    private TextView text(String v, float s) {
        TextView t = new TextView(this);
        t.setText(v);
        t.setTextSize(s);
        t.setTextColor(Color.rgb(28, 31, 34));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(0, dp(2), 0, dp(2));
        return t;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(4), 0, dp(4));
        return r;
    }

    private TextView metric(String l, int n) {
        TextView t = text(n + "\n" + l, 14);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(Color.WHITE);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, dp(58), 1.0f));
        return t;
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (ar != null) {
            ar.pause();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (poseService != null) {
            poseService.stop();
        }
        if (visual != null) visual.close();
    }
}
