package com.app.circuit;

import com.app.core.World;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Встроенная мини-симуляция одного экземпляра схемы.
 * Поддерживает несколько внутренних слоёв и повторяет правила SimulationEngine:
 * стрелки/вентили/power/getter работают в своём слое, bridge прыгает на 2 клетки своего слоя,
 * peg связывает одинаковые координаты по всем слоям.
 * Порты (пины) всегда находятся на главном слое 0.
 */
public class CircuitRuntime {
    public final CircuitDefinition def;
    public final int layers;
    public final int w;
    public final int h;
    public final int layerSize;
    public final int n;

    private final int[] types;
    private final int[] dirs;
    private final int[] ns;
    private final int[] outNeighbor;
    private final int[] bridgeNeighbor;
    public final boolean[] signals;
    private final boolean[] states;
    private boolean hasPegs = false;

    private int[] dirty;
    private int[] nextDirty;
    private final int[] pending;
    private boolean[] inDirty;
    private boolean[] inNextDirty;
    private int dirtyCount = 0;
    private int nextDirtyCount = 0;
    private volatile int signalVersion = 0;

    // Путевой fast-режим для схем с циклом: цепочки arrow->arrow проходят за один такт.
    private CircuitPathTable pathPlan;
    private boolean pathFast = false;
    private int fastSteps = 0;
    // Итеративная очередь стрелок пути (без рекурсии — длинные цепочки не переполняют стек).
    private int[] fastQueue;
    private boolean[] inFastQueue;
    private int fastHead = 0, fastTail = 0;
    private boolean fastDraining = false;

    public final int[] pinCell;
    public final boolean[] pinIsOut;
    private final boolean[] extState;
    public final boolean[] lastOut;

    private static final int[] DX = {0, 1, 0, -1};
    private static final int[] DY = {-1, 0, 1, 0};

    public CircuitRuntime(CircuitDefinition def, double ignoredThreshold) {
        this(def);
    }

    public CircuitRuntime(CircuitDefinition def) {
        this.def = def;
        this.layers = Math.max(1, def.getLayerCount());
        this.w = Math.max(1, def.width);
        this.h = Math.max(1, def.height);
        this.layerSize = w * h;
        this.n = layerSize * layers;

        this.types = new int[n];
        this.dirs = new int[n];
        this.ns = new int[n];
        this.outNeighbor = new int[n];
        this.bridgeNeighbor = new int[n];
        this.signals = new boolean[n];
        this.states = new boolean[n];
        Arrays.fill(outNeighbor, -1);
        Arrays.fill(bridgeNeighbor, -1);

        for (int l = 0; l < layers; l++) {
            String[][] lb = def.getLayerBlocks(l);
            int base = l * layerSize;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    String b = (lb != null && y < lb.length && lb[y] != null && x < lb[y].length)
                            ? lb[y][x] : "0";
                    parseCell(base + y * w + x, b);
                }
            }
        }

        for (int i = 0; i < n; i++) {
            int type = types[i];
            if (type == World.TYPE_EMPTY) continue;
            if (type == World.TYPE_PEG) hasPegs = true;
            int dir = dirs[i];
            int local = i % layerSize;
            int layer = i / layerSize;
            int base = layer * layerSize;
            int x = local % w;
            int y = local / w;
            if (type == World.TYPE_ARROW || type == World.TYPE_AND || type == World.TYPE_OR
                    || type == World.TYPE_XOR || type == World.TYPE_NOT) {
                int nx = x + DX[dir];
                int ny = y + DY[dir];
                if (nx >= 0 && nx < w && ny >= 0 && ny < h) outNeighbor[i] = base + ny * w + nx;
            } else if (type == World.TYPE_BRIDGE) {
                int nx = x + DX[dir] * 2;
                int ny = y + DY[dir] * 2;
                if (nx >= 0 && nx < w && ny >= 0 && ny < h) bridgeNeighbor[i] = base + ny * w + nx;
            }
        }

        this.dirty = new int[n];
        this.nextDirty = new int[n];
        this.pending = new int[n];
        this.inDirty = new boolean[n];
        this.inNextDirty = new boolean[n];
        this.fastQueue = new int[n];
        this.inFastQueue = new boolean[n];

        // Начальные вклады от блоков, которые уже включены в снимке (power, text с состоянием t).
        for (int i = 0; i < n; i++) {
            if (signals[i]) {
                contributeForward(i, +1);
                contributeGetters(i, +1);
            }
        }
        for (int i = 0; i < n; i++) {
            inDirty[i] = true;
            dirty[dirtyCount++] = i;
        }

        int pc = def.ports == null ? 0 : def.ports.size();
        pinCell = new int[pc];
        pinIsOut = new boolean[pc];
        extState = new boolean[pc];
        lastOut = new boolean[pc];
        for (int i = 0; i < pc; i++) {
            Port p = def.ports.get(i);
            int px = Math.max(0, Math.min(w - 1, p.x));
            int py = Math.max(0, Math.min(h - 1, p.y));
            pinCell[i] = py * w + px; // главный слой (0)
            pinIsOut[i] = p.kind == Port.Kind.OUT;
        }
    }

    /** Упаковка токена клетки для нативного ядра: type | (dir << 4) | (signal << 8). */
    public static int packCellToken(String raw) {
        if (raw == null || raw.equals("0")) return World.TYPE_EMPTY;
        String blockType = raw;
        int pipe = blockType.indexOf('|');
        if (pipe >= 0) blockType = blockType.substring(0, pipe);
        if (blockType.isEmpty()) return World.TYPE_EMPTY;
        int type = World.TYPE_EMPTY;
        int dir = 0;
        boolean signal = false;
        if (blockType.equals("power")) {
            type = World.TYPE_POWER;
            signal = true;
        } else if (blockType.equals("peg")) {
            type = World.TYPE_PEG;
        } else {
            int us = blockType.indexOf('_');
            if (us > 0) {
                String name = blockType.substring(0, us);
                char st = (us + 1 < blockType.length()) ? blockType.charAt(us + 1) : 'f';
                char dch = (us + 2 < blockType.length()) ? blockType.charAt(us + 2) : 'u';
                switch (name) {
                    case "arrow" -> type = World.TYPE_ARROW;
                    case "and" -> type = World.TYPE_AND;
                    case "or" -> type = World.TYPE_OR;
                    case "xor" -> type = World.TYPE_XOR;
                    case "not" -> type = World.TYPE_NOT;
                    case "bridge" -> type = World.TYPE_BRIDGE;
                    case "power" -> type = World.TYPE_POWER;
                    case "getter" -> type = World.TYPE_GETTER;
                    case "peg" -> type = World.TYPE_PEG;
                    case "text" -> type = World.TYPE_TEXT;
                    default -> type = World.TYPE_EMPTY;
                }
                dir = switch (dch) {
                    case 'r' -> 1;
                    case 'd' -> 2;
                    case 'l' -> 3;
                    default -> 0;
                };
                signal = (type == World.TYPE_POWER) || st == 't';
            }
        }
        if (type == World.TYPE_EMPTY) return World.TYPE_EMPTY;
        return type | (dir << 4) | (signal ? 256 : 0);
    }

    private void parseCell(int idx, String raw) {
        if (raw == null || raw.equals("0")) return;
        String blockType = raw;
        int pipe = blockType.indexOf('|');
        if (pipe >= 0) blockType = blockType.substring(0, pipe);
        if (blockType.isEmpty()) return;

        int type = World.TYPE_EMPTY;
        int dir = 0;
        boolean signal = false;

        if (blockType.equals("power")) {
            type = World.TYPE_POWER;
            signal = true;
        } else if (blockType.equals("peg")) {
            type = World.TYPE_PEG;
        } else {
            int us = blockType.indexOf('_');
            if (us > 0) {
                String name = blockType.substring(0, us);
                char st = (us + 1 < blockType.length()) ? blockType.charAt(us + 1) : 'f';
                char dch = (us + 2 < blockType.length()) ? blockType.charAt(us + 2) : 'u';
                switch (name) {
                    case "arrow" -> type = World.TYPE_ARROW;
                    case "and" -> type = World.TYPE_AND;
                    case "or" -> type = World.TYPE_OR;
                    case "xor" -> type = World.TYPE_XOR;
                    case "not" -> type = World.TYPE_NOT;
                    case "bridge" -> type = World.TYPE_BRIDGE;
                    case "power" -> type = World.TYPE_POWER;
                    case "getter" -> type = World.TYPE_GETTER;
                    case "peg" -> type = World.TYPE_PEG;
                    case "text" -> type = World.TYPE_TEXT;
                    default -> type = World.TYPE_EMPTY;
                }
                dir = switch (dch) {
                    case 'r' -> 1;
                    case 'd' -> 2;
                    case 'l' -> 3;
                    default -> 0;
                };
                signal = (type == World.TYPE_POWER) || st == 't';
            }
        }
        if (type == World.TYPE_EMPTY) return;
        types[idx] = type;
        dirs[idx] = dir;
        states[idx] = signal;
        signals[idx] = signal;
    }

    public int getPinCount() {
        return pinCell.length;
    }

    /** Версия состояния сигналов: увеличивается при любом переключении клеток. */
    public int getSignalVersion() {
        return signalVersion;
    }

    public boolean getPinSignal(int portIdx) {
        return signals[pinCell[portIdx]];
    }

    public boolean getLastOut(int portIdx) {
        return lastOut[portIdx];
    }

    public void setLastOut(int portIdx, boolean v) {
        lastOut[portIdx] = v;
    }

    private void markDirtyNow(int idx) {
        if (!inDirty[idx]) {
            inDirty[idx] = true;
            dirty[dirtyCount++] = idx;
        }
    }

    /**
     * Подаёт внешний уровень на входной пин (0/1). Для getter-пина сигнал дополнительно
     * передаётся в клетку перед ним (как будто изменился источник позади getter'а).
     */
    public void feedExternalInput(int portIdx, boolean on) {
        if (extState[portIdx] == on) return;
        extState[portIdx] = on;
        int delta = on ? 1 : -1;
        int idx = pinCell[portIdx];
        ns[idx] += delta;
        markDirtyNow(idx);

        if (types[idx] == World.TYPE_GETTER) {
            int x = idx % w;
            int y = idx / w;
            int d = dirs[idx];
            int nx = x + DX[d];
            int ny = y + DY[d];
            if (nx >= 0 && nx < w && ny >= 0 && ny < h) {
                int beyond = ny * w + nx;
                ns[beyond] += delta;
                markDirtyNow(beyond);
            }
        }
    }

    /** Включить/выключить путевой режим (план из CircuitCompiler для схемы с циклом). */
    public void setFastPath(CircuitPathTable plan) {
        if (this.pathPlan == plan) return;
        this.pathPlan = plan;
        this.pathFast = plan != null;
    }

    public boolean isPathFast() {
        return pathFast;
    }

    public void tick() {
        if (dirtyCount == 0) return;

        fastSteps = 0;
        int pc = 0;
        for (int i = 0; i < dirtyCount; i++) {
            int id = dirty[i];
            inDirty[id] = false;
            boolean newState = computeNextState(id);
            if (newState != signals[id]) pending[pc++] = id;
        }
        dirtyCount = 0;
        if (pc > 0) signalVersion++;

        for (int i = 0; i < pc; i++) {
            int id = pending[i];
            boolean newState;
            if (pathFast && types[id] == World.TYPE_ARROW && pathPlan != null && pathPlan.isFastArrow(id)) {
                // Стрелка пути могла переключиться раньше в этом же такте при схлопывании цепочки.
                newState = computeNextState(id);
                if (newState == signals[id]) continue;
            } else {
                // Обычные блоки (и одиночные стрелки вне цепочек) переключаются синхронно:
                // решение принято в фазе 1, изменения ns в этой же фазе влияют только на следующий такт.
                newState = !signals[id];
            }
            signals[id] = newState;
            states[id] = newState;
            propagateChange(id, newState ? +1 : -1);
        }

        int[] tmp = dirty;
        dirty = nextDirty;
        nextDirty = tmp;
        boolean[] tmpF = inDirty;
        inDirty = inNextDirty;
        inNextDirty = tmpF;
        dirtyCount = nextDirtyCount;
        nextDirtyCount = 0;
    }

    private boolean computeNextState(int idx) {
        int type = types[idx];
        if (type == World.TYPE_EMPTY) return false;
        if (type == World.TYPE_POWER) return true;
        int value = ns[idx];
        switch (type) {
            case World.TYPE_AND: return value > 1;
            case World.TYPE_OR: return value >= 1;
            case World.TYPE_XOR: return (value & 1) == 1;
            case World.TYPE_NOT: return value == 0;
            case World.TYPE_PEG: {
                if (value >= 1) return true;
                if (!hasPegs) return false;
                int layer = idx / layerSize;
                int local = idx - layer * layerSize;
                for (int ol = 0; ol < layers; ol++) {
                    if (ol == layer) continue;
                    int otherIdx = ol * layerSize + local;
                    if (types[otherIdx] == World.TYPE_PEG && ns[otherIdx] >= 1) return true;
                }
                return false;
            }
            case World.TYPE_TEXT: return value >= 1;
            default: return value > 0;
        }
    }

    private void contributeForward(int id, int delta) {
        int type = types[id];
        if (type == World.TYPE_ARROW || type == World.TYPE_AND || type == World.TYPE_OR
                || type == World.TYPE_XOR || type == World.TYPE_NOT) {
            int target = outNeighbor[id];
            if (target != -1) ns[target] += delta;
        } else if (type == World.TYPE_BRIDGE) {
            int target = bridgeNeighbor[id];
            if (target != -1) ns[target] += delta;
        } else if (type == World.TYPE_POWER) {
            int local = id % layerSize;
            int base = id - local;
            int x = local % w;
            int y = local / w;
            if (y > 0 && types[base + (y - 1) * w + x] != World.TYPE_EMPTY) ns[base + (y - 1) * w + x] += delta;
            if (y + 1 < h && types[base + (y + 1) * w + x] != World.TYPE_EMPTY) ns[base + (y + 1) * w + x] += delta;
            if (x > 0 && types[base + y * w + (x - 1)] != World.TYPE_EMPTY) ns[base + y * w + (x - 1)] += delta;
            if (x + 1 < w && types[base + y * w + (x + 1)] != World.TYPE_EMPTY) ns[base + y * w + (x + 1)] += delta;
        }
    }

    private void contributeGetters(int id, int delta) {
        int local = id % layerSize;
        int base = id - local;
        int x = local % w;
        int y = local / w;
        if (y > 0) {
            int t = base + (y - 1) * w + x;
            if (types[t] == World.TYPE_GETTER && dirs[t] == 0) {
                ns[t] += delta;
                if (y - 2 >= 0) ns[base + (y - 2) * w + x] += delta;
            }
        }
        if (x + 1 < w) {
            int t = base + y * w + (x + 1);
            if (types[t] == World.TYPE_GETTER && dirs[t] == 1) {
                ns[t] += delta;
                if (x + 2 < w) ns[base + y * w + (x + 2)] += delta;
            }
        }
        if (y + 1 < h) {
            int t = base + (y + 1) * w + x;
            if (types[t] == World.TYPE_GETTER && dirs[t] == 2) {
                ns[t] += delta;
                if (y + 2 < h) ns[base + (y + 2) * w + x] += delta;
            }
        }
        if (x > 0) {
            int t = base + y * w + (x - 1);
            if (types[t] == World.TYPE_GETTER && dirs[t] == 3) {
                ns[t] += delta;
                if (x - 2 >= 0) ns[base + y * w + (x - 2)] += delta;
            }
        }
    }

    private void propagateChange(int id, int delta) {
        int type = types[id];
        if (type == World.TYPE_ARROW || type == World.TYPE_AND || type == World.TYPE_OR
                || type == World.TYPE_XOR || type == World.TYPE_NOT) {
            int target = outNeighbor[id];
            if (target != -1) applyDelta(target, delta);
        } else if (type == World.TYPE_BRIDGE) {
            int target = bridgeNeighbor[id];
            if (target != -1) applyDelta(target, delta);
        } else if (type == World.TYPE_POWER) {
            int local = id % layerSize;
            int base = id - local;
            int x = local % w;
            int y = local / w;
            if (y > 0 && types[base + (y - 1) * w + x] != World.TYPE_EMPTY) applyDelta(base + (y - 1) * w + x, delta);
            if (y + 1 < h && types[base + (y + 1) * w + x] != World.TYPE_EMPTY) applyDelta(base + (y + 1) * w + x, delta);
            if (x > 0 && types[base + y * w + (x - 1)] != World.TYPE_EMPTY) applyDelta(base + y * w + (x - 1), delta);
            if (x + 1 < w && types[base + y * w + (x + 1)] != World.TYPE_EMPTY) applyDelta(base + y * w + (x + 1), delta);
        }

        int local = id % layerSize;
        int base = id - local;
        int x = local % w;
        int y = local / w;
        if (y > 0) {
            int t = base + (y - 1) * w + x;
            if (types[t] == World.TYPE_GETTER && dirs[t] == 0) {
                applyDelta(t, delta);
                if (y - 2 >= 0) applyDelta(base + (y - 2) * w + x, delta);
            }
        }
        if (x + 1 < w) {
            int t = base + y * w + (x + 1);
            if (types[t] == World.TYPE_GETTER && dirs[t] == 1) {
                applyDelta(t, delta);
                if (x + 2 < w) applyDelta(base + y * w + (x + 2), delta);
            }
        }
        if (y + 1 < h) {
            int t = base + (y + 1) * w + x;
            if (types[t] == World.TYPE_GETTER && dirs[t] == 2) {
                applyDelta(t, delta);
                if (y + 2 < h) applyDelta(base + (y + 2) * w + x, delta);
            }
        }
        if (x > 0) {
            int t = base + y * w + (x - 1);
            if (types[t] == World.TYPE_GETTER && dirs[t] == 3) {
                applyDelta(t, delta);
                if (x - 2 >= 0) applyDelta(base + y * w + (x - 2), delta);
            }
        }
    }

    private void applyDelta(int targetIdx, int delta) {
        int oldNs = ns[targetIdx];
        int newNs = oldNs + delta;
        ns[targetIdx] = newNs;
        if (!inNextDirty[targetIdx]) {
            inNextDirty[targetIdx] = true;
            nextDirty[nextDirtyCount++] = targetIdx;
        }
        if (hasPegs && types[targetIdx] == World.TYPE_PEG) {
            boolean wasPos = oldNs >= 1;
            boolean isPos = newNs >= 1;
            if (wasPos != isPos) {
                int layer = targetIdx / layerSize;
                int local = targetIdx - layer * layerSize;
                for (int ol = 0; ol < layers; ol++) {
                    if (ol == layer) continue;
                    int otherIdx = ol * layerSize + local;
                    if (types[otherIdx] == World.TYPE_PEG && !inNextDirty[otherIdx]) {
                        inNextDirty[otherIdx] = true;
                        nextDirty[nextDirtyCount++] = otherIdx;
                    }
                }
            }
        }
        if (pathFast && pathPlan != null && types[targetIdx] == World.TYPE_ARROW
                && pathPlan.isFastArrow(targetIdx)) {
            resolveArrowFast(targetIdx);
        }
    }

    /**
     * Путевой режим: стрелка цепочки получает дельту и оценивается сразу в этом же такте;
     * если она переключилась — её сигнал идёт дальше по цепочке. Очередь итеративная,
     * поэтому длинные цепочки не переполняют стек. Одиночные стрелки вне цепочек
     * (isFastArrow == false) не ускоряются. Логические блоки ждут следующего такта.
     */
    private void resolveArrowFast(int arrowIdx) {
        if (n <= 0) return;
        if (!inFastQueue[arrowIdx]) {
            inFastQueue[arrowIdx] = true;
            fastQueue[fastTail % n] = arrowIdx;
            fastTail++;
        }
        if (fastDraining) return;
        fastDraining = true;
        try {
            int limit = n * 8 + 16;
            while (fastHead < fastTail) {
                int id = fastQueue[fastHead % n];
                fastHead++;
                inFastQueue[id] = false;
                if (++fastSteps > limit) {
                    // Защита от бесконечной гонки в одном такте: остальные стрелки
                    // уже отмечены в nextDirty и досчитаются на следующем такте.
                    while (fastHead < fastTail) {
                        int rest = fastQueue[fastHead % n];
                        fastHead++;
                        inFastQueue[rest] = false;
                    }
                    break;
                }
                boolean newState = computeNextState(id);
                if (newState == signals[id]) continue;
                signals[id] = newState;
                states[id] = newState;
                signalVersion++;
                propagateChange(id, newState ? +1 : -1);
            }
        } finally {
            fastHead = 0;
            fastTail = 0;
            fastDraining = false;
        }
    }
}
