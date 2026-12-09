package com.arfind.lab.spatial;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
public final class AbsolutePoseService {
    public static final int ARCORE = 1, VISUAL = 2, CLOUD = 4;
    public record Snapshot(long timestampNs, double[] mapFromCamera, double[] covariance6x6,
                           int sourceMask, double confidence, long referenceVersion,
                           double innovation, String status, String mapId) {
        public Snapshot { mapFromCamera = mapFromCamera.clone(); covariance6x6 = covariance6x6.clone(); }
        @Override public double[] mapFromCamera() { return mapFromCamera.clone(); }
        @Override public double[] covariance6x6() { return covariance6x6.clone(); }
    }
    private final NavigableMap<Long, Transform> worldHistory = new TreeMap<>();
    private final NavigableMap<Long, Snapshot> history = new TreeMap<>();
    private final List<Consumer<Snapshot>> listeners = new CopyOnWriteArrayList<>();
    private Snapshot latest;
    private boolean running;
    private String mapId;
    private long version, lastAbsolute;
    private Transform mapFromWorld;
    private double[] covariance = diagonal(0.01);
    private int source;
    public synchronized void start() { running = true; }
    public synchronized void stop() { running = false; clearReference(); }
    public synchronized boolean isRunning() { return running; }
    public synchronized void selectMap(String id, long coordinateVersion) {
        if (id == null || id.isBlank() || coordinateVersion < 1) throw new IllegalArgumentException("地图标识或版本无效");
        mapId = id; version = coordinateVersion; clearReference();
    }
    public synchronized void setWorldReference(double[] transform, int sourceMask) {
        mapFromWorld = new Transform(transform); source = sourceMask;
    }
    public synchronized void submitArFrame(long timestampNs, double[] pose) {
        if (!running) return;
        Transform world = new Transform(pose);
        if (!worldHistory.isEmpty() && timestampNs <= worldHistory.lastKey()) return;
        worldHistory.put(timestampNs, world);
        worldHistory.headMap(timestampNs - 30_000_000_000L, false).clear();
        if (mapFromWorld == null || mapId == null) return;
        double age = lastAbsolute == 0 ? 0 : Math.max(0,(timestampNs-lastAbsolute)/1e9);
        publish(new Snapshot(timestampNs, mapFromWorld.times(world).m, covariance,
                source | ARCORE, Math.max(0.2, 0.95-age*0.015), version, 0, "TRACKING", mapId));
    }
    public synchronized boolean submitAbsoluteObservation(long timestampNs, double[] pose, double[] uncertainty,
                                                          int sourceMask, double innovation) {
        if (!running || timestampNs < lastAbsolute) return false;
        if (mapId == null) mapId = "default";
        Transform absolute = new Transform(pose);
        Transform world = worldHistory.get(timestampNs);
        if (world == null) world = Transform.identity();
        double[] checked = uncertainty == null ? diagonal(0.01) : uncertainty.clone();
        if (checked.length != 36) throw new IllegalArgumentException("协方差必须为 6x6");
        for (double v : checked) if (!Double.isFinite(v)) throw new IllegalArgumentException("协方差包含无效数值");
        if (!Double.isFinite(innovation) || innovation > 16) return false;
        Transform alignment = absolute.times(world.inverse());
        mapFromWorld = alignment; covariance = checked; source = sourceMask; lastAbsolute = timestampNs;
        var newest = worldHistory.lastEntry();
        long outputTimestamp = newest == null ? timestampNs : newest.getKey();
        Transform outputWorld = newest == null ? Transform.identity() : newest.getValue();
        publish(new Snapshot(outputTimestamp, alignment.times(outputWorld).m, covariance,
                sourceMask | ARCORE, 0.95, version, innovation, "LOCALIZED", mapId));
        return true;
    }
    public synchronized Snapshot latest() { return latest; }
    public synchronized Snapshot at(long timestampNs) {
        var entry = history.floorEntry(timestampNs); return entry == null ? null : entry.getValue();
    }
    public void subscribe(Consumer<Snapshot> listener) {
        listeners.add(Objects.requireNonNull(listener)); Snapshot value = latest(); if (value != null) listener.accept(value);
    }
    public void unsubscribe(Consumer<Snapshot> listener) { listeners.remove(listener); }
    public synchronized void resetReference() { clearReference(); }
    public synchronized void trackingLost() { latest = null; history.clear(); }
    private void clearReference() { latest=null; mapFromWorld=null; lastAbsolute=0; worldHistory.clear(); history.clear(); }
    private void publish(Snapshot value) {
        latest=value; history.put(value.timestampNs(),value);
        while(history.size()>600) history.pollFirstEntry();
        for(Consumer<Snapshot> listener:listeners) listener.accept(value);
    }
    public static double[] diagonal(double variance) {
        double[] matrix=new double[36]; for(int i=0;i<6;i++) matrix[i*6+i]=variance; return matrix;
    }
}
