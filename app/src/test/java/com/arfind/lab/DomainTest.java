package com.arfind.lab;

import com.arfind.lab.domain.*;
import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public final class DomainTest {
    private static double[] identityPose() {
        return new double[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 1.0, 0.5, -2.0, 1};
    }

    @Test
    public void locationRepositoryArchivesWithoutDeleting() {
        InMemoryRepositories.Locations r = new InMemoryRepositories.Locations();
        Location l = new Location("l", "柜子", null, "", 1, 1, null, null, null, 0, null, 0, Location.Status.DRAFT);
        r.save(l);
        r.archive("l");
        assertEquals(Location.Status.ARCHIVED, r.get("l").get().status);
    }

    @Test
    public void itemsFilterByLocation() {
        InMemoryRepositories.Items r = new InMemoryRepositories.Items();
        r.save(new Item("i", "l", "书", null, null, 1, 1, "ACTIVE"));
        r.save(new Item("j", "x", "杯", null, null, 1, 1, "ACTIVE"));
        assertEquals(1, r.forLocation("l").size());
    }

    @Test
    public void editLocationAndItemPreserveMediaUris() {
        CatalogUseCases uc = new CatalogUseCases(new InMemoryRepositories.Catalog());
        String locId = uc.createLocation("客厅茶几", "原备注", "content://cover/1");
        uc.editLocation(locId, "客厅木茶几", "新备注");
        Location updatedLoc = uc.load().locations().get(0);
        assertEquals("客厅木茶几", updatedLoc.name);
        assertEquals("content://cover/1", updatedLoc.coverImageUri);

        String itemId = uc.addItem(locId, "遥控器", "黑色", "content://item/1");
        uc.updateItem(itemId, "电视遥控器", "含电池");
        Item updatedItem = uc.load().items().get(0);
        assertEquals("电视遥控器", updatedItem.name());
        assertEquals("content://item/1", updatedItem.imageUris());
    }

    @Test
    public void mapVersionUpgradeMarksOldLocationsNeedsRelocalizationAndBlocksDowngrade() {
        CatalogUseCases uc = new CatalogUseCases(new InMemoryRepositories.Catalog());
        SpatialMap v1 = new SpatialMap("m1", "客厅", 1, 10, 200, 0.8, "m1-v1.bin", null, 100, 100);
        uc.saveMap(v1);

        String loc1 = uc.createOrLocate(null, "书架", "", "m1", 1, identityPose(), null, "VISUAL", 0.9);
        String loc2 = uc.createOrLocate(null, "抽屉", "", "m1", 1, identityPose(), null, "VISUAL", 0.85);
        uc.archive(loc2);

        // 升级到 v2：loc1 变为 NEEDS_RELOCALIZATION，已归档的 loc2 保持 ARCHIVED
        SpatialMap v2 = new SpatialMap("m1", "客厅", 2, 12, 260, 0.9, "m1-v2.bin", null, 100, 200);
        uc.saveMap(v2);

        List<Location> locs = uc.load().locations();
        Location after1 = locs.stream().filter(l -> l.id.equals(loc1)).findFirst().orElseThrow();
        Location after2 = locs.stream().filter(l -> l.id.equals(loc2)).findFirst().orElseThrow();
        assertEquals(Location.Status.NEEDS_RELOCALIZATION, after1.status);
        assertEquals(Location.Status.ARCHIVED, after2.status);

        // 恢复 loc2 时因版本落后（v1 != v2），应进入 NEEDS_RELOCALIZATION
        uc.restore(loc2);
        Location restored2 = uc.load().locations().stream().filter(l -> l.id.equals(loc2)).findFirst().orElseThrow();
        assertEquals(Location.Status.NEEDS_RELOCALIZATION, restored2.status);

        // 禁止地图版本倒退
        assertThrows(IllegalArgumentException.class, () -> uc.saveMap(v1));
    }

    @Test
    public void restoreMatchesCurrentMapVersionRecoversLocatedStatus() {
        CatalogUseCases uc = new CatalogUseCases(new InMemoryRepositories.Catalog());
        SpatialMap v1 = new SpatialMap("m1", "书房", 1, 8, 180, 0.75, "m1-v1.bin", null, 100, 100);
        uc.saveMap(v1);
        String locId = uc.createOrLocate(null, "电脑桌", "", "m1", 1, identityPose(), null, "VISUAL", 0.92);
        uc.archive(locId);
        uc.restore(locId);
        Location restored = uc.load().locations().stream().filter(l -> l.id.equals(locId)).findFirst().orElseThrow();
        assertEquals(Location.Status.LOCATED, restored.status);
    }

    @Test
    public void itemLifecycleRecordsEventsAndRejectsArchivedLocation() {
        CatalogUseCases uc = new CatalogUseCases(new InMemoryRepositories.Catalog());
        String locA = uc.createLocation("衣柜", "", null);
        String locB = uc.createLocation("鞋柜", "", null);

        String itemId = uc.addItem(locA, "雨伞", "折叠伞", null);
        uc.takeOrReturn(itemId); // TAKEN
        uc.takeOrReturn(itemId); // RETURNED
        uc.moveItem(itemId, locB); // MOVED
        uc.updateItem(itemId, "长柄雨伞", "蓝色"); // EDITED
        uc.deleteItem(itemId); // DELETED

        CatalogUseCases.State state = uc.load();
        assertTrue(state.items().isEmpty());
        assertEquals(6, state.events().size());
        List<String> types = state.events().stream().map(ItemEvent::type).toList();
        assertTrue(types.containsAll(List.of("ADDED", "TAKEN", "RETURNED", "MOVED", "EDITED", "DELETED")));

        uc.archive(locA);
        assertThrows(IllegalArgumentException.class, () -> uc.addItem(locA, "围巾", "", null));
    }
}
