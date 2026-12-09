package com.arfind.lab.data;

import com.arfind.lab.domain.*;
import org.json.*;
import java.util.*;

/**
 * 本地优先数据备份与恢复工具：将地点、物品、变动记录与房间元信息序列化为标准 JSON，
 * 支持用户一键备份与跨设备恢复（纯 Java 实现，无 Android 依赖）。
 */
public final class CatalogBackup {
    public static final int SCHEMA_VERSION = 1;

    public record BackupData(long exportedAt, List<Location> locations, List<Item> items,
                             List<SpatialMap> maps, List<ItemEvent> events) {}

    private CatalogBackup() {}

    public static String exportJson(CatalogUseCases.State state) {
        try {
            JSONObject root = new JSONObject();
            root.put("schemaVersion", SCHEMA_VERSION);
            root.put("exportedAt", System.currentTimeMillis());

            JSONArray mapsArr = new JSONArray();
            for (SpatialMap m : state.maps()) {
                mapsArr.put(new JSONObject()
                        .put("id", m.id())
                        .put("name", m.name())
                        .put("coordinateVersion", m.coordinateVersion())
                        .put("keyframes", m.keyframes())
                        .put("points", m.points())
                        .put("quality", m.quality())
                        .put("assetPath", m.assetPath() == null ? JSONObject.NULL : m.assetPath())
                        .put("cloudAnchorId", m.cloudAnchorId() == null ? JSONObject.NULL : m.cloudAnchorId())
                        .put("createdAt", m.createdAt())
                        .put("updatedAt", m.updatedAt()));
            }
            root.put("maps", mapsArr);

            JSONArray locsArr = new JSONArray();
            for (Location l : state.locations()) {
                JSONObject o = new JSONObject()
                        .put("id", l.id)
                        .put("name", l.name)
                        .put("coverImageUri", l.coverImageUri == null ? JSONObject.NULL : l.coverImageUri)
                        .put("metadata", l.metadata == null ? "" : l.metadata)
                        .put("createdAt", l.createdAt)
                        .put("updatedAt", l.updatedAt)
                        .put("mapId", l.mapId == null ? JSONObject.NULL : l.mapId)
                        .put("coordinateVersion", l.coordinateVersion)
                        .put("poseSource", l.poseSource == null ? JSONObject.NULL : l.poseSource)
                        .put("poseConfidence", l.poseConfidence)
                        .put("status", l.status.name());
                if (l.mapFromLocation != null) o.put("mapFromLocation", toJsonArray(l.mapFromLocation));
                if (l.covariance6x6 != null) o.put("covariance6x6", toJsonArray(l.covariance6x6));
                locsArr.put(o);
            }
            root.put("locations", locsArr);

            JSONArray itemsArr = new JSONArray();
            for (Item it : state.items()) {
                itemsArr.put(new JSONObject()
                        .put("id", it.id())
                        .put("locationId", it.locationId())
                        .put("name", it.name())
                        .put("imageUris", it.imageUris() == null ? JSONObject.NULL : it.imageUris())
                        .put("metadata", it.metadata() == null ? "" : it.metadata())
                        .put("createdAt", it.createdAt())
                        .put("updatedAt", it.updatedAt())
                        .put("status", it.status()));
            }
            root.put("items", itemsArr);

            JSONArray eventsArr = new JSONArray();
            for (ItemEvent ev : state.events()) {
                eventsArr.put(new JSONObject()
                        .put("id", ev.id())
                        .put("itemId", ev.itemId())
                        .put("type", ev.type())
                        .put("occurredAt", ev.occurredAt())
                        .put("fromLocationId", ev.fromLocationId() == null ? JSONObject.NULL : ev.fromLocationId())
                        .put("toLocationId", ev.toLocationId() == null ? JSONObject.NULL : ev.toLocationId())
                        .put("note", ev.note() == null ? "" : ev.note())
                        .put("source", ev.source() == null ? "USER" : ev.source()));
            }
            root.put("events", eventsArr);

            return root.toString(2);
        } catch (JSONException e) {
            throw new IllegalStateException("导出备份失败", e);
        }
    }

    public static BackupData parseJson(String raw) {
        if (raw == null || raw.isBlank()) throw new IllegalArgumentException("备份内容为空");
        try {
            JSONObject root = new JSONObject(raw);
            int version = root.optInt("schemaVersion", 0);
            if (version != SCHEMA_VERSION) {
                throw new IllegalArgumentException("不支持的备份格式版本：" + version);
            }
            long exportedAt = root.optLong("exportedAt", 0L);

            List<SpatialMap> maps = new ArrayList<>();
            JSONArray mapsArr = root.optJSONArray("maps");
            if (mapsArr != null) {
                for (int i = 0; i < mapsArr.length(); i++) {
                    JSONObject o = mapsArr.getJSONObject(i);
                    maps.add(new SpatialMap(
                            o.getString("id"), o.getString("name"), o.optInt("coordinateVersion", 1),
                            o.optInt("keyframes", 0), o.optInt("points", 0), o.optDouble("quality", 0),
                            optNull(o, "assetPath"), optNull(o, "cloudAnchorId"),
                            o.optLong("createdAt", 0L), o.optLong("updatedAt", 0L)));
                }
            }

            List<Location> locations = new ArrayList<>();
            JSONArray locsArr = root.optJSONArray("locations");
            if (locsArr != null) {
                for (int i = 0; i < locsArr.length(); i++) {
                    JSONObject o = locsArr.getJSONObject(i);
                    locations.add(new Location(
                            o.getString("id"), o.getString("name"), optNull(o, "coverImageUri"),
                            o.optString("metadata", ""), o.optLong("createdAt", 0L), o.optLong("updatedAt", 0L),
                            optNull(o, "mapId"), optDoubleArray(o, "mapFromLocation"),
                            optDoubleArray(o, "covariance6x6"), o.optInt("coordinateVersion", 0),
                            optNull(o, "poseSource"), o.optDouble("poseConfidence", 0),
                            Location.Status.valueOf(o.optString("status", "DRAFT"))));
                }
            }

            List<Item> items = new ArrayList<>();
            JSONArray itemsArr = root.optJSONArray("items");
            if (itemsArr != null) {
                for (int i = 0; i < itemsArr.length(); i++) {
                    JSONObject o = itemsArr.getJSONObject(i);
                    items.add(new Item(
                            o.getString("id"), o.getString("locationId"), o.getString("name"),
                            optNull(o, "imageUris"), o.optString("metadata", ""),
                            o.optLong("createdAt", 0L), o.optLong("updatedAt", 0L),
                            o.optString("status", "STORED")));
                }
            }

            List<ItemEvent> events = new ArrayList<>();
            JSONArray eventsArr = root.optJSONArray("events");
            if (eventsArr != null) {
                for (int i = 0; i < eventsArr.length(); i++) {
                    JSONObject o = eventsArr.getJSONObject(i);
                    events.add(new ItemEvent(
                            o.getString("id"), o.getString("itemId"), o.getString("type"),
                            o.optLong("occurredAt", 0L), optNull(o, "fromLocationId"), optNull(o, "toLocationId"),
                            o.optString("note", ""), o.optString("source", "USER")));
                }
            }

            return new BackupData(exportedAt, List.copyOf(locations), List.copyOf(items),
                    List.copyOf(maps), List.copyOf(events));
        } catch (JSONException e) {
            throw new IllegalArgumentException("备份文件格式损坏", e);
        }
    }

    private static JSONArray toJsonArray(double[] values) throws JSONException {
        JSONArray a = new JSONArray();
        for (double v : values) a.put(v);
        return a;
    }

    private static double[] optDoubleArray(JSONObject o, String key) throws JSONException {
        JSONArray a = o.optJSONArray(key);
        if (a == null) return null;
        double[] out = new double[a.length()];
        for (int i = 0; i < out.length; i++) out[i] = a.getDouble(i);
        return out;
    }

    private static String optNull(JSONObject o, String key) {
        return o.isNull(key) ? null : o.optString(key, null);
    }
}
