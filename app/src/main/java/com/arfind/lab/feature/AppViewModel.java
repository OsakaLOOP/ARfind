package com.arfind.lab.feature;

import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.*;
import com.arfind.lab.data.CatalogBackup;
import com.arfind.lab.domain.*;
import com.arfind.lab.spatial.AbsolutePoseService;
import java.util.*;
import java.util.concurrent.*;

/** 数据操作串行执行，发布时保留最新的搜索及视图选择。 */
public final class AppViewModel extends ViewModel {
    public record UiState(boolean loading, String error, CatalogUseCases.State data,
                          String query, String filter, String view) {}

    private final CatalogUseCases useCases;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean cleared;
    private int pending;
    private final MutableLiveData<UiState> state = new MutableLiveData<>(new UiState(true, null,
            new CatalogUseCases.State(List.of(), List.of(), List.of(), List.of()), "", "ALL", "FOLDERS"));

    public AppViewModel(CatalogUseCases useCases) {
        this.useCases = useCases;
        refresh();
    }

    public LiveData<UiState> state() { return state; }

    public void setQuery(String value) {
        UiState s = state.getValue();
        if (s == null) return;
        state.setValue(new UiState(s.loading, s.error, s.data, value == null ? "" : value, s.filter, s.view));
    }

    public void setFilter(String value) {
        UiState s = state.getValue();
        if (s == null) return;
        state.setValue(new UiState(s.loading, s.error, s.data, s.query, value, s.view));
    }

    public void setView(String value) {
        UiState s = state.getValue();
        if (s == null) return;
        state.setValue(new UiState(s.loading, s.error, s.data, s.query, s.filter, value));
    }

    public void refresh() { execute(() -> {}, null); }
    public void createLocation(String name, String note) { execute(() -> useCases.createLocation(name, note, null), null); }
    public void editLocation(String id, String name, String note) { execute(() -> useCases.editLocation(id, name, note), null); }
    public void archive(String id) { execute(() -> useCases.archive(id), null); }
    public void restore(String id) { execute(() -> useCases.restore(id), null); }
    public void saveMap(SpatialMap map) { saveMap(map, null); }
    public void saveMap(SpatialMap map, Runnable done) { execute(() -> useCases.saveMap(map), done); }
    public void addItem(String id, String name, String note) { execute(() -> useCases.addItem(id, name, note, null), null); }
    public void updateItem(String id, String name, String note) { execute(() -> useCases.updateItem(id, name, note), null); }
    public void toggleItem(String id) { execute(() -> useCases.takeOrReturn(id), null); }
    public void deleteItem(String id) { execute(() -> useCases.deleteItem(id), null); }
    public void moveItem(String id, String target) { execute(() -> useCases.moveItem(id, target), null); }

    public void locate(String id, String name, String note, AbsolutePoseService.Snapshot s, double[] pose, Runnable done) {
        locateWithCover(id, name, note, null, s, pose, done);
    }

    public void locateWithCover(String id, String name, String note, String coverUri,
                                AbsolutePoseService.Snapshot s, double[] pose, Runnable done) {
        execute(() -> {
            String source = formatSource(s.sourceMask());
            useCases.createOrLocate(id, name, note, coverUri, s.mapId(), (int) s.referenceVersion(), pose,
                    s.covariance6x6(), source, s.confidence());
        }, done);
    }

    /** 一步随手记录：同时记录地点（支持空间坐标或实景封面）和首件物品。 */
    public void quickCapture(String locName, String locNote, String coverUri,
                             String itemName, String itemNote,
                             AbsolutePoseService.Snapshot snapOrNull, double[] poseOrNull, Runnable done) {
        execute(() -> {
            if (snapOrNull != null && poseOrNull != null) {
                useCases.quickCapture(locName, locNote, coverUri, itemName, itemNote,
                        snapOrNull.mapId(), (int) snapOrNull.referenceVersion(), poseOrNull,
                        snapOrNull.covariance6x6(), formatSource(snapOrNull.sourceMask()), snapOrNull.confidence());
            } else {
                useCases.quickCapture(locName, locNote, coverUri, itemName, itemNote,
                        null, 0, null, null, null, 0);
            }
        }, done);
    }

    public void importBackup(CatalogBackup.BackupData backup, Runnable done) {
        execute(() -> useCases.importBackup(backup.maps(), backup.locations(), backup.items(), backup.events()), done);
    }

    private static String formatSource(int mask) {
        boolean visual = (mask & AbsolutePoseService.VISUAL) != 0;
        boolean cloud = (mask & AbsolutePoseService.CLOUD) != 0;
        if (visual && cloud) return "VISUAL+CLOUD";
        if (visual) return "VISUAL";
        if (cloud) return "CLOUD";
        return "ARCORE";
    }

    private void execute(Runnable operation, Runnable done) {
        if (cleared) return;
        pending++;
        UiState s = state.getValue();
        if (s != null) {
            state.setValue(new UiState(true, null, s.data, s.query, s.filter, s.view));
        }
        executor.execute(() -> {
            try {
                operation.run();
                CatalogUseCases.State data = useCases.load();
                main.post(() -> {
                    if (cleared) return;
                    UiState n = state.getValue();
                    state.setValue(new UiState(--pending > 0, null, data, n.query, n.filter, n.view));
                    if (done != null) done.run();
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (cleared) return;
                    UiState n = state.getValue();
                    state.setValue(new UiState(--pending > 0, e.getMessage(), n.data, n.query, n.filter, n.view));
                });
            }
        });
    }

    @Override
    protected void onCleared() {
        cleared = true;
        executor.shutdown();
        main.removeCallbacksAndMessages(null);
    }

    public static final class Factory implements ViewModelProvider.Factory {
        private final CatalogUseCases useCases;
        public Factory(CatalogUseCases useCases) { this.useCases = useCases; }

        @Override
        @SuppressWarnings("unchecked")
        public <T extends ViewModel> T create(Class<T> type) {
            if (!type.isAssignableFrom(AppViewModel.class)) throw new IllegalArgumentException("未知 ViewModel");
            return (T) new AppViewModel(useCases);
        }
    }
}
