package com.arfind.lab.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import com.arfind.lab.data.ThumbnailStore;
import com.arfind.lab.domain.Item;
import com.arfind.lab.domain.Location;
import com.arfind.lab.feature.AppViewModel;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * 列表顶级页面：
 * - 搜索时直接置顶展示匹配的物品卡片与一键“AR 找它”；
 * - 新增“已取出”待归还快捷筛选；
 * - 地点卡片展示实景缩略图，并提供一键“AR 找它”或“去标注”；
 * - 首次空态提供开箱即用引导卡片（一键扫描房间或新建地点）。
 */
public final class ListPageView {
    public interface Listener {
        void onQueryChanged(String query);
        void onFilterChanged(String filter);
        void onViewModeChanged(String mode);
        void onCreateLocation();
        void onStartRoomScan();
        void onNavigateLocation(Location location);
        void onRefresh();
        void onOpenDetails(Location location, List<Item> items);
        void onAddItem(String locationId);
        void onToggleItem(Item item);
        void onArchiveLocation(Location location);
    }

    private final Context context;
    private final ThumbnailStore thumbnails;
    private final Listener listener;
    private final ScrollView root;
    private final TextView locMetric, itemMetric, takenMetric, roomMetric;
    private final TextInputEditText searchInput;
    private final Map<String, MaterialButton> viewButtons = new LinkedHashMap<>();
    private final Map<String, MaterialButton> filterButtons = new LinkedHashMap<>();
    private final LinearLayout itemsContainer;
    private boolean updatingSearchText;

    public ListPageView(Context context, ThumbnailStore thumbnails, Listener listener) {
        this.context = context;
        this.thumbnails = thumbnails;
        this.listener = listener;

        root = new ScrollView(context);
        root.setFillViewport(true);

        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(UiKit.dp(context, 18), UiKit.dp(context, 18), UiKit.dp(context, 18), UiKit.dp(context, 16));

        // 1. 标题与说明
        TextView title = UiKit.text(context, "找东西", 26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        container.addView(title);
        TextView subtitle = UiKit.text(context, "搜索物品名即可一键 AR 导航定位", 13);
        subtitle.setTextColor(Color.rgb(100, 108, 118));
        container.addView(subtitle);

        // 2. 实用摘要指标栏（收纳点 / 物品 / 已取出 / 房间）
        LinearLayout metrics = UiKit.row(context);
        locMetric = metricCard("收纳点");
        itemMetric = metricCard("物品");
        takenMetric = metricCard("已取出");
        roomMetric = metricCard("房间");
        metrics.addView(locMetric);
        metrics.addView(itemMetric);
        metrics.addView(takenMetric);
        metrics.addView(roomMetric);
        container.addView(metrics);

        // 3. 持久搜索框
        TextInputLayout search = new TextInputLayout(context);
        search.setHint("搜物品或收纳地点（如：护照、剪刀、抽屉）");
        searchInput = new TextInputEditText(context);
        searchInput.setSingleLine();
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!updatingSearchText) {
                    listener.onQueryChanged(s == null ? "" : s.toString());
                }
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        search.addView(searchInput);
        container.addView(search, new LinearLayout.LayoutParams(-1, UiKit.dp(context, 62)));

        // 4. 视图模式切换
        LinearLayout viewRow = UiKit.row(context);
        String[][] viewModes = {{"卡片", "FOLDERS"}, {"时间线", "TIMELINE"}, {"网格", "GRID"}};
        for (String[] pair : viewModes) {
            MaterialButton b = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            b.setText(pair[0]);
            b.setTextSize(13);
            b.setOnClickListener(v -> listener.onViewModeChanged(pair[1]));
            viewButtons.put(pair[1], b);
            viewRow.addView(b, new LinearLayout.LayoutParams(0, UiKit.dp(context, 40), 1.0f));
        }
        container.addView(viewRow);

        // 5. 状态筛选栏（含“已取出”待归还筛选）
        HorizontalScrollView filterScroll = new HorizontalScrollView(context);
        filterScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout filterRow = new LinearLayout(context);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 6));
        String[][] filters = {
                {"全部", "ALL"},
                {"已定位", "LOCATED"},
                {"已取出", "TAKEN"},
                {"待标注", "DRAFT"},
                {"需校准", "NEEDS_RELOCALIZATION"}
        };
        for (String[] f : filters) {
            MaterialButton fb = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            fb.setText(f[0]);
            fb.setTextSize(12);
            fb.setOnClickListener(v -> listener.onFilterChanged(f[1]));
            filterButtons.put(f[1], fb);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, UiKit.dp(context, 36));
            lp.setMargins(0, 0, UiKit.dp(context, 6), 0);
            filterRow.addView(fb, lp);
        }
        filterScroll.addView(filterRow);
        container.addView(filterScroll, new LinearLayout.LayoutParams(-1, -2));

        // 6. 快捷操作行：新建收纳地点
        MaterialButton add = new MaterialButton(context);
        add.setText("新建收纳地点");
        add.setIconResource(android.R.drawable.ic_input_add);
        add.setOnClickListener(v -> listener.onCreateLocation());
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(-1, UiKit.dp(context, 46));
        addLp.setMargins(0, UiKit.dp(context, 2), 0, UiKit.dp(context, 10));
        container.addView(add, addLp);

        // 7. 动态内容区
        itemsContainer = new LinearLayout(context);
        itemsContainer.setOrientation(LinearLayout.VERTICAL);
        container.addView(itemsContainer, new LinearLayout.LayoutParams(-1, -2));

        root.addView(container, new FrameLayout.LayoutParams(-1, -1));
    }

    public View view() { return root; }

    public void render(AppViewModel.UiState s) {
        if (s == null) return;

        int activeLocs = 0;
        Map<String, Location> locMap = new HashMap<>();
        for (Location l : s.data().locations()) {
            locMap.put(l.id, l);
            if (l.status != Location.Status.ARCHIVED) activeLocs++;
        }
        int takenCount = 0;
        for (Item it : s.data().items()) {
            if ("TAKEN".equals(it.status())) takenCount++;
        }
        locMetric.setText(activeLocs + "\n收纳点");
        itemMetric.setText(s.data().items().size() + "\n物品");
        takenMetric.setText(takenCount + "\n已取出");
        roomMetric.setText(s.data().maps().size() + "\n房间");

        String desiredQuery = s.query() == null ? "" : s.query();
        String currentText = searchInput.getText() == null ? "" : searchInput.getText().toString();
        if (!desiredQuery.equals(currentText)) {
            updatingSearchText = true;
            searchInput.setText(desiredQuery);
            searchInput.setSelection(desiredQuery.length());
            updatingSearchText = false;
        }

        String currentView = s.view() == null ? "FOLDERS" : s.view();
        for (var entry : viewButtons.entrySet()) {
            boolean selected = entry.getKey().equals(currentView);
            MaterialButton b = entry.getValue();
            b.setStrokeColor(android.content.res.ColorStateList.valueOf(
                    selected ? Color.rgb(24, 100, 240) : Color.rgb(215, 220, 226)));
            b.setStrokeWidth(UiKit.dp(context, selected ? 2 : 1));
            b.setTextColor(selected ? Color.rgb(24, 100, 240) : Color.rgb(80, 85, 90));
        }

        String currentFilter = s.filter() == null ? "ALL" : s.filter();
        for (var entry : filterButtons.entrySet()) {
            boolean selected = entry.getKey().equals(currentFilter);
            MaterialButton fb = entry.getValue();
            fb.setBackgroundColor(selected ? Color.rgb(230, 240, 255) : Color.TRANSPARENT);
            fb.setTextColor(selected ? Color.rgb(20, 80, 220) : Color.rgb(80, 85, 90));
        }

        itemsContainer.removeAllViews();

        if (s.loading()) {
            TextView loading = UiKit.text(context, "正在加载…", 15);
            loading.setGravity(Gravity.CENTER);
            loading.setPadding(0, UiKit.dp(context, 24), 0, UiKit.dp(context, 24));
            itemsContainer.addView(loading);
            return;
        }
        if (s.error() != null) {
            TextView err = UiKit.text(context, "加载遇到问题：" + s.error(), 14);
            err.setTextColor(Color.rgb(180, 40, 40));
            itemsContainer.addView(err);
            MaterialButton retry = new MaterialButton(context);
            retry.setText("重试");
            retry.setOnClickListener(v -> listener.onRefresh());
            itemsContainer.addView(retry);
            return;
        }

        String q = desiredQuery.toLowerCase(Locale.ROOT).trim();
        Map<String, List<Item>> itemsByLoc = new HashMap<>();
        List<Item> matchedItems = new ArrayList<>();
        for (Item item : s.data().items()) {
            itemsByLoc.computeIfAbsent(item.locationId(), k -> new ArrayList<>()).add(item);
            Location parent = locMap.get(item.locationId());
            if (parent == null || parent.status == Location.Status.ARCHIVED) continue;
            if ("TAKEN".equals(currentFilter)) {
                if ("TAKEN".equals(item.status()) && (q.isEmpty() || item.name().toLowerCase(Locale.ROOT).contains(q))) {
                    matchedItems.add(item);
                }
            } else if (!q.isEmpty() && (item.name().toLowerCase(Locale.ROOT).contains(q)
                    || (item.metadata() != null && item.metadata().toLowerCase(Locale.ROOT).contains(q)))) {
                matchedItems.add(item);
            }
        }

        // 1. “已取出”筛选或关键词搜索命中物品时，直接置顶展示物品卡片 + 一键“AR 找它”
        if (!matchedItems.isEmpty()) {
            TextView secTitle = UiKit.text(context,
                    "TAKEN".equals(currentFilter) ? "已取出待归还 (" + matchedItems.size() + ")" : "找到的物品 (" + matchedItems.size() + ")",
                    15);
            secTitle.setTypeface(Typeface.DEFAULT_BOLD);
            secTitle.setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 6));
            itemsContainer.addView(secTitle);
            for (Item it : matchedItems) {
                Location parent = locMap.get(it.locationId());
                if (parent != null) itemsContainer.addView(buildDirectItemCard(it, parent));
            }
            if ("TAKEN".equals(currentFilter)) return;
        } else if ("TAKEN".equals(currentFilter)) {
            TextView empty = UiKit.text(context, "所有物品都在原位，没有未归还的物品。", 14);
            empty.setTextColor(Color.GRAY);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, UiKit.dp(context, 28), 0, UiKit.dp(context, 28));
            itemsContainer.addView(empty);
            return;
        }

        List<Location> filtered = new ArrayList<>();
        for (Location l : s.data().locations()) {
            if (l.status == Location.Status.ARCHIVED) continue;
            if (!"ALL".equals(currentFilter) && !l.status.name().equals(currentFilter)) continue;
            if (!q.isEmpty()) {
                boolean matchLoc = l.name.toLowerCase(Locale.ROOT).contains(q)
                        || (l.metadata != null && l.metadata.toLowerCase(Locale.ROOT).contains(q));
                boolean matchItem = itemsByLoc.getOrDefault(l.id, List.of()).stream()
                        .anyMatch(i -> i.name().toLowerCase(Locale.ROOT).contains(q));
                if (!matchLoc && !matchItem) continue;
            }
            filtered.add(l);
        }

        if (filtered.isEmpty()) {
            if (q.isEmpty() && "ALL".equals(currentFilter) && activeLocs == 0) {
                itemsContainer.addView(buildOnboardingCard(s.data().maps().isEmpty()));
            } else {
                TextView empty = UiKit.text(context, "没有找到符合条件的地点或物品。", 14);
                empty.setTextColor(Color.GRAY);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(0, UiKit.dp(context, 28), 0, UiKit.dp(context, 28));
                itemsContainer.addView(empty);
            }
            return;
        }

        switch (currentView) {
            case "TIMELINE" -> renderTimeline(filtered, itemsByLoc);
            case "GRID" -> renderGrid(filtered, itemsByLoc);
            default -> renderFolders(filtered, itemsByLoc);
        }
    }

    private View buildDirectItemCard(Item item, Location parent) {
        MaterialCardView card = cardSurface();
        LinearLayout row = UiKit.row(context);
        row.setPadding(UiKit.dp(context, 12), UiKit.dp(context, 10), UiKit.dp(context, 12), UiKit.dp(context, 10));

        Bitmap thumb = thumbnails != null ? thumbnails.load(parent.coverImageUri) : null;
        if (thumb != null) {
            ImageView iv = UiKit.thumbnailView(context, thumb, 48, 48);
            LinearLayout.LayoutParams ilp = (LinearLayout.LayoutParams) iv.getLayoutParams();
            ilp.setMargins(0, 0, UiKit.dp(context, 10), 0);
            row.addView(iv);
        }

        LinearLayout info = new LinearLayout(context);
        info.setOrientation(LinearLayout.VERTICAL);
        boolean taken = "TAKEN".equals(item.status());
        TextView name = UiKit.text(context, item.name() + (taken ? "（已取出）" : ""), 15);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(taken ? Color.rgb(195, 82, 22) : Color.rgb(24, 28, 32));
        info.addView(name);

        TextView loc = UiKit.text(context, "存放在：" + parent.name, 12);
        loc.setTextColor(Color.rgb(95, 104, 114));
        info.addView(loc);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        MaterialButton toggle = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
        toggle.setText(taken ? "放回" : "取出");
        toggle.setTextSize(12);
        toggle.setOnClickListener(v -> listener.onToggleItem(item));
        row.addView(toggle, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 34)));

        MaterialButton findBtn = new MaterialButton(context);
        findBtn.setText(parent.status == Location.Status.LOCATED ? "AR 找它" : "去标注");
        findBtn.setTextSize(12);
        findBtn.setOnClickListener(v -> listener.onNavigateLocation(parent));
        row.addView(findBtn, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 34)));

        card.addView(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, UiKit.dp(context, 8));
        card.setLayoutParams(lp);
        return card;
    }

    private View buildOnboardingCard(boolean noRooms) {
        MaterialCardView card = cardSurface();
        card.setCardBackgroundColor(Color.rgb(240, 246, 255));
        card.setStrokeColor(Color.rgb(185, 212, 252));
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(context, 18), UiKit.dp(context, 16), UiKit.dp(context, 18), UiKit.dp(context, 16));

        TextView title = UiKit.text(context, "开始记住你的收纳空间", 17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);

        TextView desc = UiKit.text(context,
                noRooms
                        ? "1. 扫描你的房间建立空间记忆（约 10 秒）\n2. 在 AR 中对准抽屉或柜子一步放入物品\n3. 以后搜物品名就能用 AR 箭头直接带你找到"
                        : "你已建立房间记忆，现在可以切到 AR 对准抽屉记住物品，或先在这里新建收纳地点。",
                13);
        desc.setTextColor(Color.rgb(70, 82, 96));
        desc.setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 12));
        box.addView(desc);

        LinearLayout row = UiKit.row(context);
        if (noRooms) {
            MaterialButton scanBtn = new MaterialButton(context);
            scanBtn.setText("立即扫描房间");
            scanBtn.setOnClickListener(v -> listener.onStartRoomScan());
            row.addView(scanBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 42), 1f));
        }
        MaterialButton addBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        addBtn.setText("新建收纳地点");
        addBtn.setOnClickListener(v -> listener.onCreateLocation());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiKit.dp(context, 42), 1f);
        if (noRooms) lp.setMargins(UiKit.dp(context, 8), 0, 0, 0);
        row.addView(addBtn, lp);
        box.addView(row);

        card.addView(box);
        return card;
    }

    private void renderFolders(List<Location> locations, Map<String, List<Item>> itemsByLoc) {
        for (Location l : locations) {
            MaterialCardView card = cardSurface();
            LinearLayout box = new LinearLayout(context);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(UiKit.dp(context, 14), UiKit.dp(context, 12), UiKit.dp(context, 14), UiKit.dp(context, 12));

            LinearLayout topRow = UiKit.row(context);
            Bitmap thumb = thumbnails != null ? thumbnails.load(l.coverImageUri) : null;
            if (thumb != null) {
                ImageView iv = UiKit.thumbnailView(context, thumb, 54, 54);
                LinearLayout.LayoutParams ilp = (LinearLayout.LayoutParams) iv.getLayoutParams();
                ilp.setMargins(0, 0, UiKit.dp(context, 12), 0);
                topRow.addView(iv);
            }

            LinearLayout headCol = new LinearLayout(context);
            headCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout titleLine = UiKit.row(context);
            TextView title = UiKit.text(context, l.name, 17);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            titleLine.addView(title, new LinearLayout.LayoutParams(0, -2, 1.0f));

            TextView badge = UiKit.text(context, UiKit.statusLabel(l), 11);
            badge.setTextColor(UiKit.statusColor(l));
            badge.setBackgroundColor(UiKit.statusBgColor(l));
            badge.setPadding(UiKit.dp(context, 8), UiKit.dp(context, 2), UiKit.dp(context, 8), UiKit.dp(context, 2));
            titleLine.addView(badge);
            headCol.addView(titleLine);

            if (l.metadata != null && !l.metadata.isBlank()) {
                TextView note = UiKit.text(context, l.metadata, 12);
                note.setTextColor(Color.rgb(115, 122, 130));
                headCol.addView(note);
            }
            topRow.addView(headCol, new LinearLayout.LayoutParams(0, -2, 1.0f));
            box.addView(topRow);

            List<Item> items = itemsByLoc.getOrDefault(l.id, List.of());
            if (!items.isEmpty()) {
                LinearLayout flow = new LinearLayout(context);
                flow.setOrientation(LinearLayout.HORIZONTAL);
                flow.setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 4));
                for (Item it : items) {
                    MaterialButton chip = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
                    boolean taken = "TAKEN".equals(it.status());
                    chip.setText((taken ? "已取出 · " : "") + it.name());
                    chip.setTextSize(11);
                    chip.setBackgroundColor(taken ? Color.rgb(255, 240, 230) : Color.rgb(235, 248, 238));
                    chip.setTextColor(taken ? Color.rgb(195, 82, 22) : Color.rgb(28, 136, 58));
                    chip.setOnClickListener(v -> listener.onToggleItem(it));
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, UiKit.dp(context, 32));
                    clp.setMargins(0, 0, UiKit.dp(context, 6), 0);
                    flow.addView(chip, clp);
                }
                HorizontalScrollView scroll = new HorizontalScrollView(context);
                scroll.setHorizontalScrollBarEnabled(false);
                scroll.addView(flow);
                box.addView(scroll);
            }

            LinearLayout actions = UiKit.row(context);
            MaterialButton navBtn = new MaterialButton(context);
            navBtn.setText(l.status == Location.Status.LOCATED ? "AR 找它" : "去标注");
            navBtn.setTextSize(12);
            navBtn.setOnClickListener(v -> listener.onNavigateLocation(l));
            actions.addView(navBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 36), 1.0f));

            MaterialButton addBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            addBtn.setText("放物品");
            addBtn.setTextSize(12);
            addBtn.setOnClickListener(v -> listener.onAddItem(l.id));
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, UiKit.dp(context, 36), 1.0f);
            aLp.setMargins(UiKit.dp(context, 6), 0, 0, 0);
            actions.addView(addBtn, aLp);

            MaterialButton archiveBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            archiveBtn.setText("归档");
            archiveBtn.setTextSize(12);
            archiveBtn.setTextColor(Color.rgb(160, 50, 50));
            archiveBtn.setOnClickListener(v -> confirmArchive(l));
            actions.addView(archiveBtn, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 36)));
            box.addView(actions);

            card.addView(box);
            card.setOnClickListener(v -> listener.onOpenDetails(l, items));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, 0, 0, UiKit.dp(context, 10));
            itemsContainer.addView(card, lp);
        }
    }

    private void renderTimeline(List<Location> locations, Map<String, List<Item>> itemsByLoc) {
        List<Location> sorted = new ArrayList<>(locations);
        sorted.sort((a, b) -> Long.compare(b.createdAt, a.createdAt));
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault());

        for (Location l : sorted) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 4));

            LinearLayout axis = new LinearLayout(context);
            axis.setOrientation(LinearLayout.VERTICAL);
            axis.setGravity(Gravity.CENTER_HORIZONTAL);
            axis.setPadding(0, UiKit.dp(context, 4), UiKit.dp(context, 12), 0);
            View dot = new View(context);
            dot.setBackgroundColor(Color.rgb(24, 100, 240));
            axis.addView(dot, new LinearLayout.LayoutParams(UiKit.dp(context, 10), UiKit.dp(context, 10)));
            View line = new View(context);
            line.setBackgroundColor(Color.rgb(210, 215, 220));
            axis.addView(line, new LinearLayout.LayoutParams(UiKit.dp(context, 2), -1, 1.0f));
            row.addView(axis, new LinearLayout.LayoutParams(UiKit.dp(context, 24), -1));

            MaterialCardView card = cardSurface();
            LinearLayout box = new LinearLayout(context);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(UiKit.dp(context, 14), UiKit.dp(context, 10), UiKit.dp(context, 14), UiKit.dp(context, 10));

            TextView time = UiKit.text(context, sdf.format(new Date(l.createdAt)), 12);
            time.setTextColor(Color.rgb(130, 135, 140));
            box.addView(time);

            TextView title = UiKit.text(context, l.name, 16);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            box.addView(title);

            List<Item> items = itemsByLoc.getOrDefault(l.id, List.of());
            TextView summary = UiKit.text(context, UiKit.statusLabel(l) + " · " + items.size() + " 件物品", 13);
            summary.setTextColor(Color.rgb(80, 85, 90));
            box.addView(summary);

            LinearLayout actions = UiKit.row(context);
            MaterialButton navBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            navBtn.setText(l.status == Location.Status.LOCATED ? "AR 找它" : "去标注");
            navBtn.setTextSize(12);
            navBtn.setOnClickListener(v -> listener.onNavigateLocation(l));
            actions.addView(navBtn);

            MaterialButton addBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            addBtn.setText("放物品");
            addBtn.setTextSize(12);
            addBtn.setOnClickListener(v -> listener.onAddItem(l.id));
            actions.addView(addBtn);
            box.addView(actions);

            card.addView(box);
            card.setOnClickListener(v -> listener.onOpenDetails(l, items));
            row.addView(card, new LinearLayout.LayoutParams(0, -2, 1.0f));
            itemsContainer.addView(row);
        }
    }

    private void renderGrid(List<Location> locations, Map<String, List<Item>> itemsByLoc) {
        for (int i = 0; i < locations.size(); i += 2) {
            LinearLayout gridRow = new LinearLayout(context);
            gridRow.setOrientation(LinearLayout.HORIZONTAL);
            gridRow.setPadding(0, 0, 0, UiKit.dp(context, 10));

            Location left = locations.get(i);
            gridRow.addView(buildGridCard(left, itemsByLoc.getOrDefault(left.id, List.of())),
                    new LinearLayout.LayoutParams(0, -2, 1.0f));

            if (i + 1 < locations.size()) {
                View spacer = new View(context);
                gridRow.addView(spacer, new LinearLayout.LayoutParams(UiKit.dp(context, 10), 1));
                Location right = locations.get(i + 1);
                gridRow.addView(buildGridCard(right, itemsByLoc.getOrDefault(right.id, List.of())),
                        new LinearLayout.LayoutParams(0, -2, 1.0f));
            } else {
                gridRow.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1.0f));
            }
            itemsContainer.addView(gridRow);
        }
    }

    private View buildGridCard(Location l, List<Item> items) {
        MaterialCardView card = cardSurface();
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(context, 12), UiKit.dp(context, 10), UiKit.dp(context, 12), UiKit.dp(context, 10));

        TextView title = UiKit.text(context, l.name, 15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        box.addView(title);

        TextView badge = UiKit.text(context, UiKit.statusLabel(l), 11);
        badge.setTextColor(UiKit.statusColor(l));
        box.addView(badge);

        TextView count = UiKit.text(context, items.size() + " 件物品", 12);
        count.setTextColor(Color.rgb(100, 105, 110));
        box.addView(count);

        LinearLayout actions = UiKit.row(context);
        MaterialButton navBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
        navBtn.setText(l.status == Location.Status.LOCATED ? "AR 找它" : "标注");
        navBtn.setTextSize(11);
        navBtn.setOnClickListener(v -> listener.onNavigateLocation(l));
        actions.addView(navBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 34), 1.0f));

        MaterialButton addBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
        addBtn.setText("放物品");
        addBtn.setTextSize(11);
        addBtn.setOnClickListener(v -> listener.onAddItem(l.id));
        actions.addView(addBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 34), 1.0f));
        box.addView(actions);

        card.addView(box);
        card.setOnClickListener(v -> listener.onOpenDetails(l, items));
        return card;
    }

    private void confirmArchive(Location l) {
        new MaterialAlertDialogBuilder(context)
                .setTitle("归档收纳地点")
                .setMessage("归档后“" + l.name + "”将隐藏，随时可在“我的 → 存储与备份”中恢复。")
                .setPositiveButton("归档", (d, w) -> listener.onArchiveLocation(l))
                .setNegativeButton("取消", null)
                .show();
    }

    private MaterialCardView cardSurface() {
        MaterialCardView card = new MaterialCardView(context);
        card.setRadius(UiKit.dp(context, 12));
        card.setCardBackgroundColor(Color.WHITE);
        card.setStrokeColor(Color.rgb(230, 233, 238));
        card.setStrokeWidth(UiKit.dp(context, 1));
        return card;
    }

    private TextView metricCard(String label) {
        TextView t = UiKit.text(context, "0\n" + label, 13);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(Color.WHITE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiKit.dp(context, 54), 1.0f);
        lp.setMargins(UiKit.dp(context, 2), 0, UiKit.dp(context, 2), 0);
        t.setLayoutParams(lp);
        return t;
    }
}
