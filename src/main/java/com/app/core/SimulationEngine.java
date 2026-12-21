package com.app.core;

import com.app.Config;
import com.app.circuit.CircuitDefinition;
import com.app.circuit.CircuitFastTable;
import com.app.circuit.CircuitPathTable;
import com.app.circuit.CircuitInstance;
import com.app.circuit.CircuitRuntime;
import com.app.circuit.Port;
import com.app.circuit.Side;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Event-driven ядро логической симуляции.
 *
 * Горячий путь работает в плотном пространстве активных клеток (dense slots):
 *  - byte[] kind  — вид вычисления (WIRE/NOT/AND/XOR/PEG/POWER);
 *  - byte[] ns    — счётчик входов (максимум ~13, byte достаточно);
 *  - int[] outNeighbor + extra-рёбра (power/getter) — заранее собранные влияния;
 *  - dirty-очереди и переключение сигналов без делений и строк.
 *
 * Установка/удаление одного блока обновляет только локальную область (радиус 2–4),
 * полный rebuild выполняется для загрузки карты и массовых операций.
 */
public class SimulationEngine {
    private final World world;
    private final int size;
    private final int layers;
    private final int layerSize;
    private final int capacity;
    private final int sizeMask;
    private final int sizeShift;
    private Runnable onTickComplete;

    private final int[] worldBlockTypes;
    private final int[] worldBlockDirs;
    private final boolean[] worldBlockStates;
    private final boolean[] worldSignals;

    // ===== Dense-пространство активных клеток =====
    private static final byte KIND_EMPTY = 0;
    private static final byte KIND_WIRE = 1;   // arrow/or/bridge/getter/text: ns > 0
    private static final byte KIND_NOT = 2;    // ns == 0
    private static final byte KIND_AND = 3;    // ns > 1
    private static final byte KIND_XOR = 4;    // (ns & 1) != 0
    private static final byte KIND_PEG = 5;
    private static final byte KIND_POWER = 6;

    // Таблица истинности: бит n = новое состояние клетки при ns == n
    private static final int[] EVAL_MASK = {
            0,            // EMPTY
            0xFFFFFFFE,   // WIRE: ns > 0
            1,            // NOT: ns == 0
            0xFFFFFFFC,   // AND: ns > 1
            0xAAAAAAAA,   // XOR: (ns & 1) != 0
            0,            // PEG: считается отдельно
            0xFFFFFFFF    // POWER: всегда true
    };

    // Биты одной клетки в cellState:
    //   0..2 — kind, 3..6 — ns (0..15), 7 — текущий сигнал
    private static final int SIG_BIT = 0x80;
    private static final int NS_SHIFT = 3;
    private static final int NS_MASK = 0x78;
    private static final int KIND_MASK = 0x07;

    private final int[] denseOfWorld; // world idx -> dense slot (-1 если не активна)
    private final int[] worldIndex;   // dense slot -> world idx
    private final byte[] cellState;
    private boolean[] inDirty;
    private boolean[] inNextDirty;
    private final int[] outNeighbor;

    // Дополнительные рёбра (power: 4 соседа; getter-связи: 2 цели на геттер)
    private final int[] extraHead;
    private int[] edgeTarget = new int[1024];
    private int[] edgeNext = new int[1024];
    private int edgeCount = 0;
    private int freeEdge = -1;

    private int denseCount = 0;
    private int activeCellsCount = 0;
    private final int[] freeSlots;
    private int freeSlotCount = 0;
    private boolean hasPegs = false;

    private int[] dirty;
    private int[] nextDirty;
    private int dirtyCount = 0;
    private int nextDirtyCount = 0;
    private final int[] pendingChanges;
    private int pendingChangesCount = 0;

    // ===== Инкрементальные правки мира =====
    private final Object editLock = new Object();
    private final int[] pendingEditCells = new int[128];
    private volatile int pendingEditCount = 0;
    private volatile boolean activeCellsDirty = true;

    // ===== Интегральные схемы =====
    private final Map<Integer, CircuitRuntime> circuitRuntimes = new ConcurrentHashMap<>();
    private List<CircuitInstance> activeCircuits = new ArrayList<>();
    private boolean hasCircuits = false;
    // Нативные сигналы/версии интегральных схем (для рендера и getCircuitSignals)
    private final Map<Integer, boolean[]> nativeCircuitSignals = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> nativeCircuitVersions = new ConcurrentHashMap<>();
    private volatile int[] nativeCircuitIds = new int[0];

    private static final class CircuitPack {
        int count;
        int[] meta = new int[0];
        int[] cells = new int[0];
        int[] ports = new int[0];
        int[] ids = new int[0];
        int[] lengths = new int[0];
        long[] fastTables = new long[0];
    }

    private static CircuitFastTable fastTableFor(CircuitInstance inst) {
        if (inst == null || !inst.fastEnabled) return null;
        CircuitFastTable ft = inst.fastTable;
        if (ft == null || ft.def != inst.def) return null;
        return ft;
    }

    private static CircuitPathTable pathTableFor(CircuitInstance inst) {
        if (inst == null || !inst.fastEnabled) return null;
        CircuitPathTable pt = inst.fastPath;
        if (pt == null || pt.def != inst.def) return null;
        return pt;
    }

    private static final int[] DX = {0, 1, 0, -1};
    private static final int[] DY = {-1, 0, 1, 0};

    // ===== Управление скоростью =====
    private final AtomicInteger currentSpeed = new AtomicInteger(60);
    private final AtomicBoolean isRunning = new AtomicBoolean(true);
    private final AtomicBoolean isPaused = new AtomicBoolean(false);
    private final AtomicBoolean unlimitedSpeed = new AtomicBoolean(false);

    private volatile long publishedTicks = 0;
    private volatile int actualTps = 0;
    private volatile double tpsSmoothed = 0;
    private long lastTpsUpdateNanos = 0;
    private Thread tpsThread;
    private volatile boolean tpsThreadRunning = false;

    // ===== DEBUG =====
    private static final int TICK_HISTORY = 60;
    private volatile int tickSampleEvery = 10;
    private volatile int avgWindow = 100;
    private final long[] tickNanosHistory = new long[TICK_HISTORY];
    private volatile int tickHistoryPos = 0;
    private volatile int tickHistoryCount = 0;

    private volatile long lastTickNanos = 0L;
    private int lastDirtyCount = 0;
    private int lastPendingChangesCount = 0;

    private volatile long lastRebuildNanos = 0L;
    private volatile long lastPhase1Nanos = 0L;
    private volatile long lastPhase2Nanos = 0L;
    private volatile long lastPropagateNanos = 0L;

    private int lastRebuildCells = 0;
    private int lastPropagateCalls = 0;

    private long aggRebuildNs, aggPhase1Ns, aggPhase2Ns, aggPropagateNs;
    private long aggMinTickNs, aggMaxTickNs, aggTickSumNs;
    private int aggDirtySum, aggActiveSum, aggChangesSum, aggPropsSum;
    private int aggRebuildCellsMax;
    private int aggSampleCount;

    private volatile long snapAvgTickNs, snapMinTickNs, snapMaxTickNs;
    private volatile long snapAvgRebuildNs, snapAvgPhase1Ns, snapAvgPhase2Ns, snapAvgPropagateNs;
    private volatile int snapAvgDirty, snapAvgActive, snapAvgChanges, snapAvgProps;
    private volatile int snapRebuildCellsMax;
    private volatile int snapProgressDone, snapProgressTotal;

    private long tickSampleCounter = 0;
    private boolean samplingThisTick = false;
    private int propagateCallsThisTick = 0;
    private volatile boolean tickProfiling = false;

    private Thread simThread;
    private volatile boolean simThreadRunning = false;
    private final Object loopLock = new Object();

    private volatile long intervalNanos = 16_666_667L;
    private volatile boolean configDirty = false;

    private final List<Runnable> tickListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    // Отложенная публикация ревизии рендеру (не чаще раза в батч тиков)
    private boolean renderDirty = false;

    // ===== Нативный бэкенд (C++/JNI), опционально =====
    private volatile long nativeHandle = 0L;
    private volatile boolean nativeActive = false;
    private Thread nativeSyncThread;
    private volatile boolean nativeSyncRunning = false;
    private long lastNativeSignalRev = -1L;

    // Виртуального пропуска циклов нет: считаем только реальные тики.

    public SimulationEngine(World world) {
        this.world = world;
        this.size = world.getSize();
        this.layers = world.getLayers();
        this.layerSize = size * size;
        this.capacity = layers * layerSize;
        if ((size & (size - 1)) == 0) {
            int sh = 0;
            int v = size;
            while ((v >>= 1) != 0) sh++;
            this.sizeShift = sh;
            this.sizeMask = size - 1;
        } else {
            this.sizeShift = 0;
            this.sizeMask = -1;
        }

        this.worldBlockTypes = world.blockTypes;
        this.worldBlockDirs = world.blockDirs;
        this.worldBlockStates = world.blockStates;
        this.worldSignals = world.getSignalsArray();

        this.denseOfWorld = new int[capacity];
        this.worldIndex = new int[capacity];
        this.cellState = new byte[capacity];
        this.inDirty = new boolean[capacity];
        this.inNextDirty = new boolean[capacity];
        this.outNeighbor = new int[capacity];
        this.extraHead = new int[capacity];
        this.dirty = new int[capacity];
        this.nextDirty = new int[capacity];
        this.pendingChanges = new int[capacity];
        this.freeSlots = new int[capacity];

        Arrays.fill(denseOfWorld, -1);
        Arrays.fill(outNeighbor, -1);
        Arrays.fill(extraHead, -1);

        this.currentSpeed.set(Config.getInstance().getSimulationSpeed());
        updateIntervalFromSpeed();
        if (NativeCore.isAvailable()) {
            long h = 0L;
            try {
                CircuitPack cp = packCircuits();
                h = NativeCore.create(size, layers, worldBlockTypes, worldBlockDirs,
                        worldSignals, worldBlockStates, currentSpeed.get(), unlimitedSpeed.get(),
                        cp.count, cp.meta, cp.cells, cp.ports, cp.fastTables);
                if (h != 0L) {
                    nativeHandle = h;
                    nativeActive = true;
                    updateNativeCircuitViews(cp);
                    // -1 гарантирует первый sync даже если нативный поток успел сделать тики до старта sync-потока
                    lastNativeSignalRev = -1L;
                    startNativeSyncThread();
                }
            } catch (Throwable t) {
                nativeActive = false;
                nativeHandle = 0L;
                if (h != 0L) {
                    try { NativeCore.destroy(h); } catch (Throwable ignored) {}
                }
                nativeCircuitSignals.clear();
                nativeCircuitVersions.clear();
                nativeCircuitIds = new int[0];
                System.err.println("Native core init failed, using Java: " + t);
            }
        }
        if (!nativeActive) {
            startSimThread();
            startTpsCounter();
        }
    }

    // ============================================================
    // Публичный API
    // ============================================================

    public void addTickListener(Runnable listener) {
        if (listener == null) return;
        if (nativeActive) switchToJavaBackend();
        tickListeners.add(listener);
    }

    public void removeTickListener(Runnable listener) {
        if (listener != null) tickListeners.remove(listener);
    }

    /** Полная пересборка (загрузка карты, вставка области, скрипты, undo/redo). */
    public void markWorldChanged() {
        if (nativeActive) {
            long h = nativeHandle;
            if (h != 0L) {
                CircuitPack cp = packCircuits();
                NativeCore.rebuild(h, worldBlockTypes, worldBlockDirs, worldSignals, worldBlockStates,
                        cp.count, cp.meta, cp.cells, cp.ports, cp.fastTables);
                updateNativeCircuitViews(cp);
                syncNativeForce();
            }
            return;
        }
        synchronized (editLock) {
            pendingEditCount = 0;
        }
        activeCellsDirty = true;
        configDirty = true;
    }

    /** Одиночная правка клетки: локальный инкрементальный пересчёт без полного rebuild. */
    public void markCellChanged(int layer, int x, int y) {
        if (layer < 0 || layer >= layers || x < 0 || x >= size || y < 0 || y >= size) {
            markWorldChanged();
            return;
        }
        if (nativeActive) {
            long h = nativeHandle;
            if (h != 0L) {
                if (world.getCircuitCount() > 0) {
                    CircuitPack cp = packCircuits();
                    NativeCore.rebuild(h, worldBlockTypes, worldBlockDirs, worldSignals, worldBlockStates,
                            cp.count, cp.meta, cp.cells, cp.ports, cp.fastTables);
                    updateNativeCircuitViews(cp);
                    syncNativeForce();
                } else {
                    int w = layer * layerSize + y * size + x;
                    NativeCore.cellChanged(h, layer, x, y, worldBlockTypes[w], worldBlockDirs[w],
                            worldSignals[w], worldBlockStates[w]);
                }
            }
            return;
        }
        int w = layer * layerSize + y * size + x;
        synchronized (editLock) {
            if (activeCellsDirty) return; // полная пересборка всё равно всё учтёт
            if (pendingEditCount >= pendingEditCells.length) {
                pendingEditCount = 0;
                activeCellsDirty = true;
            } else {
                pendingEditCells[pendingEditCount++] = w;
            }
        }
        configDirty = true;
    }

    public void setOnTickComplete(Runnable callback) {
        if (callback != null && nativeActive) switchToJavaBackend();
        this.onTickComplete = callback;
    }

    public void start() {
        isPaused.set(false); isRunning.set(true); updateIntervalFromSpeed();
        if (nativeActive) {
            long h = nativeHandle;
            if (h != 0L) NativeCore.start(h);
            return;
        }
        signalConfigChange();
    }

    public void pause() {
        isPaused.set(true); tpsSmoothed = 0; actualTps = 0;
        if (nativeActive) {
            long h = nativeHandle;
            if (h != 0L) {
                NativeCore.pause(h);
                syncNativeForce();
            }
            return;
        }
        flushRenderDirty();
        signalConfigChange();
    }

    public void stop() {
        isRunning.set(false); isPaused.set(false);
        if (nativeActive) {
            long h = nativeHandle;
            if (h != 0L) {
                NativeCore.stop(h);
                syncNativeForce();
            }
            return;
        }
        flushRenderDirty();
        signalConfigChange();
        synchronized (loopLock) {
            simThreadRunning = false;
            if (simThread != null) { simThread.interrupt(); simThread = null; }
        }
    }

    public void step() {
        if (!isPaused.get()) return;
        if (nativeActive) {
            long h = nativeHandle;
            if (h != 0L) {
                NativeCore.step(h);
                syncNativeForce();
            }
            return;
        }
        tickOnce();
    }

    public void setUnlimitedSpeed(boolean unlimited) {
        boolean was = unlimitedSpeed.getAndSet(unlimited);
        if (was != unlimited) updateIntervalFromSpeed();
        if (nativeActive) {
            long h = nativeHandle;
            if (h != 0L) NativeCore.setUnlimited(h, unlimited);
            return;
        }
        if (was != unlimited) signalConfigChange();
    }

    public void setSpeed(int speed) {
        currentSpeed.set(speed);
        updateIntervalFromSpeed();
        if (nativeActive) {
            long h = nativeHandle;
            if (h != 0L) NativeCore.setSpeed(h, speed);
            return;
        }
        signalConfigChange();
    }

    private void flushRenderDirty() {
        if (renderDirty) {
            renderDirty = false;
            world.bumpRenderRevision();
        }
    }

    // ============================================================
    // Нативный бэкенд: синхронизация и переключение
    // ============================================================

    private void startNativeSyncThread() {
        nativeSyncRunning = true;
        Thread t = new Thread(() -> {
            while (nativeSyncRunning) {
                try {
                    Thread.sleep(16);
                } catch (InterruptedException e) {
                    if (!nativeSyncRunning) break;
                }
                if (!nativeSyncRunning) break;
                try {
                    syncNativeNow();
                } catch (Throwable ignored) {
                }
            }
        }, "native-sync");
        t.setDaemon(true);
        t.start();
        nativeSyncThread = t;
    }

    private void stopNativeSyncThread() {
        nativeSyncRunning = false;
        Thread t = nativeSyncThread;
        nativeSyncThread = null;
        if (t != null) {
            t.interrupt();
            try { t.join(300); } catch (InterruptedException ignored) {}
        }
    }

    private CircuitPack packCircuits() {
        List<CircuitInstance> list = world.getCircuitsSnapshot();
        CircuitPack p = new CircuitPack();
        int n = list.size();
        if (n == 0) return p;
        p.count = n;
        p.meta = new int[n * 12];
        p.ids = new int[n];
        p.lengths = new int[n];
        int[] widths = new int[n];
        int[] heights = new int[n];
        int[] layerArr = new int[n];
        int[] cellCounts = new int[n];
        int[] portCounts = new int[n];
        CircuitFastTable[] fastTables = new CircuitFastTable[n];
        int totalCells = 0;
        int totalPorts = 0;
        long totalFastLongs = 0;
        for (int i = 0; i < n; i++) {
            CircuitInstance inst = list.get(i);
            inst.initGeometry();
            CircuitDefinition def = inst.def;
            int cw = Math.max(1, def.width);
            int ch = Math.max(1, def.height);
            int cl = Math.max(1, def.getLayerCount());
            int pcnt = def.ports == null ? 0 : def.ports.size();
            widths[i] = cw;
            heights[i] = ch;
            layerArr[i] = cl;
            portCounts[i] = pcnt;
            int cc = cw * ch * cl;
            cellCounts[i] = cc;
            totalCells += cc;
            totalPorts += pcnt;
            CircuitFastTable ft = fastTableFor(inst);
            if (ft != null) {
                fastTables[i] = ft;
                totalFastLongs += ft.table.length;
            } else {
                CircuitPathTable pt = pathTableFor(inst);
                if (pt != null) totalFastLongs += pt.cells;
            }
        }
        p.cells = new int[totalCells];
        p.ports = new int[totalPorts * 4];
        if (totalFastLongs > Integer.MAX_VALUE - 8) {
            throw new IllegalStateException("Fast tables are too large");
        }
        p.fastTables = totalFastLongs == 0 ? new long[0] : new long[(int) totalFastLongs];
        int cellOff = 0;
        int portOff = 0;
        int fastOff = 0;
        for (int i = 0; i < n; i++) {
            CircuitInstance inst = list.get(i);
            CircuitDefinition def = inst.def;
            int cw = widths[i], ch = heights[i], cl = layerArr[i];
            int pcnt = portCounts[i], cc = cellCounts[i];
            p.ids[i] = inst.id;
            p.lengths[i] = cc;
            int mb = i * 12;
            p.meta[mb] = inst.id;
            p.meta[mb + 1] = cw;
            p.meta[mb + 2] = ch;
            p.meta[mb + 3] = cl;
            p.meta[mb + 4] = cellOff;
            p.meta[mb + 5] = cc;
            p.meta[mb + 6] = portOff;
            p.meta[mb + 7] = pcnt;
            CircuitFastTable ft = fastTables[i];
            if (ft != null) {
                p.meta[mb + 8] = ft.inputs;
                p.meta[mb + 9] = ft.words;
                p.meta[mb + 10] = fastOff;
                System.arraycopy(ft.table, 0, p.fastTables, fastOff, ft.table.length);
                fastOff += ft.table.length;
            } else {
                CircuitPathTable pt = pathTableFor(inst);
                if (pt != null) {
                    // meta[8] == -2 — путевой режим (цикл): дальше лежит arrowNext по клеткам.
                    p.meta[mb + 8] = -2;
                    p.meta[mb + 9] = 0;
                    p.meta[mb + 10] = fastOff;
                    for (int k = 0; k < pt.cells && k < pt.arrowNext.length; k++) {
                        p.fastTables[fastOff + k] = pt.arrowNext[k];
                    }
                    fastOff += pt.cells;
                } else {
                    p.meta[mb + 8] = -1;
                    p.meta[mb + 9] = 0;
                    p.meta[mb + 10] = 0;
                }
            }
            int cellPos = cellOff;
            for (int l = 0; l < cl; l++) {
                String[][] lb = def.getLayerBlocks(l);
                for (int y = 0; y < ch; y++) {
                    for (int x = 0; x < cw; x++) {
                        String raw = (lb != null && y < lb.length && lb[y] != null && x < lb[y].length)
                                ? lb[y][x] : "0";
                        p.cells[cellPos++] = CircuitRuntime.packCellToken(raw);
                    }
                }
            }
            cellOff += cc;
            for (int pi = 0; pi < pcnt; pi++) {
                Port port = def.ports.get(pi);
                int px = Math.max(0, Math.min(cw - 1, port.x));
                int py = Math.max(0, Math.min(ch - 1, port.y));
                int pinLocal = py * cw + px;
                int pwX = inst.getPortWorldX(pi);
                int pwY = inst.getPortWorldY(pi);
                int pinWorld = inst.layer * layerSize + pwY * size + pwX;
                Side s = inst.getPortWorldSide(pi);
                int tx = pwX + s.dx;
                int ty = pwY + s.dy;
                int adj = (tx >= 0 && ty >= 0 && tx < size && ty < size)
                        ? (inst.layer * layerSize + ty * size + tx) : -1;
                int pp = (portOff + pi) * 4;
                p.ports[pp] = pinLocal;
                p.ports[pp + 1] = pinWorld;
                p.ports[pp + 2] = adj;
                p.ports[pp + 3] = (port.kind == Port.Kind.OUT) ? 1 : 0;
            }
            portOff += pcnt;
        }
        return p;
    }

    private void updateNativeCircuitViews(CircuitPack cp) {
        HashSet<Integer> alive = new HashSet<>();
        for (int i = 0; i < cp.count; i++) {
            int id = cp.ids[i];
            alive.add(id);
            boolean[] arr = nativeCircuitSignals.get(id);
            if (arr == null || arr.length != cp.lengths[i]) {
                nativeCircuitSignals.put(id, new boolean[cp.lengths[i]]);
                nativeCircuitVersions.put(id, -1);
            }
        }
        nativeCircuitSignals.keySet().removeIf(id -> !alive.contains(id));
        nativeCircuitVersions.keySet().removeIf(id -> !alive.contains(id));
        nativeCircuitIds = cp.ids.clone();
    }

    private boolean syncNativeCircuitViews(long h, boolean force) {
        int[] ids = nativeCircuitIds;
        if (ids.length == 0) return false;
        boolean changed = false;
        for (int id : ids) {
            boolean[] arr = nativeCircuitSignals.get(id);
            if (arr == null) continue;
            int ver = NativeCore.getCircuitSignalVersion(h, id);
            Integer old = nativeCircuitVersions.get(id);
            if (force || old == null || ver != old.intValue()) {
                int newVer = NativeCore.syncCircuitSignals(h, id, arr);
                if (newVer >= 0) {
                    nativeCircuitVersions.put(id, newVer);
                    changed = true;
                }
            }
        }
        return changed;
    }

    private void syncNativeNow() {
        long h = nativeHandle;
        if (!nativeActive || h == 0L) return;
        boolean changed = false;
        long rev = NativeCore.getSignalRevision(h);
        if (rev != lastNativeSignalRev) {
            NativeCore.syncWorld(h, worldSignals, worldBlockStates);
            lastNativeSignalRev = rev;
            changed = true;
        }
        if (syncNativeCircuitViews(h, false)) changed = true;
        if (changed) world.bumpRenderRevision();
    }

    private void syncNativeForce() {
        long h = nativeHandle;
        if (!nativeActive || h == 0L) return;
        long rev = NativeCore.getSignalRevision(h);
        NativeCore.syncWorld(h, worldSignals, worldBlockStates);
        lastNativeSignalRev = rev;
        syncNativeCircuitViews(h, true);
        world.bumpRenderRevision();
    }

    /** Переход с нативного ядра на Java (нужен для схем/скриптов/debug). */
    private void switchToJavaBackend() {
        if (!nativeActive) return;
        long h = nativeHandle;
        stopNativeSyncThread();
        if (h != 0L) {
            try { NativeCore.syncWorld(h, worldSignals, worldBlockStates); } catch (Throwable ignored) {}
            try { NativeCore.destroy(h); } catch (Throwable ignored) {}
        }
        nativeHandle = 0L;
        nativeActive = false;
        nativeCircuitSignals.clear();
        nativeCircuitVersions.clear();
        nativeCircuitIds = new int[0];
        world.bumpRenderRevision();
        synchronized (editLock) {
            pendingEditCount = 0;
        }
        activeCellsDirty = true;
        configDirty = true;
        tpsSmoothed = 0;
        actualTps = 0;
        publishedTicks = 0;
        startSimThread();
        startTpsCounter();
    }

    // ============================================================
    // Dense-ядро: утилиты
    // ============================================================

    private int idx(int layer, int x, int y) {
        return layer * layerSize + y * size + x;
    }

    private static byte kindOf(int type) {
        switch (type) {
            case World.TYPE_ARROW:
            case World.TYPE_OR:
            case World.TYPE_BRIDGE:
            case World.TYPE_GETTER:
            case World.TYPE_TEXT:
                return KIND_WIRE;
            case World.TYPE_NOT:
                return KIND_NOT;
            case World.TYPE_AND:
                return KIND_AND;
            case World.TYPE_XOR:
                return KIND_XOR;
            case World.TYPE_PEG:
                return KIND_PEG;
            case World.TYPE_POWER:
                return KIND_POWER;
            default:
                return KIND_EMPTY;
        }
    }

    private int edgeAlloc(int target, int next) {
        int e;
        if (freeEdge >= 0) {
            e = freeEdge;
            freeEdge = edgeNext[e];
            edgeTarget[e] = target;
            edgeNext[e] = next;
            return e;
        }
        e = edgeCount++;
        if (e >= edgeTarget.length) {
            int nc = Math.max(64, edgeTarget.length * 2);
            edgeTarget = Arrays.copyOf(edgeTarget, nc);
            edgeNext = Arrays.copyOf(edgeNext, nc);
        }
        edgeTarget[e] = target;
        edgeNext[e] = next;
        return e;
    }

    private void addExtraEdge(int source, int target) {
        if (target < 0) return;
        extraHead[source] = edgeAlloc(target, extraHead[source]);
    }

    private void addEdgeToWorld(int source, int targetWorldIdx) {
        if (targetWorldIdx < 0 || targetWorldIdx >= capacity) return;
        int td = denseOfWorld[targetWorldIdx];
        if (td >= 0) addExtraEdge(source, td);
    }

    private void clearEdges(int id) {
        int e = extraHead[id];
        while (e != -1) {
            int nx = edgeNext[e];
            edgeNext[e] = freeEdge;
            freeEdge = e;
            e = nx;
        }
        extraHead[id] = -1;
        outNeighbor[id] = -1;
    }

    private void rebuildSourceEdges(int w, int id) {
        clearEdges(id);
        int layer = w / layerSize;
        int base = layer * layerSize;
        int local = w - base;
        int x = sizeMask >= 0 ? (local & sizeMask) : (local % size);
        int y = sizeMask >= 0 ? (local >>> sizeShift) : (local / size);
        int type = worldBlockTypes[w];
        int dir = worldBlockDirs[w] & 3;

        if (type == World.TYPE_ARROW || type == World.TYPE_AND || type == World.TYPE_OR
                || type == World.TYPE_XOR || type == World.TYPE_NOT) {
            int nx = x + DX[dir], ny = y + DY[dir];
            if (nx >= 0 && nx < size && ny >= 0 && ny < size) {
                int td = denseOfWorld[base + ny * size + nx];
                if (td >= 0) outNeighbor[id] = td;
            }
        } else if (type == World.TYPE_BRIDGE) {
            int nx = x + DX[dir] * 2, ny = y + DY[dir] * 2;
            if (nx >= 0 && nx < size && ny >= 0 && ny < size) {
                int td = denseOfWorld[base + ny * size + nx];
                if (td >= 0) outNeighbor[id] = td;
            }
        } else if (type == World.TYPE_POWER) {
            if (y > 0) addEdgeToWorld(id, w - size);
            if (y + 1 < size) addEdgeToWorld(id, w + size);
            if (x > 0) addEdgeToWorld(id, w - 1);
            if (x + 1 < size) addEdgeToWorld(id, w + 1);
        }

        // Getter-связи действуют для любого активного источника сигнала
        if (y > 0) {
            int gw = w - size;
            if (worldBlockTypes[gw] == World.TYPE_GETTER && (worldBlockDirs[gw] & 3) == 0) {
                addEdgeToWorld(id, gw);
                if (y >= 2) addEdgeToWorld(id, gw - size);
            }
        }
        if (x + 1 < size) {
            int gw = w + 1;
            if (worldBlockTypes[gw] == World.TYPE_GETTER && (worldBlockDirs[gw] & 3) == 1) {
                addEdgeToWorld(id, gw);
                if (x + 2 < size) addEdgeToWorld(id, gw + 1);
            }
        }
        if (y + 1 < size) {
            int gw = w + size;
            if (worldBlockTypes[gw] == World.TYPE_GETTER && (worldBlockDirs[gw] & 3) == 2) {
                addEdgeToWorld(id, gw);
                if (y + 2 < size) addEdgeToWorld(id, gw + size);
            }
        }
        if (x > 0) {
            int gw = w - 1;
            if (worldBlockTypes[gw] == World.TYPE_GETTER && (worldBlockDirs[gw] & 3) == 3) {
                addEdgeToWorld(id, gw);
                if (x >= 2) addEdgeToWorld(id, gw - 1);
            }
        }
    }

    // ============================================================
    // Полная пересборка
    // ============================================================

    private void rebuild() {
        synchronized (editLock) {
            pendingEditCount = 0;
        }
        boolean clearedVisual = false;
        Arrays.fill(denseOfWorld, -1);
        denseCount = 0;
        activeCellsCount = 0;
        freeSlotCount = 0;
        hasPegs = false;
        edgeCount = 0;
        freeEdge = -1;

        for (int w = 0; w < capacity; w++) {
            int type = worldBlockTypes[w];
            if (type != World.TYPE_EMPTY && type != World.TYPE_CIRCUIT) {
                int d = denseCount++;
                denseOfWorld[w] = d;
                worldIndex[d] = w;
                cellState[d] = (byte) (kindOf(type) | (worldSignals[w] ? SIG_BIT : 0));
                outNeighbor[d] = -1;
                extraHead[d] = -1;
                inDirty[d] = false;
                inNextDirty[d] = false;
                if (type == World.TYPE_PEG) hasPegs = true;
            } else if (type == World.TYPE_EMPTY) {
                if (worldSignals[w] || worldBlockStates[w]) clearedVisual = true;
                worldSignals[w] = false;
                worldBlockStates[w] = false;
            }
        }
        if (clearedVisual) world.bumpRenderRevision();
        activeCellsCount = denseCount;

        for (int d = 0; d < denseCount; d++) {
            rebuildSourceEdges(worldIndex[d], d);
        }

        // Начальные вклады от уже активных сигналов
        for (int d = 0; d < denseCount; d++) {
            if ((cellState[d] & SIG_BIT) == 0) continue;
            int t = outNeighbor[d];
            if (t >= 0) cellState[t] = (byte) (cellState[t] + (1 << NS_SHIFT));
            int e = extraHead[d];
            while (e != -1) {
                int et = edgeTarget[e];
                cellState[et] = (byte) (cellState[et] + (1 << NS_SHIFT));
                e = edgeNext[e];
            }
        }

        // === Синхронизация встроенных симуляций схем ===
        activeCircuits = world.getCircuitsSnapshot();
        hasCircuits = !activeCircuits.isEmpty();
        if (hasCircuits) {
            HashSet<Integer> alive = new HashSet<>();
            for (CircuitInstance inst : activeCircuits) {
                alive.add(inst.id);
                inst.initGeometry();
                if (!circuitRuntimes.containsKey(inst.id)) {
                    circuitRuntimes.put(inst.id, new CircuitRuntime(inst.def));
                }
            }
            circuitRuntimes.keySet().removeIf(id -> !alive.contains(id));
            for (CircuitInstance inst : activeCircuits) {
                CircuitRuntime rt = circuitRuntimes.get(inst.id);
                if (rt == null) continue;
                CircuitFastTable ft = fastTableFor(inst);
                int pc = rt.getPinCount();
                for (int pi = 0; pi < pc; pi++) {
                    boolean pinVal;
                    if (ft != null) {
                        int px = inst.getPortWorldX(pi);
                        int py = inst.getPortWorldY(pi);
                        pinVal = rt.pinIsOut[pi] && worldSignals[idx(inst.layer, px, py)];
                    } else {
                        pinVal = rt.getPinSignal(pi);
                    }
                    rt.setLastOut(pi, rt.pinIsOut[pi] && pinVal);
                    if (!rt.pinIsOut[pi] || !pinVal) continue;
                    Side s = inst.getPortWorldSide(pi);
                    int tx = inst.getPortWorldX(pi) + s.dx;
                    int ty = inst.getPortWorldY(pi) + s.dy;
                    if (tx < 0 || ty < 0 || tx >= size || ty >= size) continue;
                    int target = idx(inst.layer, tx, ty);
                    if (worldBlockTypes[target] != World.TYPE_CIRCUIT) {
                        int td = denseOfWorld[target];
                        if (td >= 0) cellState[td] = (byte) (cellState[td] + (1 << NS_SHIFT));
                    }
                }
            }
        } else {
            circuitRuntimes.clear();
        }

        dirtyCount = 0;
        for (int d = 0; d < denseCount; d++) {
            inDirty[d] = true;
            dirty[dirtyCount++] = d;
        }
        nextDirtyCount = 0;
        pendingChangesCount = 0;
        activeCellsDirty = false;
        renderDirty = true;
    }

    // ============================================================
    // Инкрементальный пересчёт после одиночной правки клетки
    // ============================================================

    private void drainPendingEdits() {
        synchronized (editLock) {
            if (pendingEditCount == 0) return;
            if (activeCellsDirty) { pendingEditCount = 0; return; }
            if (hasCircuits) {
                pendingEditCount = 0;
                activeCellsDirty = true;
                return;
            }
            int count = pendingEditCount;
            pendingEditCount = 0;
            for (int i = 0; i < count; i++) {
                applyIncrementalEdit(pendingEditCells[i]);
                if (activeCellsDirty) return;
            }
        }
        flushRenderDirty();
    }

    private void applyIncrementalEdit(int w) {
        int layer = w / layerSize;
        int base = layer * layerSize;
        int local = w - base;
        int x = sizeMask >= 0 ? (local & sizeMask) : (local % size);
        int y = sizeMask >= 0 ? (local >>> sizeShift) : (local / size);

        int type = worldBlockTypes[w];
        int slot = denseOfWorld[w];
        boolean shouldActive = type != World.TYPE_EMPTY && type != World.TYPE_CIRCUIT;
        int oldKind = slot >= 0 ? (cellState[slot] & KIND_MASK) : KIND_EMPTY;
        int newKind = shouldActive ? kindOf(type) : KIND_EMPTY;
        if (!shouldActive) {
            if (slot >= 0) {
                clearEdges(slot);
                cellState[slot] = KIND_EMPTY;
                denseOfWorld[w] = -1;
                if (freeSlotCount < freeSlots.length) freeSlots[freeSlotCount++] = slot;
                if (activeCellsCount > 0) activeCellsCount--;
            }
            if (type == World.TYPE_EMPTY) {
                if (worldSignals[w] || worldBlockStates[w]) {
                    worldSignals[w] = false;
                    worldBlockStates[w] = false;
                }
            }
        } else {
            if (slot < 0) {
                if (freeSlotCount > 0) {
                    slot = freeSlots[--freeSlotCount];
                } else {
                    if (denseCount >= capacity) {
                        activeCellsDirty = true;
                        return;
                    }
                    slot = denseCount++;
                }
                denseOfWorld[w] = slot;
                worldIndex[slot] = w;
                activeCellsCount++;
                cellState[slot] = (byte) (kindOf(type) | (worldSignals[w] ? SIG_BIT : 0));
                outNeighbor[slot] = -1;
                extraHead[slot] = -1;
                inDirty[slot] = false;
                inNextDirty[slot] = false;
            } else {
                cellState[slot] = (byte) (kindOf(type) | (worldSignals[w] ? SIG_BIT : 0));
            }
            if (type == World.TYPE_PEG) hasPegs = true;
        }
        if (oldKind == KIND_PEG || newKind == KIND_PEG) markAlignedPegsDirtyNow(w);
        // Пересобираем исходящие связи у источников в радиусе 2
        int y0 = Math.max(0, y - 2), y1 = Math.min(size - 1, y + 2);
        int x0 = Math.max(0, x - 2), x1 = Math.min(size - 1, x + 2);
        for (int yy = y0; yy <= y1; yy++) {
            int row = base + yy * size;
            for (int xx = x0; xx <= x1; xx++) {
                int tw = row + xx;
                int sd = denseOfWorld[tw];
                if (sd >= 0 && (cellState[sd] & KIND_MASK) != KIND_EMPTY) {
                    rebuildSourceEdges(tw, sd);
                }
            }
        }

        // Пересчитываем ns у целей в радиусе 4 и помечаем их dirty
        y0 = Math.max(0, y - 4);
        y1 = Math.min(size - 1, y + 4);
        x0 = Math.max(0, x - 4);
        x1 = Math.min(size - 1, x + 4);
        for (int yy = y0; yy <= y1; yy++) {
            int row = base + yy * size;
            for (int xx = x0; xx <= x1; xx++) {
                int tw = row + xx;
                int td = denseOfWorld[tw];
                if (td < 0 || (cellState[td] & KIND_MASK) == KIND_EMPTY) continue;
                int val = computeNsAt(tw, td, layer, xx, yy);
                int st = cellState[td];
                int oldNs = (st >>> NS_SHIFT) & 15;
                cellState[td] = (byte) ((st & ~NS_MASK) | ((val & 15) << NS_SHIFT));
                markDirtyNow(td);
                if ((st & KIND_MASK) == KIND_PEG && ((oldNs == 0) != ((val & 15) == 0))) {
                    markAlignedPegsDirtyNow(tw);
                }
            }
        }
    }

    /**
     * Точная сумма вкладов всех активных источников в клетку target.
     * Повторяет contributeForwardDirect + contributeGettersDirect старого движка.
     */
    private int computeNsAt(int targetW, int targetDense, int layer, int x, int y) {
        int base = layer * layerSize;
        int sum = 0;

        // Соседи: провода/гейты/бриджи целятся через outNeighbor, power бьёт во все 4 стороны
        for (int d = 0; d < 4; d++) {
            int nx = x + DX[d], ny = y + DY[d];
            if (nx < 0 || nx >= size || ny < 0 || ny >= size) continue;
            int sw = base + ny * size + nx;
            int sd = denseOfWorld[sw];
            if (sd < 0) continue;
            int st = cellState[sd];
            if ((st & SIG_BIT) == 0) continue;
            int k = st & KIND_MASK;
            if (k == KIND_POWER || outNeighbor[sd] == targetDense) sum++;
        }

        // Источники на расстоянии 2: бриджи (outNeighbor на 2 клетки)
        for (int d = 0; d < 4; d++) {
            int nx = x - DX[d] * 2, ny = y - DY[d] * 2;
            if (nx < 0 || nx >= size || ny < 0 || ny >= size) continue;
            int sw = base + ny * size + nx;
            int sd = denseOfWorld[sw];
            if (sd >= 0 && (cellState[sd] & SIG_BIT) != 0 && outNeighbor[sd] == targetDense) sum++;
        }

        // Сама клетка — геттер: получает вклад от источника напротив своего направления
        if (worldBlockTypes[targetW] == World.TYPE_GETTER) {
            int d = worldBlockDirs[targetW] & 3;
            int sx = x - DX[d], sy = y - DY[d];
            if (sx >= 0 && sx < size && sy >= 0 && sy < size) {
                int sw = base + sy * size + sx;
                int sd = denseOfWorld[sw];
                if (sd >= 0 && (cellState[sd] & SIG_BIT) != 0) sum++;
            }
        }

        // Клетка за соседним геттером
        for (int d = 0; d < 4; d++) {
            int gx = x - DX[d], gy = y - DY[d];
            if (gx < 0 || gx >= size || gy < 0 || gy >= size) continue;
            int gw = base + gy * size + gx;
            if (worldBlockTypes[gw] != World.TYPE_GETTER || (worldBlockDirs[gw] & 3) != d) continue;
            int sx = gx - DX[d], sy = gy - DY[d];
            if (sx < 0 || sx >= size || sy < 0 || sy >= size) continue;
            int sw = base + sy * size + sx;
            int sd = denseOfWorld[sw];
            if (sd >= 0 && (cellState[sd] & SIG_BIT) != 0) sum++;
        }
        return sum;
    }

    private void markDirtyNow(int id) {
        if (!inDirty[id]) {
            inDirty[id] = true;
            dirty[dirtyCount++] = id;
        }
    }

    private void markAlignedPegsDirtyNow(int w) {
        int layer = w / layerSize;
        int local = w - layer * layerSize;
        for (int ol = 0; ol < layers; ol++) {
            if (ol == layer) continue;
            int od = denseOfWorld[ol * layerSize + local];
            if (od >= 0 && (cellState[od] & KIND_MASK) == KIND_PEG) markDirtyNow(od);
        }
    }

    private void markAlignedPegsNextDirty(int w) {
        int layer = w / layerSize;
        int local = w - layer * layerSize;
        for (int ol = 0; ol < layers; ol++) {
            if (ol == layer) continue;
            int od = denseOfWorld[ol * layerSize + local];
            if (od >= 0 && (cellState[od] & KIND_MASK) == KIND_PEG && !inNextDirty[od]) {
                inNextDirty[od] = true;
                nextDirty[nextDirtyCount++] = od;
            }
        }
    }

    // ============================================================
    // Тик
    // ============================================================

    private void simulateTick() {
        boolean prof = samplingThisTick;
        long tRebuild = 0, tPhase1 = 0, tPhase2 = 0;
        int rebuildCells = 0;

        if (activeCellsDirty) {
            long t0 = prof ? System.nanoTime() : 0L;
            rebuild();
            if (prof) tRebuild = System.nanoTime() - t0;
            rebuildCells = activeCellsCount;
        } else if (pendingEditCount != 0) {
            long t0 = prof ? System.nanoTime() : 0L;
            drainPendingEdits();
            if (activeCellsDirty) rebuild();
            if (prof) tRebuild = System.nanoTime() - t0;
            rebuildCells = activeCellsCount;
        }

        if (dirtyCount == 0 && !hasCircuits) {
            if (prof) {
                lastPendingChangesCount = 0;
                lastRebuildCells = rebuildCells;
                lastRebuildNanos = tRebuild;
                lastPhase1Nanos = 0;
                lastPhase2Nanos = 0;
                lastPropagateNanos = 0;
                lastPropagateCalls = 0;
            }
            return;
        }

        long t1 = prof ? System.nanoTime() : 0L;
        pendingChangesCount = 0;
        int dc = dirtyCount;
        for (int i = 0; i < dc; i++) {
            int id = dirty[i];
            inDirty[id] = false;
            int st = cellState[id];
            int k = st & KIND_MASK;
            if (k == KIND_EMPTY) continue;
            boolean newState = evaluateState(id, k, st);
            if (newState != ((st & SIG_BIT) != 0)) {
                pendingChanges[pendingChangesCount++] = id;
            }
        }
        dirtyCount = 0;
        if (prof) tPhase1 = System.nanoTime() - t1;

        long t2 = prof ? System.nanoTime() : 0L;
        long propAcc = 0;
        propagateCallsThisTick = 0;

        int pc = pendingChangesCount;
        for (int i = 0; i < pc; i++) {
            int id = pendingChanges[i];
            int st = cellState[id];
            boolean newState = (st & SIG_BIT) == 0;
            cellState[id] = (byte) (st ^ SIG_BIT);
            int w = worldIndex[id];
            worldSignals[w] = newState;
            worldBlockStates[w] = newState;
            int delta = newState ? +1 : -1;
            if (prof) {
                long tp = System.nanoTime();
                propagateDense(id, delta);
                propAcc += System.nanoTime() - tp;
            } else {
                propagateDense(id, delta);
            }
        }
        int changedCount = pc;
        boolean circuitVisualChanged = false;
        if (hasCircuits) {
            circuitVisualChanged = tickCircuits();
        }
        if (changedCount > 0 || circuitVisualChanged) {
            renderDirty = true;
        }
        if (prof) tPhase2 = System.nanoTime() - t2;

        if (prof) {
            lastPendingChangesCount = pc;
            lastRebuildCells = rebuildCells;
            lastPropagateCalls = propagateCallsThisTick;
        }
        pendingChangesCount = 0;

        int[] td = dirty;
        dirty = nextDirty;
        nextDirty = td;
        boolean[] tf = inDirty;
        inDirty = inNextDirty;
        inNextDirty = tf;
        dirtyCount = nextDirtyCount;
        nextDirtyCount = 0;

        if (prof) {
            lastRebuildNanos = tRebuild;
            lastPhase1Nanos = tPhase1;
            lastPhase2Nanos = tPhase2;
            lastPropagateNanos = propAcc;
        }

        if (!tickListeners.isEmpty()) {
            for (Runnable l : tickListeners) {
                try { l.run(); } catch (Exception ignored) {}
            }
        }
    }

    private boolean evaluateState(int id, int k, int st) {
        if (k == KIND_PEG) return computePegState(id);
        int n = (st >>> NS_SHIFT) & 15;
        return ((EVAL_MASK[k] >>> n) & 1) != 0;
    }

    private boolean computePegState(int id) {
        int value = (cellState[id] >>> NS_SHIFT) & 15;
        if (value > 0) return true;
        if (!hasPegs) return false;
        int w = worldIndex[id];
        int layer = w / layerSize;
        int local = w - layer * layerSize;
        for (int ol = 0; ol < layers; ol++) {
            if (ol == layer) continue;
            int ow = ol * layerSize + local;
            int od = denseOfWorld[ow];
            if (od >= 0) {
                int ost = cellState[od];
                if ((ost & KIND_MASK) == KIND_PEG && ((ost >>> NS_SHIFT) & 15) >= 1) return true;
            }
        }
        return false;
    }

    private void propagateDense(int id, int delta) {
        int t = outNeighbor[id];
        if (t >= 0) applyDelta(t, delta);
        int e = extraHead[id];
        while (e != -1) {
            applyDelta(edgeTarget[e], delta);
            e = edgeNext[e];
        }
    }

    private void propagateDenseFast(int id, int delta) {
        int t = outNeighbor[id];
        if (t >= 0) applyDeltaFast(t, delta);
        int e = extraHead[id];
        while (e != -1) {
            applyDeltaFast(edgeTarget[e], delta);
            e = edgeNext[e];
        }
    }

    private void applyDelta(int targetIdx, int delta) {
        if (samplingThisTick) propagateCallsThisTick++;
        applyDeltaCore(targetIdx, delta);
    }

    private void applyDeltaFast(int targetIdx, int delta) {
        applyDeltaCore(targetIdx, delta);
    }

    private void applyDeltaCore(int targetIdx, int delta) {
        int st = cellState[targetIdx];
        int oldNs = (st >>> NS_SHIFT) & 15;
        int newNs = oldNs + delta;
        cellState[targetIdx] = (byte) ((st & ~NS_MASK) | ((newNs & 15) << NS_SHIFT));

        if (!inNextDirty[targetIdx]) {
            inNextDirty[targetIdx] = true;
            nextDirty[nextDirtyCount++] = targetIdx;
        }

        if (hasPegs && (st & KIND_MASK) == KIND_PEG) {
            boolean wasPos = oldNs >= 1;
            boolean isPos = newNs >= 1;
            if (wasPos != isPos) {
                markAlignedPegsNextDirty(worldIndex[targetIdx]);
            }
        }
    }

    /**
     * Быстрый тик без профилировочных ветвлений и таймеров — используется в unlimited-цикле.
     */
    private void fireTickListeners() {
        for (Runnable l : tickListeners) {
            try { l.run(); } catch (Exception ignored) {}
        }
    }

    private void simulateTickFastCore() {
        if (dirtyCount == 0 && !hasCircuits) return;

        pendingChangesCount = 0;
        int dc = dirtyCount;
        for (int i = 0; i < dc; i++) {
            int id = dirty[i];
            inDirty[id] = false;
            int st = cellState[id];
            int k = st & KIND_MASK;
            if (k == KIND_EMPTY) continue;
            boolean newState = evaluateState(id, k, st);
            if (newState != ((st & SIG_BIT) != 0)) {
                pendingChanges[pendingChangesCount++] = id;
            }
        }
        dirtyCount = 0;

        int pc = pendingChangesCount;
        for (int i = 0; i < pc; i++) {
            int id = pendingChanges[i];
            int st = cellState[id];
            boolean newState = (st & SIG_BIT) == 0;
            cellState[id] = (byte) (st ^ SIG_BIT);
            int w = worldIndex[id];
            worldSignals[w] = newState;
            worldBlockStates[w] = newState;
            propagateDenseFast(id, newState ? +1 : -1);
        }
        if (pc > 0) renderDirty = true;
        if (hasCircuits && tickCircuits()) renderDirty = true;
        pendingChangesCount = 0;

        int[] td = dirty;
        dirty = nextDirty;
        nextDirty = td;
        boolean[] tf = inDirty;
        inDirty = inNextDirty;
        inNextDirty = tf;
        dirtyCount = nextDirtyCount;
        nextDirtyCount = 0;
    }

    private void applyDeltaWorld(int targetWorldIdx, int delta) {
        if (targetWorldIdx < 0 || targetWorldIdx >= capacity) return;
        int td = denseOfWorld[targetWorldIdx];
        if (td >= 0) applyDelta(td, delta);
    }

    private boolean readExternalSignal(int targetIdx) {
        int type = worldBlockTypes[targetIdx];
        if (type == World.TYPE_EMPTY) return false;
        if (type == World.TYPE_CIRCUIT) {
            int x = sizeMask >= 0 ? (targetIdx & sizeMask) : (targetIdx % size);
            int y = sizeMask >= 0 ? ((targetIdx / size) & sizeMask) : ((targetIdx / size) % size);
            int layer = targetIdx / layerSize;
            return world.isCircuitPortCell(layer, x, y) && worldSignals[targetIdx];
        }
        return worldSignals[targetIdx];
    }

    private boolean tickCircuits() {
        boolean visualChanged = false;

        // Фаза 1: читаем входы всех схем (быстрые — битмаской, обычные — в runtime).
        for (CircuitInstance inst : activeCircuits) {
            CircuitFastTable ft = fastTableFor(inst);
            if (ft != null) {
                long mask = 0L;
                int inBit = 0;
                for (int pi = 0, pc = ft.ports; pi < pc; pi++) {
                    Port port = inst.def.ports.get(pi);
                    if (port.kind == Port.Kind.OUT) continue;
                    boolean ext = false;
                    Side s = inst.getPortWorldSide(pi);
                    int tx = inst.getPortWorldX(pi) + s.dx;
                    int ty = inst.getPortWorldY(pi) + s.dy;
                    if (tx >= 0 && ty >= 0 && tx < size && ty < size) {
                        ext = readExternalSignal(idx(inst.layer, tx, ty));
                    }
                    if (ext) mask |= (1L << inBit);
                    inBit++;
                }
                inst.fastInputMask = mask;
                continue;
            }
            CircuitRuntime rt = circuitRuntimes.get(inst.id);
            if (rt == null) continue;
            int pc = rt.getPinCount();
            for (int pi = 0; pi < pc; pi++) {
                if (rt.pinIsOut[pi]) continue;
                Side s = inst.getPortWorldSide(pi);
                int tx = inst.getPortWorldX(pi) + s.dx;
                int ty = inst.getPortWorldY(pi) + s.dy;
                boolean ext = false;
                if (tx >= 0 && ty >= 0 && tx < size && ty < size) {
                    ext = readExternalSignal(idx(inst.layer, tx, ty));
                }
                rt.feedExternalInput(pi, ext);
            }
        }

        // Фаза 2: тикаем только обычные схемы.
        for (CircuitInstance inst : activeCircuits) {
            if (fastTableFor(inst) != null) continue;
            CircuitRuntime rt = circuitRuntimes.get(inst.id);
            if (rt != null) {
                rt.setFastPath(pathTableFor(inst));
                rt.tick();
            }
        }

        // Фаза 3: записываем сигналы портов в мир.
        for (CircuitInstance inst : activeCircuits) {
            CircuitFastTable ft = fastTableFor(inst);
            if (ft != null) {
                CircuitRuntime rt = circuitRuntimes.get(inst.id);
                int pc = ft.ports;
                int rowOff = (int) inst.fastInputMask * ft.words;
                boolean portChanged = false;
                for (int pi = 0; pi < pc; pi++) {
                    long word = ft.table[rowOff + (pi >>> 6)];
                    boolean val = ((word >>> (pi & 63)) & 1L) != 0L;
                    int px = inst.getPortWorldX(pi);
                    int py = inst.getPortWorldY(pi);
                    int cellIdx = idx(inst.layer, px, py);
                    if (worldSignals[cellIdx] != val) {
                        visualChanged = true;
                        portChanged = true;
                    }
                    worldSignals[cellIdx] = val;
                    worldBlockStates[cellIdx] = val;
                    Port port = inst.def.ports.get(pi);
                    if (port.kind == Port.Kind.OUT) {
                        boolean last = rt != null ? rt.getLastOut(pi) : false;
                        if (val != last) {
                            if (rt != null) rt.setLastOut(pi, val);
                            Side s = inst.getPortWorldSide(pi);
                            int tx = px + s.dx;
                            int ty = py + s.dy;
                            if (tx >= 0 && ty >= 0 && tx < size && ty < size) {
                                int target = idx(inst.layer, tx, ty);
                                if (worldBlockTypes[target] != World.TYPE_CIRCUIT) {
                                    applyDeltaWorld(target, val ? +1 : -1);
                                }
                            }
                        }
                    }
                }
                if (portChanged) inst.fastSignalVersion++;
                continue;
            }
            CircuitRuntime rt = circuitRuntimes.get(inst.id);
            if (rt == null) continue;
            int pc = rt.getPinCount();
            for (int pi = 0; pi < pc; pi++) {
                boolean val = rt.getPinSignal(pi);
                int px = inst.getPortWorldX(pi);
                int py = inst.getPortWorldY(pi);
                int cellIdx = idx(inst.layer, px, py);
                if (worldSignals[cellIdx] != val) visualChanged = true;
                worldSignals[cellIdx] = val;
                worldBlockStates[cellIdx] = val;
                if (rt.pinIsOut[pi] && val != rt.getLastOut(pi)) {
                    rt.setLastOut(pi, val);
                    Side s = inst.getPortWorldSide(pi);
                    int tx = px + s.dx;
                    int ty = py + s.dy;
                    if (tx >= 0 && ty >= 0 && tx < size && ty < size) {
                        int target = idx(inst.layer, tx, ty);
                        if (worldBlockTypes[target] != World.TYPE_CIRCUIT) {
                            applyDeltaWorld(target, val ? +1 : -1);
                        }
                    }
                }
            }
        }
        return visualChanged;
    }

    public boolean[] getCircuitSignals(int instanceId) {
        if (nativeActive) return nativeCircuitSignals.get(instanceId);
        CircuitInstance inst = world.getCircuitById(instanceId);
        if (inst != null) {
            CircuitFastTable ft = fastTableFor(inst);
            if (ft != null) {
                int w = Math.max(1, inst.def.width);
                int h = Math.max(1, inst.def.height);
                int lc = Math.max(1, inst.def.getLayerCount());
                int len = w * h * lc;
                boolean[] arr = inst.fastPreviewSignals;
                if (arr == null || arr.length != len) {
                    arr = new boolean[len];
                    inst.fastPreviewSignals = arr;
                }
                for (int pi = 0, pc = ft.ports; pi < pc; pi++) {
                    Port p = inst.def.ports.get(pi);
                    int px = Math.max(0, Math.min(w - 1, p.x));
                    int py = Math.max(0, Math.min(h - 1, p.y));
                    int wx = inst.getPortWorldX(pi);
                    int wy = inst.getPortWorldY(pi);
                    arr[py * w + px] = worldSignals[idx(inst.layer, wx, wy)];
                }
                return arr;
            }
        }
        CircuitRuntime rt = circuitRuntimes.get(instanceId);
        return rt == null ? null : rt.signals;
    }

    public int getCircuitSignalVersion(int instanceId) {
        if (nativeActive) {
            Integer v = nativeCircuitVersions.get(instanceId);
            return v == null ? -1 : v;
        }
        CircuitInstance inst = world.getCircuitById(instanceId);
        if (inst != null && fastTableFor(inst) != null) {
            return inst.fastSignalVersion;
        }
        CircuitRuntime rt = circuitRuntimes.get(instanceId);
        return rt == null ? -1 : rt.getSignalVersion();
    }

    // ============================================================
    // Профилирование и статистика
    // ============================================================

    private void tickCore() {
        int every = tickSampleEvery;
        if (every < 1) every = 1;

        samplingThisTick = tickProfiling && (tickSampleCounter++ % every) == 0;

        long t0 = samplingThisTick ? System.nanoTime() : 0L;
        int dirtyBefore = dirtyCount;
        simulateTick();
        if (dirtyBefore == 0 && dirtyCount > 0) dirtyBefore = dirtyCount;
        if (tickProfiling) lastDirtyCount = dirtyBefore;

        if (samplingThisTick) {
            long dt = System.nanoTime() - t0;
            lastTickNanos = dt;

            int pos = tickHistoryPos;
            tickNanosHistory[pos] = dt;
            if (++pos >= TICK_HISTORY) pos = 0;
            tickHistoryPos = pos;
            if (tickHistoryCount < TICK_HISTORY) tickHistoryCount++;

            accumulateSample(dt);
        }
    }

    private void tickOnce() {
        tickCore();
        publishedTicks++;
        flushRenderDirty();
        if (onTickComplete != null) javafx.application.Platform.runLater(onTickComplete);
    }

    private void accumulateSample(long tickNs) {
        int window = avgWindow;
        if (window < 1) window = 1;

        aggTickSumNs   += tickNs;
        aggRebuildNs   += lastRebuildNanos;
        aggPhase1Ns    += lastPhase1Nanos;
        aggPhase2Ns    += lastPhase2Nanos;
        aggPropagateNs += lastPropagateNanos;

        if (aggSampleCount == 0) {
            aggMinTickNs = tickNs;
            aggMaxTickNs = tickNs;
        } else {
            if (tickNs < aggMinTickNs) aggMinTickNs = tickNs;
            if (tickNs > aggMaxTickNs) aggMaxTickNs = tickNs;
        }

        aggDirtySum   += lastDirtyCount;
        aggActiveSum  += activeCellsCount;
        aggChangesSum += lastPendingChangesCount;
        aggPropsSum   += lastPropagateCalls;

        if (lastRebuildCells > aggRebuildCellsMax) aggRebuildCellsMax = lastRebuildCells;

        aggSampleCount++;

        if (aggSampleCount >= window) {
            int n = aggSampleCount;
            snapAvgTickNs      = aggTickSumNs / n;
            snapMinTickNs      = aggMinTickNs;
            snapMaxTickNs      = aggMaxTickNs;
            snapAvgRebuildNs   = aggRebuildNs / n;
            snapAvgPhase1Ns    = aggPhase1Ns / n;
            snapAvgPhase2Ns    = aggPhase2Ns / n;
            snapAvgPropagateNs = aggPropagateNs / n;
            snapAvgDirty       = aggDirtySum / n;
            snapAvgActive      = aggActiveSum / n;
            snapAvgChanges     = aggChangesSum / n;
            snapAvgProps       = aggPropsSum / n;
            snapRebuildCellsMax = aggRebuildCellsMax;
            snapProgressDone   = n;
            snapProgressTotal  = window;

            aggTickSumNs = aggRebuildNs = aggPhase1Ns = aggPhase2Ns = 0;
            aggPropagateNs = 0;
            aggMinTickNs = aggMaxTickNs = 0;
            aggDirtySum = aggActiveSum = aggChangesSum = aggPropsSum = 0;
            aggRebuildCellsMax = 0;
            aggSampleCount = 0;
        }

        snapProgressDone  = aggSampleCount;
        snapProgressTotal = window;
    }

    public void setTickProfiling(boolean enabled) {
        if (enabled && nativeActive) switchToJavaBackend();
        this.tickProfiling = enabled;
        if (!enabled) {
            samplingThisTick = false;
            resetDebugAggregates();
        }
    }
    public void setTickSampleEvery(int every) { if (every < 1) every = 1; this.tickSampleEvery = every; }
    public void setAvgWindow(int window) { if (window < 1) window = 1; this.avgWindow = window; resetDebugAggregates(); }
    public int getTickSampleEvery() { return tickSampleEvery; }
    public int getAvgWindow()       { return avgWindow; }

    private void resetDebugAggregates() {
        tickHistoryCount = 0;
        tickHistoryPos = 0;
        lastTickNanos = 0L;
        lastRebuildNanos = lastPhase1Nanos = lastPhase2Nanos = 0L;
        lastPropagateNanos = 0L;
        lastRebuildCells = 0;
        lastPropagateCalls = 0;
        aggTickSumNs = aggRebuildNs = aggPhase1Ns = aggPhase2Ns = 0;
        aggPropagateNs = 0;
        aggMinTickNs = aggMaxTickNs = 0;
        aggDirtySum = aggActiveSum = aggChangesSum = aggPropsSum = 0;
        aggRebuildCellsMax = 0;
        aggSampleCount = 0;
        snapAvgTickNs = snapMinTickNs = snapMaxTickNs = 0;
        snapAvgRebuildNs = snapAvgPhase1Ns = snapAvgPhase2Ns = 0;
        snapAvgPropagateNs = 0;
        snapAvgDirty = snapAvgActive = snapAvgChanges = snapAvgProps = 0;
        snapRebuildCellsMax = 0;
        snapProgressDone = snapProgressTotal = 0;
        Arrays.fill(tickNanosHistory, 0L);
    }

    // ============================================================
    // Потоки
    // ============================================================

    private void updateIntervalFromSpeed() {
        if (unlimitedSpeed.get()) { intervalNanos = -1; return; }
        int s = currentSpeed.get();
        intervalNanos = (s <= 0) ? 0 : (1_000_000_000L / s);
    }

    private void signalConfigChange() {
        configDirty = true;
        Thread t = simThread;
        if (t != null) t.interrupt();
    }

    private void startSimThread() {
        synchronized (loopLock) {
            if (simThreadRunning) return;
            simThreadRunning = true;
            simThread = new Thread(() -> {
                long localTicks = 0;
                long nextTickNanos = System.nanoTime();
                while (simThreadRunning) {
                    if (configDirty) {
                        configDirty = false;
                        long iv = intervalNanos;
                        if (iv > 0) nextTickNanos = System.nanoTime() + iv;
                    }
                    boolean running = isRunning.get() && !isPaused.get();
                    long iv = intervalNanos;
                    if (!running || iv == 0) {
                        if (localTicks > 0) { publishedTicks += localTicks; localTicks = 0; }
                        flushRenderDirty();
                        try { Thread.sleep(1); } catch (InterruptedException e) {}
                        nextTickNanos = System.nanoTime();
                        continue;
                    }

                    if (iv < 0) {
                        // Тесный unlimited-цикл: без volatile-записей и обёрток на каждом тике
                        if (!tickProfiling && onTickComplete == null) {
                            for (int chunk = 0; chunk < 32; chunk++) {
                                // Правки/скрипты/флаги проверяем раз в 32 тика, а не каждый тик
                                if (activeCellsDirty) {
                                    rebuild();
                                } else if (pendingEditCount != 0) {
                                    drainPendingEdits();
                                    if (activeCellsDirty) rebuild();
                                }
                                boolean notify = !tickListeners.isEmpty();
                                for (int b = 0; b < 32; b++) {
                                    simulateTickFastCore();
                                    if (notify) fireTickListeners();
                                    localTicks++;
                                }
                            }
                        } else {
                            for (int b = 0; b < 256 && simThreadRunning; b++) {
                                tickCore();
                                localTicks++;
                                if (onTickComplete != null) {
                                    javafx.application.Platform.runLater(onTickComplete);
                                }
                            }
                        }
                        if (localTicks > 0) {
                            publishedTicks += localTicks;
                            localTicks = 0;
                        }
                        flushRenderDirty();
                        continue;
                    }

                    long now = System.nanoTime();
                    long waitNanos = nextTickNanos - now;
                    if (waitNanos > 2_000_000L) {
                        long sleepMs = (waitNanos - 1_000_000L) / 1_000_000L;
                        if (sleepMs > 0) {
                            try { Thread.sleep(sleepMs); } catch (InterruptedException e) {}
                        }
                    } else if (waitNanos > 100_000L) {
                        Thread.yield();
                    }
                    now = System.nanoTime();
                    if (now < nextTickNanos) continue;
                    tickOnce();
                    iv = intervalNanos;
                    if (iv <= 0) { nextTickNanos = System.nanoTime(); continue; }
                    nextTickNanos += iv;
                    long lateBy = System.nanoTime() - nextTickNanos;
                    if (lateBy > iv * 2) nextTickNanos = System.nanoTime() + iv;
                }
                if (localTicks > 0) publishedTicks += localTicks;
                flushRenderDirty();
            }, "sim-thread");
            simThread.setDaemon(true);
            simThread.setPriority(Thread.MAX_PRIORITY);
            simThread.start();
        }
    }

    private void startTpsCounter() {
        if (tpsThreadRunning) return;
        tpsThreadRunning = true;
        lastTpsUpdateNanos = System.nanoTime();
        tpsThread = new Thread(() -> {
            long lastTotal = publishedTicks;
            while (tpsThreadRunning) {
                long iv = intervalNanos;
                long windowNanos;
                if (iv <= 0) {
                    windowNanos = 200_000_000L;
                } else {
                    windowNanos = iv * 5;
                    if (windowNanos < 200_000_000L) windowNanos = 200_000_000L;
                    if (windowNanos > 2_000_000_000L) windowNanos = 2_000_000_000L;
                }
                try { Thread.sleep(windowNanos / 1_000_000L); } catch (InterruptedException e) { break; }
                long now = System.nanoTime();
                double elapsedSec = (now - lastTpsUpdateNanos) / 1_000_000_000.0;
                lastTpsUpdateNanos = now;
                if (elapsedSec <= 0.001) continue;
                long total = publishedTicks;
                long ticks = total - lastTotal;
                lastTotal = total;
                double instantaneous = ticks / elapsedSec;
                if (!isRunning.get() || isPaused.get() || intervalNanos == 0) {
                    tpsSmoothed = 0;
                    actualTps = 0;
                } else {
                    if (tpsSmoothed == 0) tpsSmoothed = instantaneous;
                    else tpsSmoothed = tpsSmoothed * 0.7 + instantaneous * 0.3;
                    actualTps = (int) Math.min(Integer.MAX_VALUE, Math.round(tpsSmoothed));
                }
            }
        }, "tps-counter");
        tpsThread.setDaemon(true);
        tpsThread.start();
    }

    private void stopTpsCounter() {
        tpsThreadRunning = false;
        if (tpsThread != null) { tpsThread.interrupt(); tpsThread = null; }
        actualTps = 0;
        tpsSmoothed = 0;
    }

    // ============================================================
    // Геттеры (совместимость с debug-панелью)
    // ============================================================

    public int getActualTps() {
        long h = nativeHandle;
        if (nativeActive && h != 0L) return NativeCore.getActualTps(h);
        return actualTps;
    }
    public int getDirtyCount()          { return lastDirtyCount; }
    public int getActiveCellsCount()    {
        long h = nativeHandle;
        if (nativeActive && h != 0L) return NativeCore.getActiveCells(h);
        return activeCellsCount;
    }
    public int getPendingChangesCount() { return lastPendingChangesCount; }
    public int getLastPropagateCalls()  { return lastPropagateCalls; }
    public int getLastRebuildCells()    { return lastRebuildCells; }
    public double getLastTickNs() { return lastTickNanos; }
    public double getRebuildNs()  { return lastRebuildNanos; }
    public double getPhase1Ns()   { return lastPhase1Nanos; }
    public double getPhase2Ns()   { return lastPhase2Nanos; }
    public double getPropagateNs(){ return lastPropagateNanos; }
    public double getSnapAvgTickNs()       { return snapAvgTickNs; }
    public double getSnapMinTickNs()       { return snapMinTickNs; }
    public double getSnapMaxTickNs()       { return snapMaxTickNs; }
    public double getSnapAvgRebuildNs()    { return snapAvgRebuildNs; }
    public double getSnapAvgPhase1Ns()     { return snapAvgPhase1Ns; }
    public double getSnapAvgPhase2Ns()     { return snapAvgPhase2Ns; }
    public double getSnapAvgPropagateNs()  { return snapAvgPropagateNs; }
    public int getSnapAvgDirty()           { return snapAvgDirty; }
    public int getSnapAvgActive()          { return snapAvgActive; }
    public int getSnapAvgChanges()         { return snapAvgChanges; }
    public int getSnapAvgProps()           { return snapAvgProps; }
    public int getSnapRebuildCellsMax()    { return snapRebuildCellsMax; }
    public int getSnapProgressDone()       { return snapProgressDone; }
    public int getSnapProgressTotal()      { return snapProgressTotal; }
    public void forceStop() {
        stop();
        if (nativeActive) {
            long h = nativeHandle;
            stopNativeSyncThread();
            nativeHandle = 0L;
            nativeActive = false;
            if (h != 0L) {
                try { NativeCore.destroy(h); } catch (Throwable ignored) {}
            }
            nativeCircuitSignals.clear();
            nativeCircuitVersions.clear();
            nativeCircuitIds = new int[0];
        }
        stopTpsCounter();
    }
    public boolean isPaused() { return isPaused.get(); }
    public boolean isRunning() { return isRunning.get() && !isPaused.get(); }
    public int getSpeed() { return currentSpeed.get(); }
}
