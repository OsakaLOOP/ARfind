package com.arfind.lab.feature;

import android.content.Context;
import androidx.room.Room;
import com.arfind.lab.data.*;
import com.arfind.lab.domain.CatalogUseCases;

/** 应用级依赖容器，数据库、地图存储、实景缩略图与偏好设置随进程复用。 */
public final class AppGraph {
    private static AppGraph instance;
    public final CatalogUseCases catalog;
    public final VisualMapStore maps;
    public final ThumbnailStore thumbnails;
    public final AppPreferences preferences;
    public final ExperimentMapAdapter experimentMaps;

    private AppGraph(Context context) {
        CatalogDatabase db = Room.databaseBuilder(context, CatalogDatabase.class, "arfind.db")
                .addMigrations(CatalogDatabase.MIGRATION_1_2).build();
        catalog = new CatalogUseCases(new RoomCatalogRepository(db));
        maps = new VisualMapStore(context);
        thumbnails = new ThumbnailStore(context);
        preferences = new AppPreferences(context);
        experimentMaps = new ExperimentMapAdapter(context, maps);
    }

    public static synchronized AppGraph get(Context context) {
        if (instance == null) instance = new AppGraph(context.getApplicationContext());
        return instance;
    }
}
