package com.arfind.lab.domain;

import java.util.*;

public final class CatalogUseCases {
    public record State(List<Location> locations, List<Item> items, List<SpatialMap> maps,
                        List<ItemEvent> events) {}
    private final CatalogRepository repository;
    public CatalogUseCases(CatalogRepository repository) { this.repository = repository; }

    public State load() {
        final State[] result = new State[1];
        repository.transaction(() -> result[0] = new State(List.copyOf(repository.locations()),
                List.copyOf(repository.items()), List.copyOf(repository.maps()), List.copyOf(repository.events())));
        return result[0];
    }

    public String createLocation(String name, String note, String cover) {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        repository.save(new Location(id, name.trim(), cover, note, now, now, null, null,
                null, 0, null, 0, Location.Status.DRAFT));
        return id;
    }

    /** 编辑地点名称与备注，保留原有封面图 URI。 */
    public void editLocation(String id, String name, String note) {
        repository.transaction(() -> {
            Location l = location(id);
            repository.save(copy(l, name.trim(), note, l.coverImageUri, l.status));
        });
    }

    public void editLocation(String id, String name, String note, String cover) {
        repository.transaction(() -> {
            Location l = location(id);
            String resolvedCover = cover != null ? cover : l.coverImageUri;
            repository.save(copy(l, name.trim(), note, resolvedCover, l.status));
        });
    }

    public void archive(String id) {
        repository.transaction(() -> {
            Location l = location(id);
            repository.save(copy(l, l.name, l.metadata, l.coverImageUri, Location.Status.ARCHIVED));
        });
    }

    public void restore(String id) {
        repository.transaction(() -> {
            Location l = location(id);
            Location.Status targetStatus;
            if (l.mapId == null || l.mapFromLocation == null || l.coordinateVersion < 1) {
                targetStatus = Location.Status.DRAFT;
            } else {
                SpatialMap map = repository.maps().stream()
                        .filter(m -> m.id().equals(l.mapId))
                        .findFirst()
                        .orElse(null);
                targetStatus = (map != null && map.coordinateVersion() == l.coordinateVersion)
                        ? Location.Status.LOCATED
                        : Location.Status.NEEDS_RELOCALIZATION;
            }
            repository.save(copy(l, l.name, l.metadata, l.coverImageUri, targetStatus));
        });
    }

    public void locate(String id, String mapId, int version, double[] pose, double[] covariance,
                       String source, double confidence) {
        locate(id, null, mapId, version, pose, covariance, source, confidence);
    }

    public void locate(String id, String coverUri, String mapId, int version, double[] pose, double[] covariance,
                       String source, double confidence) {
        repository.transaction(() -> {
            Location l = location(id);
            SpatialMap map = repository.maps().stream().filter(m -> m.id().equals(mapId)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("房间地图不存在"));
            if (version != map.coordinateVersion()) throw new IllegalArgumentException("房间地图已更新，请重新校准");
            if (l.status == Location.Status.ARCHIVED) throw new IllegalArgumentException("请先恢复地点");
            String resolvedCover = (coverUri != null && !coverUri.isBlank()) ? coverUri : l.coverImageUri;
            repository.save(new Location(l.id, l.name, resolvedCover, l.metadata, l.createdAt,
                    System.currentTimeMillis(), mapId, pose, covariance, version, source, confidence, Location.Status.LOCATED));
        });
    }

    public void saveMap(SpatialMap map) {
        repository.transaction(() -> {
            SpatialMap previous = repository.maps().stream().filter(m -> m.id().equals(map.id())).findFirst().orElse(null);
            if (previous != null && map.coordinateVersion() < previous.coordinateVersion())
                throw new IllegalArgumentException("地图版本不可倒退");
            repository.save(map);
            for (Location l : repository.locations()) {
                if (map.id().equals(l.mapId) && l.coordinateVersion != map.coordinateVersion()
                        && l.status != Location.Status.ARCHIVED)
                    repository.save(copy(l, l.name, l.metadata, l.coverImageUri, Location.Status.NEEDS_RELOCALIZATION));
            }
        });
    }

    public String createOrLocate(String id, String name, String note, String mapId, int version,
                                 double[] pose, double[] covariance, String source, double confidence) {
        return createOrLocate(id, name, note, null, mapId, version, pose, covariance, source, confidence);
    }

    public String createOrLocate(String id, String name, String note, String coverUri, String mapId, int version,
                                 double[] pose, double[] covariance, String source, double confidence) {
        final String[] result = new String[1];
        repository.transaction(() -> {
            String target = id == null ? createLocation(name, note, coverUri) : id;
            locate(target, coverUri, mapId, version, pose, covariance, source, confidence);
            result[0] = target;
        });
        return result[0];
    }

    /**
     * 一步随手记录（One-Shot Capture）：在单事务内创建地点（支持自动绑定空间坐标或实景封面草稿）并同时放入首件物品。
     */
    public String quickCapture(String locName, String locNote, String coverUri,
                               String itemName, String itemNote,
                               String mapId, int version, double[] pose, double[] covariance,
                               String source, double confidence) {
        final String[] locIdHolder = new String[1];
        repository.transaction(() -> {
            String locId = createLocation(locName, locNote, coverUri);
            if (mapId != null && pose != null && version >= 1) {
                locate(locId, coverUri, mapId, version, pose, covariance, source, confidence);
            }
            if (itemName != null && !itemName.isBlank()) {
                addItem(locId, itemName, itemNote, null);
            }
            locIdHolder[0] = locId;
        });
        return locIdHolder[0];
    }

    /** 原子恢复本地 JSON 备份数据（按外键依赖顺序写入 maps → locations → items → events）。 */
    public void importBackup(List<SpatialMap> maps, List<Location> locations,
                             List<Item> items, List<ItemEvent> events) {
        repository.transaction(() -> {
            if (maps != null) for (SpatialMap m : maps) repository.save(m);
            if (locations != null) for (Location l : locations) repository.save(l);
            if (items != null) for (Item it : items) repository.save(it);
            if (events != null) for (ItemEvent ev : events) repository.save(ev);
        });
    }

    public String addItem(String locationId, String name, String note, String imageUris) {
        String id = UUID.randomUUID().toString();
        repository.transaction(() -> {
            activeLocation(locationId);
            long now = System.currentTimeMillis();
            repository.save(new Item(id, locationId, name.trim(), imageUris, note, now, now, "STORED"));
            event(id, "ADDED", null, locationId, note);
        });
        return id;
    }

    /** 编辑物品名称与备注，保留原有图片 URI。 */
    public void updateItem(String id, String name, String note) {
        repository.transaction(() -> {
            Item i = item(id);
            repository.save(new Item(i.id(), i.locationId(), name.trim(), i.imageUris(), note,
                    i.createdAt(), System.currentTimeMillis(), i.status()));
            event(id, "EDITED", i.locationId(), i.locationId(), note);
        });
    }

    public void updateItem(String id, String name, String note, String imageUris) {
        repository.transaction(() -> {
            Item i = item(id);
            String resolvedImages = imageUris != null ? imageUris : i.imageUris();
            repository.save(new Item(i.id(), i.locationId(), name.trim(), resolvedImages, note,
                    i.createdAt(), System.currentTimeMillis(), i.status()));
            event(id, "EDITED", i.locationId(), i.locationId(), note);
        });
    }

    public void moveItem(String id, String target) {
        repository.transaction(() -> {
            Item i = item(id);
            activeLocation(target);
            repository.save(new Item(i.id(), target, i.name(), i.imageUris(), i.metadata(),
                    i.createdAt(), System.currentTimeMillis(), "STORED"));
            event(id, "MOVED", i.locationId(), target, "");
        });
    }

    public void takeOrReturn(String id) {
        repository.transaction(() -> {
            Item i = item(id);
            boolean take = !"TAKEN".equals(i.status());
            if (!take) activeLocation(i.locationId());
            repository.save(new Item(i.id(), i.locationId(), i.name(), i.imageUris(), i.metadata(),
                    i.createdAt(), System.currentTimeMillis(), take ? "TAKEN" : "STORED"));
            event(id, take ? "TAKEN" : "RETURNED", i.locationId(), i.locationId(), "");
        });
    }

    public void deleteItem(String id) {
        repository.transaction(() -> {
            Item i = item(id);
            repository.save(new Item(i.id(), i.locationId(), i.name(), i.imageUris(), i.metadata(),
                    i.createdAt(), System.currentTimeMillis(), "DELETED"));
            event(id, "DELETED", i.locationId(), null, "");
        });
    }

    private void event(String item, String type, String from, String to, String note) {
        repository.save(new ItemEvent(UUID.randomUUID().toString(), item, type,
                System.currentTimeMillis(), from, to, note == null ? "" : note, "USER"));
    }

    private Location location(String id) {
        return repository.locations().stream().filter(l -> l.id.equals(id))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("地点不存在"));
    }

    private void activeLocation(String id) {
        if (location(id).status == Location.Status.ARCHIVED) throw new IllegalArgumentException("地点已归档");
    }

    private Item item(String id) {
        return repository.items().stream().filter(i -> i.id().equals(id) && !"DELETED".equals(i.status()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("物品不存在"));
    }

    private static Location copy(Location l, String name, String note, String cover, Location.Status status) {
        return new Location(l.id, name, cover, note, l.createdAt, System.currentTimeMillis(), l.mapId,
                l.mapFromLocation, l.covariance6x6, l.coordinateVersion, l.poseSource, l.poseConfidence, status);
    }
}
