package com.arfind.lab.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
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
 * 列表顶级页面：拆分固定搜索/筛选头部与动态内容区，避免输入搜索词时重建输入框导致失焦。
 */
public final class ListPageView {
    public interface Listener {
        void onQueryChanged(String query);
        void onFilterChanged(String filter);
        void onViewModeChanged(String mode);
        void onCreateLocation();
        void onRefresh();
        void onOpenDetails(Location location, List<Item> items);
        void onAddItem(String locationId);
        void onToggleItem(Item item);
        void onArchiveLocation(Location location);
    }

    private final Context context;
    private final Listener listener;
    private final ScrollView root;
    private final TextView offlineBanner;
    private final TextView locMetric, locatedMetric, itemMetric, mapMetric;
    private final TextInputEditText searchInput;
    private final Map<String, MaterialButton> viewButtons = new LinkedHashMap<>();
    private final Map<String, MaterialButton> filterButtons = new LinkedHashMap<>();
    private final LinearLayout itemsContainer;
    private boolean updatingSearchText;

    public ListPageView(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;

        root = new ScrollView(context);
        root.setFillViewport(true);

        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(UiKit.dp(context, 20), UiKit.dp(context, 18), UiKit.dp(context, 20), UiKit.dp(context, 16));

        // 1. 离线横幅
        offlineBanner = UiKit.offlineBanner(context);
        offlineBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams obLp = new LinearLayout.LayoutParams(-1, -2);
        obLp.setMargins(0, 0, 0, UiKit.dp(context, 10));
        container.addView(offlineBanner, obLp);

        // 2. 标题与说明
        TextView title = UiKit.text(context, "我的空间", 26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        container.addView(title);
        TextView subtitle = UiKit.text(context, "长期记录收纳地点与物品", 14);
        subtitle.setTextColor(Color.rgb(100, 105, 110));
        container.addView(subtitle);

        // 3. 统计指标栏（仅统计未归档有效地点）
        LinearLayout metrics = UiKit.row(context);
        locMetric = metricCard("地点");
        locatedMetric = metricCard("已定位");
        itemMetric = metricCard("物品");
        mapMetric = metricCard("地图");
        metrics.addView(locMetric);
        metrics.addView(locatedMetric);
        metrics.addView(itemMetric);
        metrics.addView(mapMetric);
        container.addView(metrics);

        // 4. 持久搜索框（不随数据刷新销毁）
        TextInputLayout search = new TextInputLayout(context);
        search.setHint("搜索地点或物品名称");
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

        // 5. 视图模式切换
        LinearLayout viewRow = UiKit.row(context);
        String[][] viewModes = {{"文件夹", "FOLDERS"}, {"时间线", "TIMELINE"}, {"紧凑网格", "GRID"}};
        for (String[] pair : viewModes) {
            MaterialButton b = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            b.setText(pair[0]);
            b.setTextSize(13);
            b.setOnClickListener(v -> listener.onViewModeChanged(pair[1]));
            viewButtons.put(pair[1], b);
            viewRow.addView(b, new LinearLayout.LayoutParams(0, UiKit.dp(context, 42), 1.0f));
        }
        container.addView(viewRow);

        // 6. 状态筛选栏
        HorizontalScrollView filterScroll = new HorizontalScrollView(context);
        filterScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout filterRow = new LinearLayout(context);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 6));
        String[][] filters = {{"全部", "ALL"}, {"草稿", "DRAFT"}, {"已定位", "LOCATED"}, {"需更新", "NEEDS_RELOCALIZATION"}};
        for (String[] f : filters) {
            MaterialButton fb = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            fb.setText(f[0]);
            fb.setTextSize(12);
            fb.setOnClickListener(v -> listener.onFilterChanged(f[1]));
            filterButtons.put(f[1], fb);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, UiKit.dp(context, 38));
            lp.setMargins(0, 0, UiKit.dp(context, 8), 0);
            filterRow.addView(fb, lp);
        }
        filterScroll.addView(filterRow);
        container.addView(filterScroll, new LinearLayout.LayoutParams(-1, -2));

        // 7. 新建地点按钮
        MaterialButton add = new MaterialButton(context);
        add.setText("新建地点");
        add.setIconResource(android.R.drawable.ic_input_add);
        add.setOnClickListener(v -> listener.onCreateLocation());
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(-1, UiKit.dp(context, 48));
        addLp.setMargins(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 10));
        container.addView(add, addLp);

        // 8. 动态内容区
        itemsContainer = new LinearLayout(context);
        itemsContainer.setOrientation(LinearLayout.VERTICAL);
        container.addView(itemsContainer, new LinearLayout.LayoutParams(-1, -2));

        root.addView(container, new FrameLayout.LayoutParams(-1, -1));
    }

    public View view() { return root; }

    public void setOffline(boolean offline) {
        offlineBanner.setVisibility(offline ? View.VISIBLE : View.GONE);
    }

    public void render(AppViewModel.UiState s) {
        if (s == null) return;

        // 统计有效（未归档）地点、已定位地点、物品与地图数量
        int activeLocs = 0, locatedLocs = 0;
        for (Location l : s.data().locations()) {
            if (l.status == Location.Status.ARCHIVED) continue;
            activeLocs++;
            if (l.status == Location.Status.LOCATED) locatedLocs++;
        }
        locMetric.setText(activeLocs + "\n地点");
        locatedMetric.setText(locatedLocs + "\n已定位");
        itemMetric.setText(s.data().items().size() + "\n物品");
        mapMetric.setText(s.data().maps().size() + "\n地图");

        // 同步搜索词但不破坏输入焦点
        String desiredQuery = s.query() == null ? "" : s.query();
        String currentText = searchInput.getText() == null ? "" : searchInput.getText().toString();
        if (!desiredQuery.equals(currentText)) {
            updatingSearchText = true;
            searchInput.setText(desiredQuery);
            searchInput.setSelection(desiredQuery.length());
            updatingSearchText = false;
        }

        // 高亮视图模式和筛选按钮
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
            TextView loading = UiKit.text(context, "正在加载数据…", 15);
            loading.setGravity(Gravity.CENTER);
            loading.setPadding(0, UiKit.dp(context, 24), 0, UiKit.dp(context, 24));
            itemsContainer.addView(loading);
            return;
        }
        if (s.error() != null) {
            TextView err = UiKit.text(context, "加载失败：" + s.error(), 15);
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
        for (Item item : s.data().items()) {
            itemsByLoc.computeIfAbsent(item.locationId(), k -> new ArrayList<>()).add(item);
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
            TextView empty = UiKit.text(context,
                    q.isEmpty() && "ALL".equals(currentFilter)
                            ? "当前暂无收纳地点，点击上方“新建地点”开始记录。"
                            : "没有找到符合条件的地点或物品。", 15);
            empty.setTextColor(Color.GRAY);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, UiKit.dp(context, 30), 0, UiKit.dp(context, 30));
            itemsContainer.addView(empty);
            return;
        }

        switch (currentView) {
            case "TIMELINE" -> renderTimeline(filtered, itemsByLoc);
            case "GRID" -> renderGrid(filtered, itemsByLoc);
            default -> renderFolders(filtered, itemsByLoc);
        }
    }

    private void renderFolders(List<Location> locations, Map<String, List<Item>> itemsByLoc) {
        for (Location l : locations) {
            MaterialCardView card = cardSurface();
            LinearLayout box = new LinearLayout(context);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(UiKit.dp(context, 16), UiKit.dp(context, 14), UiKit.dp(context, 16), UiKit.dp(context, 14));

            LinearLayout header = UiKit.row(context);
            TextView title = UiKit.text(context, l.name, 18);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            header.addView(title, new LinearLayout.LayoutParams(0, -2, 1.0f));

            TextView badge = UiKit.text(context, UiKit.statusLabel(l), 12);
            badge.setTextColor(UiKit.statusColor(l));
            badge.setBackgroundColor(UiKit.statusBgColor(l));
            badge.setPadding(UiKit.dp(context, 8), UiKit.dp(context, 3), UiKit.dp(context, 8), UiKit.dp(context, 3));
            header.addView(badge);
            box.addView(header);

            if (l.metadata != null && !l.metadata.isBlank()) {
                TextView note = UiKit.text(context, l.metadata, 13);
                note.setTextColor(Color.rgb(120, 125, 130));
                box.addView(note);
            }

            List<Item> items = itemsByLoc.getOrDefault(l.id, List.of());
            TextView itemsTitle = UiKit.text(context, "收纳物品 (" + items.size() + ")：", 13);
            itemsTitle.setTextColor(Color.rgb(100, 105, 110));
            box.addView(itemsTitle);

            if (items.isEmpty()) {
                TextView none = UiKit.text(context, "暂无物品，点击下方按钮添加", 12);
                none.setTextColor(Color.GRAY);
                box.addView(none);
            } else {
                LinearLayout flow = new LinearLayout(context);
                flow.setOrientation(LinearLayout.HORIZONTAL);
                flow.setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 4));
                for (Item it : items) {
                    MaterialButton chip = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
                    boolean taken = "TAKEN".equals(it.status());
                    chip.setText((taken ? "[已取用] " : "[在库] ") + it.name());
                    chip.setTextSize(11);
                    chip.setBackgroundColor(taken ? Color.rgb(255, 240, 230) : Color.rgb(235, 248, 238));
                    chip.setTextColor(taken ? Color.rgb(200, 80, 20) : Color.rgb(30, 140, 60));
                    chip.setOnClickListener(v -> listener.onToggleItem(it));
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, UiKit.dp(context, 34));
                    clp.setMargins(0, 0, UiKit.dp(context, 6), 0);
                    flow.addView(chip, clp);
                }
                HorizontalScrollView scroll = new HorizontalScrollView(context);
                scroll.setHorizontalScrollBarEnabled(false);
                scroll.addView(flow);
                box.addView(scroll);
            }

            LinearLayout actions = UiKit.row(context);
            MaterialButton addBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            addBtn.setText("添加物品");
            addBtn.setTextSize(12);
            addBtn.setOnClickListener(v -> listener.onAddItem(l.id));
            actions.addView(addBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 38), 1.0f));

            MaterialButton archiveBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            archiveBtn.setText("归档");
            archiveBtn.setTextSize(12);
            archiveBtn.setTextColor(Color.rgb(160, 40, 40));
            archiveBtn.setOnClickListener(v -> confirmArchive(l));
            actions.addView(archiveBtn, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 38)));
            box.addView(actions);

            card.addView(box);
            card.setOnClickListener(v -> listener.onOpenDetails(l, items));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, 0, 0, UiKit.dp(context, 12));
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
            TextView summary = UiKit.text(context, "状态: " + UiKit.statusLabel(l) + " · 物品: " + items.size() + " 件", 13);
            summary.setTextColor(Color.rgb(80, 85, 90));
            box.addView(summary);

            LinearLayout actions = UiKit.row(context);
            MaterialButton addBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            addBtn.setText("添加物品");
            addBtn.setTextSize(12);
            addBtn.setOnClickListener(v -> listener.onAddItem(l.id));
            actions.addView(addBtn);

            MaterialButton archiveBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            archiveBtn.setText("归档");
            archiveBtn.setTextSize(12);
            archiveBtn.setTextColor(Color.rgb(160, 40, 40));
            archiveBtn.setOnClickListener(v -> confirmArchive(l));
            actions.addView(archiveBtn);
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

        TextView count = UiKit.text(context, "物品: " + items.size() + " 件", 12);
        count.setTextColor(Color.rgb(100, 105, 110));
        box.addView(count);

        LinearLayout actions = UiKit.row(context);
        MaterialButton addBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
        addBtn.setText("添加");
        addBtn.setTextSize(11);
        addBtn.setOnClickListener(v -> listener.onAddItem(l.id));
        actions.addView(addBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 34), 1.0f));

        MaterialButton arcBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
        arcBtn.setText("归档");
        arcBtn.setTextSize(11);
        arcBtn.setTextColor(Color.rgb(160, 40, 40));
        arcBtn.setOnClickListener(v -> confirmArchive(l));
        actions.addView(arcBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 34), 1.0f));
        box.addView(actions);

        card.addView(box);
        card.setOnClickListener(v -> listener.onOpenDetails(l, items));
        return card;
    }

    private void confirmArchive(Location l) {
        new MaterialAlertDialogBuilder(context)
                .setTitle("确认归档")
                .setMessage("确定要归档地点“" + l.name + "”吗？归档后可在“我的 -> 存储管理”中恢复。")
                .setPositiveButton("归档", (d, w) -> listener.onArchiveLocation(l))
                .setNegativeButton("取消", null)
                .show();
    }

    private MaterialCardView cardSurface() {
        MaterialCardView card = new MaterialCardView(context);
        card.setRadius(UiKit.dp(context, 12));
        card.setCardBackgroundColor(Color.WHITE);
        card.setStrokeColor(Color.rgb(230, 233, 236));
        card.setStrokeWidth(UiKit.dp(context, 1));
        return card;
    }

    private TextView metricCard(String label) {
        TextView t = UiKit.text(context, "0\n" + label, 13);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(Color.WHITE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiKit.dp(context, 56), 1.0f);
        lp.setMargins(UiKit.dp(context, 2), 0, UiKit.dp(context, 2), 0);
        t.setLayoutParams(lp);
        return t;
    }
}
