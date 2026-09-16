package com.arfind.lab.domain;

import java.util.List;

public interface CatalogRepository {
    List<Location> locations();
    List<Item> items();
    List<SpatialMap> maps();
    List<ItemEvent> events();
    void save(Location location);
    void save(Item item);
    void save(SpatialMap map);
    void save(ItemEvent event);
    void transaction(Runnable action);
}
