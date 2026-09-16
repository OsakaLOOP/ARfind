package com.arfind.lab.data;

import androidx.annotation.NonNull;
import androidx.room.*;
import java.util.List;

@Database(entities = {CatalogDatabase.LocationRow.class, CatalogDatabase.ItemRow.class,
        CatalogDatabase.MapRow.class, CatalogDatabase.EventRow.class}, version = 2, exportSchema = true)
public abstract class CatalogDatabase extends RoomDatabase {
    public static final androidx.room.migration.Migration MIGRATION_1_2 = new androidx.room.migration.Migration(1, 2) {
        @Override public void migrate(@NonNull androidx.sqlite.db.SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE items ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0");
        }
    };
    public abstract Records records();
    @Entity(tableName = "locations")
    public static class LocationRow {
        @PrimaryKey @NonNull public String id = "";
        @NonNull public String payload = "";
    }
    @Entity(tableName = "items", foreignKeys = @ForeignKey(entity = LocationRow.class,
            parentColumns = "id", childColumns = "locationId", onDelete = ForeignKey.RESTRICT),
            indices = @Index("locationId"))
    public static class ItemRow {
        @PrimaryKey @NonNull public String id = "";
        @NonNull public String locationId = "";
        @ColumnInfo(defaultValue = "0") public boolean deleted;
        @NonNull public String payload = "";
    }
    @Entity(tableName = "maps")
    public static class MapRow {
        @PrimaryKey @NonNull public String id = "";
        @NonNull public String payload = "";
    }
    @Entity(tableName = "item_events", foreignKeys = @ForeignKey(entity = ItemRow.class,
            parentColumns = "id", childColumns = "itemId", onDelete = ForeignKey.RESTRICT),
            indices = @Index("itemId"))
    public static class EventRow {
        @PrimaryKey @NonNull public String id = "";
        @NonNull public String itemId = "";
        @NonNull public String payload = "";
    }
    @Dao public interface Records {
        @Query("SELECT * FROM locations ORDER BY rowid DESC") List<LocationRow> locations();
        @Query("SELECT * FROM items WHERE deleted = 0 ORDER BY rowid DESC") List<ItemRow> items();
        @Query("SELECT * FROM maps ORDER BY rowid DESC") List<MapRow> maps();
        @Query("SELECT * FROM item_events ORDER BY rowid DESC") List<EventRow> events();
        @Upsert void save(LocationRow row);
        @Upsert void save(ItemRow row);
        @Upsert void save(MapRow row);
        @Upsert void save(EventRow row);
    }
}
