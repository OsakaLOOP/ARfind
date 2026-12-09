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

    @Test
    public void quickCaptureCreatesLocatedPlaceWithCoverAndItemAtomically() {
        CatalogUseCases uc = new CatalogUseCases(new InMemoryRepositories.Catalog());
        uc.saveMap(new SpatialMap("room-1", "客厅", 1, 10, 200, 0.85, "room-1-v1.bin", null, 100, 100));

        String locId = uc.quickCapture(
                "电视柜抽屉", "左起第二个", "file:///thumbs/tv.jpg",
                "护照", "全家四本",
                "room-1", 1, identityPose(), null, "VISUAL", 0.93);

        CatalogUseCases.State state = uc.load();
        assertEquals(1, state.locations().size());
        Location loc = state.locations().get(0);
        assertEquals(locId, loc.id);
        assertEquals(Location.Status.LOCATED, loc.status);
        assertEquals("file:///thumbs/tv.jpg", loc.coverImageUri);
        assertEquals("room-1", loc.mapId);

        assertEquals(1, state.items().size());
        Item item = state.items().get(0);
        assertEquals("护照", item.name());
        assertEquals(locId, item.locationId());
        assertEquals("STORED", item.status());
        assertEquals(1, state.events().size());
        assertEquals("ADDED", state.events().get(0).type());
    }

    @Test
    public void quickCaptureWorksWithoutMapAsPhotoDraft() {
        CatalogUseCases uc = new CatalogUseCases(new InMemoryRepositories.Catalog());

        String locId = uc.quickCapture(
                "玄关鞋柜", "顶层收纳盒", "file:///thumbs/shoe.jpg",
                "备用钥匙", "蓝色挂绳",
                null, 0, null, null, null, 0.0);

        CatalogUseCases.State state = uc.load();
        assertEquals(1, state.locations().size());
        Location loc = state.locations().get(0);
        assertEquals(locId, loc.id);
        assertEquals(Location.Status.DRAFT, loc.status);
        assertEquals("file:///thumbs/shoe.jpg", loc.coverImageUri);
        assertEquals(1, state.items().size());
        assertEquals("备用钥匙", state.items().get(0).name());
    }

    @Test
    public void importBackupRestoresFullCatalogState() {
        CatalogUseCases uc = new CatalogUseCases(new InMemoryRepositories.Catalog());
        SpatialMap map = new SpatialMap("m-backup", "书房", 1, 12, 320, 0.88, "m-backup-v1.bin", null, 1000, 2000);
        Location loc = new Location("l-backup", "书桌抽屉", "file:///thumbs/desk.jpg", "左侧",
                1000, 2000, "m-backup", identityPose(), null, 1, "VISUAL", 0.91, Location.Status.LOCATED);
        Item item = new Item("i-backup", "l-backup", "充电宝", null, "20000mAh", 1000, 2000, "STORED");
        ItemEvent ev = new ItemEvent("e-backup", "i-backup", "ADDED", 1000, null, "l-backup", "", "USER");

        uc.importBackup(List.of(map), List.of(loc), List.of(item), List.of(ev));

        CatalogUseCases.State state = uc.load();
        assertEquals(1, state.maps().size());
        assertEquals("书房", state.maps().get(0).name());
        assertEquals(1, state.locations().size());
        assertEquals("书桌抽屉", state.locations().get(0).name);
        assertEquals(1, state.items().size());
        assertEquals("充电宝", state.items().get(0).name());
        assertEquals(1, state.events().size());
    }
}
