package com.arfind.lab.feature;

import android.content.Context;
import androidx.room.Room;
import com.arfind.lab.data.*;
import com.arfind.lab.domain.CatalogUseCases;

/** 应用级依赖容器，数据库随进程复用。 */
public final class AppGraph {
    private static AppGraph instance;
    public final CatalogUseCases catalog;
    public final VisualMapStore maps;
    private AppGraph(Context context) {
        CatalogDatabase db = Room.databaseBuilder(context, CatalogDatabase.class, "arfind.db")
                .addMigrations(CatalogDatabase.MIGRATION_1_2).build();
        catalog = new CatalogUseCases(new RoomCatalogRepository(db));
        maps = new VisualMapStore(context);
    }
    public static synchronized AppGraph get(Context context) {
        if (instance == null) instance = new AppGraph(context.getApplicationContext());
        return instance;
    }
}
