package com.arfind.lab;

import android.content.Context;
import androidx.room.Room;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.arfind.lab.data.CatalogDatabase;
import com.arfind.lab.data.RoomCatalogRepository;
import com.arfind.lab.domain.*;
import org.junit.*;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Room 数据库与 RoomCatalogRepository 持久化、软删除及事务一致性设备测试。 */
@RunWith(AndroidJUnit4.class)
public final class CatalogDatabaseTest {
    private CatalogDatabase db;
    private CatalogUseCases useCases;

    @Before
    public void setUp() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase.class).build();
        useCases = new CatalogUseCases(new RoomCatalogRepository(db));
    }

    @After
    public void tearDown() {
        if (db != null) db.close();
    }

    @Test
    public void persistsLocationsItemsMapsAndEventsWithSoftDelete() {
        SpatialMap mapV1 = new SpatialMap("map-1", "客厅", 1, 8, 160, 0.75, "map-1-v1.bin", null, 1000L, 1000L);
        useCases.saveMap(mapV1);

        double[] pose = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0.5, 0.2, -1.5, 1};
        String locId = useCases.createOrLocate(null, "电视柜", "第二层", "map-1", 1, pose, null, "VISUAL", 0.9);
        String itemId = useCases.addItem(locId, "备用钥匙", "红色挂绳", null);
        useCases.takeOrReturn(itemId);
        useCases.deleteItem(itemId);

        CatalogUseCases.State state = useCases.load();
        assertEquals(1, state.locations().size());
        assertEquals(Location.Status.LOCATED, state.locations().get(0).status);
        assertTrue(state.items().isEmpty()); // 软删除的物品不出现在活跃列表
        assertEquals(3, state.events().size()); // ADDED, TAKEN, DELETED

        // 地图升级至 v2 后，引用 v1 的地点自动变为 NEEDS_RELOCALIZATION
        SpatialMap mapV2 = new SpatialMap("map-1", "客厅", 2, 10, 220, 0.85, "map-1-v2.bin", null, 1000L, 2000L);
        useCases.saveMap(mapV2);
        assertEquals(Location.Status.NEEDS_RELOCALIZATION, useCases.load().locations().get(0).status);
    }
}
