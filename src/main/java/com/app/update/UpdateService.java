package com.app.update;

import com.app.AppVersion;
import com.app.Config;
import javafx.application.Platform;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Единая точка проверки обновлений: фоновый запрос, кэш результата и подписчики UI.
 * Ничего не скачивает и не устанавливает — только сообщает о наличии новой версии.
 */
public final class UpdateService {
    public enum State { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, FAILED }

    public static final class Result {
        public final State state;
        public final UpdateInfo info;
        public final String error;

        Result(State state, UpdateInfo info, String error) {
            this.state = state;
            this.info = info;
            this.error = error == null ? "" : error;
        }

        public boolean updateAvailable() {
            return state == State.AVAILABLE && info != null;
        }
    }

    private static final UpdateService INSTANCE = new UpdateService();

    private final Object lock = new Object();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<Result>> callbacks = new ArrayList<>();

    private volatile State state = State.IDLE;
    private volatile UpdateInfo latest;
    private volatile String lastError = "";
    private volatile long lastFinishedAt = 0L;
    private boolean checking = false;
    private boolean autoCheckStarted = false;
    private volatile Callable<UpdateInfo> checker = UpdateChecker::fetchLatest;

    private UpdateService() {
    }

    public static UpdateService get() {
        return INSTANCE;
    }

    /** Для тестов: подменить источник данных о релизе. */
    void setChecker(Callable<UpdateInfo> checker) {
        this.checker = checker == null ? UpdateChecker::fetchLatest : checker;
    }

    public State getState() {
        return state;
    }

    public UpdateInfo getLatest() {
        return latest;
    }

    public String getLastError() {
        return lastError;
    }

    public long getLastFinishedAt() {
        return lastFinishedAt;
    }

    /** Возвращает обновление, которое стоит показать пользователю (новее текущей версии). */
    public UpdateInfo visibleUpdate() {
        UpdateInfo info = latest;
        if (state != State.AVAILABLE || info == null) return null;
        return AppVersion.isNewer(info.version, AppVersion.current()) ? info : null;
    }

    public void addListener(Runnable listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    /** Автопроверка при запуске (один раз за сессию, если включена в настройках). */
    public void startAutoCheck() {
        synchronized (lock) {
            if (autoCheckStarted) return;
            autoCheckStarted = true;
        }
        if (!Config.getInstance().isAutoCheckUpdates()) return;
        checkNow(null);
    }

    /** Ручная проверка (из настроек). Результат приходит в callback на FX-потоке. */
    public void checkNow(Consumer<Result> callback) {
        synchronized (lock) {
            if (callback != null) callbacks.add(callback);
            if (checking) return;
            checking = true;
        }
        state = State.CHECKING;
        lastError = "";
        notifyListeners();

        Thread t = new Thread(this::runCheck, "logica-update-check");
        t.setDaemon(true);
        t.start();
    }

    private void runCheck() {
        State newState;
        UpdateInfo info = null;
        String error = "";
        try {
            UpdateInfo fetched = checker.call();
            info = fetched;
            if (fetched != null && AppVersion.isNewer(fetched.version, AppVersion.current())) {
                newState = State.AVAILABLE;
            } else {
                newState = State.UP_TO_DATE;
            }
        } catch (Throwable ex) {
            newState = State.FAILED;
            String msg = ex.getMessage();
            error = (msg == null || msg.trim().isEmpty()) ? ex.getClass().getSimpleName() : msg.trim();
            if (error.length() > 160) error = error.substring(0, 157) + "...";
        }

        List<Consumer<Result>> cbs;
        synchronized (lock) {
            latest = info;
            lastError = error;
            state = newState;
            lastFinishedAt = System.currentTimeMillis();
            checking = false;
            cbs = new ArrayList<>(callbacks);
            callbacks.clear();
        }

        Result result = new Result(newState, info, error);
        notifyListeners();
        if (!cbs.isEmpty()) {
            runOnFx(() -> {
                for (Consumer<Result> cb : cbs) {
                    try {
                        cb.accept(result);
                    } catch (Exception ignored) {
                    }
                }
            });
        }
    }

    private void notifyListeners() {
        runOnFx(() -> {
            for (Runnable l : listeners) {
                try {
                    l.run();
                } catch (Exception ignored) {
                }
            }
        });
    }

    private static void runOnFx(Runnable r) {
        try {
            if (Platform.isFxApplicationThread()) r.run();
            else Platform.runLater(r);
        } catch (IllegalStateException e) {
            // JavaFX ещё не запущен (например, в unit-тестах) — выполняем синхронно.
            r.run();
        }
    }
}
