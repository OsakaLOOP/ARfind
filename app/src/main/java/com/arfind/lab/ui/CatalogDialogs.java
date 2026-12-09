package com.arfind.lab.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.widget.*;
import com.arfind.lab.domain.Item;
import com.arfind.lab.domain.ItemEvent;
import com.arfind.lab.domain.Location;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 地点与物品相关的创建、编辑、详情、移动及事件历史弹窗集合。 */
public final class CatalogDialogs {
    public interface DetailCallbacks {
        void onNavigate(Location location);
        void onEditLocation(Location location);
        void onRelocateInAr(Location location);
        void onAddItem(String locationId);
        void onToggleItem(Item item);
        void onEditItem(Item item);
        void onMoveItem(Item item, String targetLocationId);
        void onDeleteItem(Item item);
    }

    private CatalogDialogs() {}

    public static void showCreateLocation(Context context, String title, BiConsumer<String, String> onConfirm) {
        LinearLayout layout = formContainer(context);
        TextInputEditText nameInput = addField(context, layout, "地点名称 (必填)", "");
        TextInputEditText noteInput = addField(context, layout, "备注说明 (可选)", "");
        new MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setView(layout)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> {
                    String name = textOf(nameInput);
                    String note = textOf(noteInput);
                    onConfirm.accept(name.isBlank() ? "未命名地点" : name, note);
                })
                .show();
    }

    public static void showEditLocation(Context context, Location location, BiConsumer<String, String> onSave) {
        LinearLayout layout = formContainer(context);
        TextInputEditText nameInput = addField(context, layout, "地点名称", location.name);
        TextInputEditText noteInput = addField(context, layout, "备注说明", location.metadata == null ? "" : location.metadata);
        new MaterialAlertDialogBuilder(context)
                .setTitle("编辑地点")
                .setView(layout)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String name = textOf(nameInput);
                    onSave.accept(name.isBlank() ? location.name : name, textOf(noteInput));
                })
                .show();
    }

    public static void showAddItem(Context context, BiConsumer<String, String> onSave) {
        LinearLayout layout = formContainer(context);
        TextInputEditText nameInput = addField(context, layout, "物品名称 (必填)", "");
        TextInputEditText noteInput = addField(context, layout, "物品备注 (可选)", "");
        new MaterialAlertDialogBuilder(context)
                .setTitle("添加物品")
                .setView(layout)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String name = textOf(nameInput);
                    if (!name.isBlank()) {
                        onSave.accept(name, textOf(noteInput));
                    } else {
                        Toast.makeText(context, "物品名称不能为空", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    public static void showEditItem(Context context, Item item, BiConsumer<String, String> onSave) {
        LinearLayout layout = formContainer(context);
        TextInputEditText nameInput = addField(context, layout, "物品名称", item.name());
        TextInputEditText noteInput = addField(context, layout, "物品备注", item.metadata() == null ? "" : item.metadata());
        new MaterialAlertDialogBuilder(context)
                .setTitle("编辑物品")
                .setView(layout)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String name = textOf(nameInput);
                    onSave.accept(name.isBlank() ? item.name() : name, textOf(noteInput));
                })
                .show();
    }

    public static void showMoveItem(Context context, Item item, List<Location> activeLocations,
                                    Consumer<String> onTargetSelected) {
        List<Location> candidates = new ArrayList<>();
        for (Location l : activeLocations) {
            if (l.status != Location.Status.ARCHIVED && !l.id.equals(item.locationId())) {
                candidates.add(l);
            }
        }
        if (candidates.isEmpty()) {
            Toast.makeText(context, "暂无其他可移动的目标地点", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            labels[i] = candidates.get(i).name + "（" + UiKit.statusLabel(candidates.get(i)) + "）";
        }
        new MaterialAlertDialogBuilder(context)
                .setTitle("将“" + item.name() + "”移动至")
                .setItems(labels, (d, which) -> onTargetSelected.accept(candidates.get(which).id))
                .setNegativeButton("取消", null)
                .show();
    }

    public static void showLocationDetails(Context context, Location location, List<Item> items,
                                           List<Location> allLocations, List<ItemEvent> allEvents,
                                           DetailCallbacks callbacks) {
        ScrollView scroll = new ScrollView(context);
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(context, 20), UiKit.dp(context, 12), UiKit.dp(context, 20), UiKit.dp(context, 12));

        String meta = "状态：" + UiKit.statusLabel(location)
                + "\n坐标来源：" + (location.poseSource == null ? "未定位" : location.poseSource)
                + "\n坐标版本：" + (location.coordinateVersion > 0 ? "v" + location.coordinateVersion : "未绑定地图")
                + "\n位置质量：" + Math.round(location.poseConfidence * 100) + "%";
        if (location.metadata != null && !location.metadata.isBlank()) {
            meta += "\n备注：" + location.metadata;
        }
        TextView metaText = UiKit.text(context, meta, 13);
        metaText.setTextColor(Color.rgb(70, 75, 80));
        body.addView(metaText);

        // 快捷操作行：添加物品 + AR 重定位
        LinearLayout quickRow = UiKit.row(context);
        MaterialButton addBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        addBtn.setText("添加物品");
        addBtn.setTextSize(12);
        addBtn.setOnClickListener(v -> callbacks.onAddItem(location.id));
        quickRow.addView(addBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 38), 1f));

        MaterialButton relocBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        relocBtn.setText(location.status == Location.Status.LOCATED ? "更新 AR 定位" : "去 AR 定位");
        relocBtn.setTextSize(12);
        relocBtn.setOnClickListener(v -> callbacks.onRelocateInAr(location));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, UiKit.dp(context, 38), 1f);
        rlp.setMargins(UiKit.dp(context, 8), 0, 0, 0);
        quickRow.addView(relocBtn, rlp);
        body.addView(quickRow);

        // 物品列表（支持取用/归还、编辑、移动、删除）
        TextView itemsHeader = UiKit.text(context, "收纳物品 (" + items.size() + ")", 15);
        itemsHeader.setTypeface(Typeface.DEFAULT_BOLD);
        itemsHeader.setPadding(0, UiKit.dp(context, 10), 0, UiKit.dp(context, 4));
        body.addView(itemsHeader);

        if (items.isEmpty()) {
            TextView empty = UiKit.text(context, "暂无物品，可点击上方“添加物品”。", 13);
            empty.setTextColor(Color.GRAY);
            body.addView(empty);
        } else {
            for (Item it : items) {
                LinearLayout itemRow = UiKit.row(context);
                boolean taken = "TAKEN".equals(it.status());
                TextView name = UiKit.text(context, (taken ? "[已取用] " : "[在库] ") + it.name(), 14);
                name.setTextColor(taken ? Color.rgb(190, 80, 20) : Color.rgb(28, 31, 34));
                itemRow.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));

                MaterialButton manageBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
                manageBtn.setText("管理");
                manageBtn.setTextSize(12);
                manageBtn.setOnClickListener(v -> showItemActionSheet(context, it, allLocations, callbacks));
                itemRow.addView(manageBtn, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 34)));
                body.addView(itemRow);
            }
        }

        // 物品事件历史（ItemEvent）
        Set<String> itemIds = new HashSet<>();
        for (Item it : items) itemIds.add(it.id());
        List<ItemEvent> relatedEvents = new ArrayList<>();
        for (ItemEvent ev : allEvents) {
            if (itemIds.contains(ev.itemId())
                    || location.id.equals(ev.fromLocationId())
                    || location.id.equals(ev.toLocationId())) {
                relatedEvents.add(ev);
                if (relatedEvents.size() >= 8) break;
            }
        }
        TextView eventHeader = UiKit.text(context, "最近变动记录 (" + relatedEvents.size() + ")", 14);
        eventHeader.setTypeface(Typeface.DEFAULT_BOLD);
        eventHeader.setPadding(0, UiKit.dp(context, 12), 0, UiKit.dp(context, 4));
        body.addView(eventHeader);

        if (relatedEvents.isEmpty()) {
            TextView none = UiKit.text(context, "暂无取用、移动或编辑记录。", 12);
            none.setTextColor(Color.GRAY);
            body.addView(none);
        } else {
            SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
            for (ItemEvent ev : relatedEvents) {
                String line = sdf.format(new Date(ev.occurredAt())) + " · " + UiKit.eventTypeLabel(ev.type());
                if (ev.note() != null && !ev.note().isBlank()) line += "（" + ev.note() + "）";
                TextView evView = UiKit.text(context, line, 12);
                evView.setTextColor(Color.rgb(100, 105, 110));
                body.addView(evView);
            }
        }

        scroll.addView(body);
        new MaterialAlertDialogBuilder(context)
                .setTitle(location.name)
                .setView(scroll)
                .setPositiveButton("导航", (d, w) -> callbacks.onNavigate(location))
                .setNeutralButton("编辑", (d, w) -> callbacks.onEditLocation(location))
                .setNegativeButton("关闭", null)
                .show();
    }

    private static void showItemActionSheet(Context context, Item item, List<Location> allLocations,
                                            DetailCallbacks callbacks) {
        boolean taken = "TAKEN".equals(item.status());
        String[] options = {
                taken ? "标记为已归还" : "标记为已取用",
                "编辑名称与备注",
                "移动到其他地点",
                "删除物品"
        };
        new MaterialAlertDialogBuilder(context)
                .setTitle(item.name())
                .setItems(options, (d, which) -> {
                    switch (which) {
                        case 0 -> callbacks.onToggleItem(item);
                        case 1 -> callbacks.onEditItem(item);
                        case 2 -> showMoveItem(context, item, allLocations, targetId -> callbacks.onMoveItem(item, targetId));
                        case 3 -> new MaterialAlertDialogBuilder(context)
                                .setTitle("删除物品")
                                .setMessage("确定删除物品“" + item.name() + "”吗？")
                                .setPositiveButton("删除", (dd, ww) -> callbacks.onDeleteItem(item))
                                .setNegativeButton("取消", null)
                                .show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static LinearLayout formContainer(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(UiKit.dp(context, 20), UiKit.dp(context, 10), UiKit.dp(context, 20), UiKit.dp(context, 10));
        return layout;
    }

    private static TextInputEditText addField(Context context, LinearLayout parent, String hint, String value) {
        TextInputLayout field = new TextInputLayout(context);
        field.setHint(hint);
        TextInputEditText input = new TextInputEditText(context);
        input.setText(value);
        field.addView(input);
        parent.addView(field);
        return input;
    }

    private static String textOf(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString().trim();
    }
}
