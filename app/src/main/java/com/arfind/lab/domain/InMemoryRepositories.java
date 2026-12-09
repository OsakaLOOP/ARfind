package com.arfind.lab.domain;

import java.util.*;
import java.util.stream.Collectors;

public final class InMemoryRepositories {
    public static final class Locations implements LocationRepository {
        private final Map<String, Location> data = new LinkedHashMap<>();
        public synchronized List<Location> list() { return List.copyOf(data.values()); }
        public synchronized Optional<Location> get(String id) { return Optional.ofNullable(data.get(id)); }
        public synchronized void save(Location l) {
            if (l == null) throw new NullPointerException("location");
            data.put(l.id, l);
        }
        public synchronized void archive(String id) {
            Location l = data.get(id);
            if (l != null) {
                data.put(id, new Location(l.id, l.name, l.coverImageUri, l.metadata, l.createdAt,
                        System.currentTimeMillis(), l.mapId, l.mapFromLocation, l.covariance6x6,
                        l.coordinateVersion, l.poseSource, l.poseConfidence, Location.Status.ARCHIVED));
            }
        }
    }

    public static final class Items implements ItemRepository {
        private final Map<String, Item> data = new LinkedHashMap<>();
        public synchronized List<Item> list() { return new ArrayList<>(data.values()); }
        public synchronized List<Item> forLocation(String id) {
            return data.values().stream().filter(i -> Objects.equals(id, i.locationId())).collect(Collectors.toList());
        }
        public synchronized void save(Item i) {
            if (i == null) throw new NullPointerException("item");
            data.put(i.id(), i);
        }
    }

    /** 面向 JVM 单元测试的内存 CatalogRepository 实现，支持原子事务与异常回滚。 */
    public static final class Catalog implements CatalogRepository {
        private final Map<String, Location> locations = new LinkedHashMap<>();
        private final Map<String, Item> items = new LinkedHashMap<>();
        private final Map<String, SpatialMap> maps = new LinkedHashMap<>();
        private final Map<String, ItemEvent> events = new LinkedHashMap<>();

        @Override public synchronized List<Location> locations() { return List.copyOf(locations.values()); }
        @Override public synchronized List<Item> items() {
            return items.values().stream().filter(i -> !"DELETED".equals(i.status())).collect(Collectors.toList());
        }
        @Override public synchronized List<SpatialMap> maps() { return List.copyOf(maps.values()); }
        @Override public synchronized List<ItemEvent> events() {
            List<ItemEvent> out = new ArrayList<>(events.values());
            out.sort(Comparator.comparingLong(ItemEvent::occurredAt).reversed());
            return out;
        }
        @Override public synchronized void save(Location location) {
            if (location == null) throw new NullPointerException("location");
            locations.put(location.id, location);
        }
        @Override public synchronized void save(Item item) {
            if (item == null) throw new NullPointerException("item");
            items.put(item.id(), item);
        }
        @Override public synchronized void save(SpatialMap map) {
            if (map == null) throw new NullPointerException("map");
            maps.put(map.id(), map);
        }
        @Override public synchronized void save(ItemEvent event) {
            if (event == null) throw new NullPointerException("event");
            events.put(event.id(), event);
        }
        @Override public synchronized void transaction(Runnable action) {
            Map<String, Location> locSnap = new LinkedHashMap<>(locations);
            Map<String, Item> itemSnap = new LinkedHashMap<>(items);
            Map<String, SpatialMap> mapSnap = new LinkedHashMap<>(maps);
            Map<String, ItemEvent> eventSnap = new LinkedHashMap<>(events);
            try {
                action.run();
            } catch (RuntimeException e) {
                locations.clear(); locations.putAll(locSnap);
                items.clear(); items.putAll(itemSnap);
                maps.clear(); maps.putAll(mapSnap);
                events.clear(); events.putAll(eventSnap);
                throw e;
            }
        }
    }
}
