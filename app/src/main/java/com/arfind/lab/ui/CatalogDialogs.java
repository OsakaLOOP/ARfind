package com.arfind.lab.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.widget.*;
import com.arfind.lab.data.ThumbnailStore;
import com.arfind.lab.domain.Item;
import com.arfind.lab.domain.ItemEvent;
import com.arfind.lab.domain.Location;
import com.arfind.lab.domain.SpatialMap;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 地点与物品相关的消费级交互弹窗：支持一步放物、家居快捷预设、实景照片预览与变动记录。 */
public final class CatalogDialogs {
    public interface QuickCaptureCallback {
        void onConfirm(String locationName, String locationNote, String itemName, String itemNote);
    }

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

    private static final String[] HOME_PRESETS = {
            "书桌抽屉", "玄关柜", "茶几", "床头柜", "衣柜", "工具箱", "客厅电视柜"
    };

    private CatalogDialogs() {}

    /**
     * 一步随手记录（One-Shot Capture）：在单个弹窗中同时记住收纳地点与放入的物品，
     * 提供高频家居快捷标签，减少手机打字摩擦。
     */
    public static void showQuickCapture(Context context, boolean spaceReady, QuickCaptureCallback callback) {
        ScrollView scroll = new ScrollView(context);
        LinearLayout layout = formContainer(context);

        TextView tip = UiKit.text(context,
                spaceReady
                        ? "将同时保存实景画面与空间位置，下次可直接用 AR 导航找到。"
                        : "将保存当前实景画面记住这里；建立房间空间后可随时补充 AR 导航。",
                12);
        tip.setTextColor(Color.rgb(85, 95, 108));
        layout.addView(tip);

        TextInputEditText itemInput = addField(context, layout, "放入的物品（可选，如：护照、备用钥匙）", "");
        TextInputEditText locInput = addField(context, layout, "收纳地点名称（必填，如：书桌右侧抽屉）", "");

        // 常用家居快捷预设
        HorizontalScrollView presetScroll = new HorizontalScrollView(context);
        presetScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout presetRow = new LinearLayout(context);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        presetRow.setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 6));
        for (String preset : HOME_PRESETS) {
            MaterialButton chip = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            chip.setText(preset);
            chip.setTextSize(11);
            chip.setBackgroundColor(Color.rgb(236, 242, 252));
            chip.setTextColor(Color.rgb(28, 92, 210));
            chip.setOnClickListener(v -> {
                locInput.setText(preset);
                locInput.setSelection(preset.length());
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, UiKit.dp(context, 32));
            lp.setMargins(0, 0, UiKit.dp(context, 6), 0);
            presetRow.addView(chip, lp);
        }
        presetScroll.addView(presetRow);
        layout.addView(presetScroll);

        TextInputEditText noteInput = addField(context, layout, "补充备注（可选，如：第二层黑色收纳盒内）", "");
        scroll.addView(layout);

        new MaterialAlertDialogBuilder(context)
                .setTitle("记住这里")
                .setView(scroll)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String locName = textOf(locInput);
                    String itemName = textOf(itemInput);
                    String note = textOf(noteInput);
                    if (locName.isBlank()) {
                        locName = itemName.isBlank() ? "收纳地点" : (itemName + "存放处");
                    }
                    callback.onConfirm(locName, note, itemName, "");
                })
                .show();
    }

    public static void showCreateLocation(Context context, String title, BiConsumer<String, String> onConfirm) {
        LinearLayout layout = formContainer(context);
        TextInputEditText nameInput = addField(context, layout, "地点名称（如：书桌抽屉）", "");

        HorizontalScrollView presetScroll = new HorizontalScrollView(context);
        presetScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout presetRow = new LinearLayout(context);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        presetRow.setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 6));
        for (String preset : HOME_PRESETS) {
            MaterialButton chip = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
            chip.setText(preset);
            chip.setTextSize(11);
            chip.setBackgroundColor(Color.rgb(236, 242, 252));
            chip.setTextColor(Color.rgb(28, 92, 210));
            chip.setOnClickListener(v -> {
                nameInput.setText(preset);
                nameInput.setSelection(preset.length());
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, UiKit.dp(context, 32));
            lp.setMargins(0, 0, UiKit.dp(context, 6), 0);
            presetRow.addView(chip, lp);
        }
        presetScroll.addView(presetRow);
        layout.addView(presetScroll);

        TextInputEditText noteInput = addField(context, layout, "备注说明（可选）", "");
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
        TextInputEditText nameInput = addField(context, layout, "物品名称（必填）", "");
        TextInputEditText noteInput = addField(context, layout, "物品备注（可选）", "");
        new MaterialAlertDialogBuilder(context)
                .setTitle("放入物品")
                .setView(layout)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String name = textOf(nameInput);
                    if (!name.isBlank()) {
                        onSave.accept(name, textOf(noteInput));
                    } else {
                        Toast.makeText(context, "请输入物品名称", Toast.LENGTH_SHORT).show();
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
            Toast.makeText(context, "暂无其他收纳地点可移入", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            labels[i] = candidates.get(i).name + "（" + UiKit.statusLabel(candidates.get(i)) + "）";
        }
        new MaterialAlertDialogBuilder(context)
                .setTitle("将“" + item.name() + "”移至")
                .setItems(labels, (d, which) -> onTargetSelected.accept(candidates.get(which).id))
                .setNegativeButton("取消", null)
                .show();
    }

    public static void showLocationDetails(Context context, Location location, List<Item> items,
                                           List<Location> allLocations, List<SpatialMap> allMaps,
                                           List<ItemEvent> allEvents, ThumbnailStore thumbnails,
                                           DetailCallbacks callbacks) {
        ScrollView scroll = new ScrollView(context);
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(context, 20), UiKit.dp(context, 12), UiKit.dp(context, 20), UiKit.dp(context, 12));

        // 实景参考照片（若有）
        Bitmap cover = thumbnails != null ? thumbnails.load(location.coverImageUri) : null;
        if (cover != null) {
            ImageView img = new ImageView(context);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setImageBitmap(cover);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(-1, UiKit.dp(context, 150));
            ilp.setMargins(0, 0, 0, UiKit.dp(context, 10));
            body.addView(img, ilp);
        }

        String roomName = resolveRoomName(location.mapId, allMaps);
        StringBuilder meta = new StringBuilder();
        meta.append("定位状态：").append(UiKit.statusLabel(location));
        if (roomName != null) {
            meta.append("\n所在房间：").append(roomName);
        }
        if (location.metadata != null && !location.metadata.isBlank()) {
            meta.append("\n备注：").append(location.metadata);
        }
        TextView metaText = UiKit.text(context, meta.toString(), 13);
        metaText.setTextColor(Color.rgb(70, 75, 82));
        body.addView(metaText);

        LinearLayout quickRow = UiKit.row(context);
        MaterialButton addBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        addBtn.setText("放入物品");
        addBtn.setTextSize(12);
        addBtn.setOnClickListener(v -> callbacks.onAddItem(location.id));
        quickRow.addView(addBtn, new LinearLayout.LayoutParams(0, UiKit.dp(context, 38), 1f));

        MaterialButton relocBtn = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        relocBtn.setText(location.status == Location.Status.LOCATED ? "更新位置" : "去标注位置");
        relocBtn.setTextSize(12);
        relocBtn.setOnClickListener(v -> callbacks.onRelocateInAr(location));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, UiKit.dp(context, 38), 1f);
        rlp.setMargins(UiKit.dp(context, 8), 0, 0, 0);
        quickRow.addView(relocBtn, rlp);
        body.addView(quickRow);

        TextView itemsHeader = UiKit.text(context, "存放物品 (" + items.size() + ")", 15);
        itemsHeader.setTypeface(Typeface.DEFAULT_BOLD);
        itemsHeader.setPadding(0, UiKit.dp(context, 10), 0, UiKit.dp(context, 4));
        body.addView(itemsHeader);

        if (items.isEmpty()) {
            TextView empty = UiKit.text(context, "暂无物品，可点击上方“放入物品”。", 13);
            empty.setTextColor(Color.GRAY);
            body.addView(empty);
        } else {
            for (Item it : items) {
                LinearLayout itemRow = UiKit.row(context);
                boolean taken = "TAKEN".equals(it.status());
                TextView name = UiKit.text(context, (taken ? "已取出 · " : "") + it.name(), 14);
                name.setTextColor(taken ? Color.rgb(195, 82, 22) : Color.rgb(28, 31, 34));
                itemRow.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));

                MaterialButton manageBtn = new MaterialButton(context, null, android.R.attr.borderlessButtonStyle);
                manageBtn.setText("管理");
                manageBtn.setTextSize(12);
                manageBtn.setOnClickListener(v -> showItemActionSheet(context, it, allLocations, callbacks));
                itemRow.addView(manageBtn, new LinearLayout.LayoutParams(-2, UiKit.dp(context, 34)));
                body.addView(itemRow);
            }
        }

        Set<String> itemIds = new HashSet<>();
        for (Item it : items) itemIds.add(it.id());
        List<ItemEvent> relatedEvents = new ArrayList<>();
        for (ItemEvent ev : allEvents) {
            if (itemIds.contains(ev.itemId())
                    || location.id.equals(ev.fromLocationId())
                    || location.id.equals(ev.toLocationId())) {
                relatedEvents.add(ev);
                if (relatedEvents.size() >= 6) break;
            }
        }
        if (!relatedEvents.isEmpty()) {
            TextView eventHeader = UiKit.text(context, "最近记录", 14);
            eventHeader.setTypeface(Typeface.DEFAULT_BOLD);
            eventHeader.setPadding(0, UiKit.dp(context, 12), 0, UiKit.dp(context, 4));
            body.addView(eventHeader);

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
                .setPositiveButton(location.status == Location.Status.LOCATED ? "AR 找它" : "去标注",
                        (d, w) -> callbacks.onNavigate(location))
                .setNeutralButton("编辑", (d, w) -> callbacks.onEditLocation(location))
                .setNegativeButton("关闭", null)
                .show();
    }

    private static String resolveRoomName(String mapId, List<SpatialMap> maps) {
        if (mapId == null || maps == null) return null;
        for (SpatialMap m : maps) {
            if (mapId.equals(m.id())) return m.name();
        }
        return null;
    }

    private static void showItemActionSheet(Context context, Item item, List<Location> allLocations,
                                            DetailCallbacks callbacks) {
        boolean taken = "TAKEN".equals(item.status());
        String[] options = {
                taken ? "标记为已放回" : "标记为已取出",
                "编辑名称与备注",
                "移至其他地点",
                "移除物品"
        };
        new MaterialAlertDialogBuilder(context)
                .setTitle(item.name())
                .setItems(options, (d, which) -> {
                    switch (which) {
                        case 0 -> callbacks.onToggleItem(item);
                        case 1 -> callbacks.onEditItem(item);
                        case 2 -> showMoveItem(context, item, allLocations, targetId -> callbacks.onMoveItem(item, targetId));
                        case 3 -> new MaterialAlertDialogBuilder(context)
                                .setTitle("移除物品")
                                .setMessage("确定移除物品“" + item.name() + "”吗？")
                                .setPositiveButton("移除", (dd, ww) -> callbacks.onDeleteItem(item))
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
