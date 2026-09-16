package com.arfind.lab.data;

import com.arfind.lab.domain.*;
import org.json.*;
import java.util.*;

public final class RoomCatalogRepository implements CatalogRepository {
    private final CatalogDatabase db;
    public RoomCatalogRepository(CatalogDatabase db) { this.db = db; }
    @Override public List<Location> locations() {
        List<Location> result = new ArrayList<>();
        for (var row : db.records().locations()) {
            JSONObject j = json(row.payload);
            result.add(new Location(row.id, j.optString("name"), nullable(j,"cover"), j.optString("note"),
                    j.optLong("created"), j.optLong("updated"), nullable(j,"map"), array(j,"pose"),
                    array(j,"covariance"), j.optInt("version"), nullable(j,"source"), j.optDouble("confidence",0),
                    Location.Status.valueOf(j.optString("status"))));
        }
        return result;
    }
    @Override public List<Item> items() {
        List<Item> result = new ArrayList<>();
        for (var row : db.records().items()) {
            JSONObject j = json(row.payload);
            result.add(new Item(row.id,row.locationId,j.optString("name"),nullable(j,"images"),j.optString("note"),
                    j.optLong("created"),j.optLong("updated"),j.optString("status")));
        }
        return result;
    }
    @Override public List<SpatialMap> maps() {
        List<SpatialMap> result = new ArrayList<>();
        for (var row : db.records().maps()) {
            JSONObject j = json(row.payload);
            result.add(new SpatialMap(row.id,j.optString("name"),j.optInt("version"),j.optInt("frames"),
                    j.optInt("points"),j.optDouble("quality"),nullable(j,"asset"),nullable(j,"cloud"),
                    j.optLong("created"),j.optLong("updated")));
        }
        return result;
    }
    @Override public List<ItemEvent> events() {
        List<ItemEvent> result = new ArrayList<>();
        for (var row : db.records().events()) {
            JSONObject j = json(row.payload);
            result.add(new ItemEvent(row.id,row.itemId,j.optString("type"),j.optLong("time"),
                    nullable(j,"from"),nullable(j,"to"),j.optString("note"),j.optString("source")));
        }
        result.sort(Comparator.comparingLong(ItemEvent::occurredAt).reversed());
        return result;
    }
    @Override public void save(Location l) {
        var row = new CatalogDatabase.LocationRow(); row.id=l.id;
        row.payload=object("name",l.name,"cover",l.coverImageUri,"note",l.metadata,"created",l.createdAt,
                "updated",l.updatedAt,"map",l.mapId,"pose",l.mapFromLocation,"covariance",l.covariance6x6,
                "version",l.coordinateVersion,"source",l.poseSource,"confidence",l.poseConfidence,"status",l.status.name());
        db.records().save(row);
    }
    @Override public void save(Item i) {
        var row=new CatalogDatabase.ItemRow(); row.id=i.id(); row.locationId=i.locationId();
        row.deleted="DELETED".equals(i.status());
        row.payload=object("name",i.name(),"images",i.imageUris(),"note",i.metadata(),"created",i.createdAt(),
                "updated",i.updatedAt(),"status",i.status()); db.records().save(row);
    }
    @Override public void save(SpatialMap m) {
        var row=new CatalogDatabase.MapRow(); row.id=m.id();
        row.payload=object("name",m.name(),"version",m.coordinateVersion(),"frames",m.keyframes(),"points",m.points(),
                "quality",m.quality(),"asset",m.assetPath(),"cloud",m.cloudAnchorId(),"created",m.createdAt(),"updated",m.updatedAt());
        db.records().save(row);
    }
    @Override public void save(ItemEvent e) {
        var row=new CatalogDatabase.EventRow(); row.id=e.id(); row.itemId=e.itemId();
        row.payload=object("type",e.type(),"time",e.occurredAt(),"from",e.fromLocationId(),"to",e.toLocationId(),
                "note",e.note(),"source",e.source()); db.records().save(row);
    }
    @Override public void transaction(Runnable action) { db.runInTransaction(action); }
    private static JSONObject json(String value) {
        try { return new JSONObject(value); } catch(JSONException e) { throw new IllegalStateException("存储记录损坏",e); }
    }
    private static String nullable(JSONObject j,String key) { return j.isNull(key)?null:j.optString(key,null); }
    private static double[] array(JSONObject j,String key) {
        JSONArray a=j.optJSONArray(key); if(a==null) return null;
        double[] result=new double[a.length()];
        try { for(int i=0;i<result.length;i++) result[i]=a.getDouble(i); }
        catch(JSONException e) { throw new IllegalStateException("坐标记录损坏",e); }
        return result;
    }
    private static String object(Object... pairs) {
        JSONObject result=new JSONObject();
        try {
            for(int i=0;i<pairs.length;i+=2) {
                Object value=pairs[i+1];
                if(value instanceof double[] array) { JSONArray a=new JSONArray(); for(double d:array)a.put(d); value=a; }
                result.put((String)pairs[i],value==null?JSONObject.NULL:value);
            }
        } catch(JSONException e) { throw new IllegalArgumentException("记录内容无效",e); }
        return result.toString();
    }
}
