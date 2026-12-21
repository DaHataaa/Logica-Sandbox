package com.app.circuit;

import com.app.core.World;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * Компилятор интегральных схем: комбинационные (и циклы, замаскированные логикой)
 * сворачиваются в таблицу истинности, схемы с настоящей обратной связью получают
 * путевой план для цепочек arrow -> arrow. Таблица и план хранятся только в памяти.
 */
public final class CircuitCompiler {
    public static final class Result {
        public final CircuitFastTable table;
        public final CircuitPathTable path;
        public final String error;

        private Result(CircuitFastTable table, CircuitPathTable path, String error) {
            this.table = table;
            this.path = path;
            this.error = error;
        }

        public boolean ok() {
            return table != null || path != null;
        }

        /** true — схема с циклом скомпилирована в путь стрелок, а не в таблицу истинности. */
        public boolean pathMode() {
            return table == null && path != null;
        }
    }

    private static final int[] DX = {0, 1, 0, -1};
    private static final int[] DY = {-1, 0, 1, 0};

    /**
     * Ограничение на попытку доказать комбинационность цикла таблицей истинности:
     * слишком большая таблица не строится — циклическая схема сразу получает PATH-план.
     */
    private static final long CYCLIC_TABLE_MAX_LONGS = 8L * 1024L * 1024L;

    private CircuitCompiler() {
    }

    public static Result compile(CircuitDefinition def) {
        if (def == null) return error("No circuit");
        int w = Math.max(1, def.width);
        int h = Math.max(1, def.height);
        int layers = Math.max(1, def.getLayerCount());
        int layerSize = w * h;
        int n = layerSize * layers;
        int[] types = new int[n];
        int[] dirs = new int[n];
        boolean[] initSignal = new boolean[n];

        for (int l = 0; l < layers; l++) {
            String[][] lb = def.getLayerBlocks(l);
            int base = l * layerSize;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    String raw = (lb != null && y < lb.length && lb[y] != null && x < lb[y].length)
                            ? lb[y][x] : "0";
                    int code = CircuitRuntime.packCellToken(raw);
                    int idx = base + y * w + x;
                    types[idx] = code & 15;
                    dirs[idx] = (code >> 4) & 3;
                    initSignal[idx] = (code & 256) != 0;
                }
            }
        }

        int portCount = def.ports == null ? 0 : def.ports.size();
        if (portCount == 0) return error("No ports");
        int[] pinCell = new int[portCount];
        boolean[] pinOut = new boolean[portCount];
        int[] inPortIndex = new int[portCount];
        int inCount = 0;
        for (int i = 0; i < portCount; i++) {
            Port p = def.ports.get(i);
            if (p == null) return error("Invalid port");
            int px = Math.max(0, Math.min(w - 1, p.x));
            int py = Math.max(0, Math.min(h - 1, p.y));
            pinCell[i] = py * w + px;
            pinOut[i] = p.kind == Port.Kind.OUT;
            if (!pinOut[i]) inPortIndex[i] = inCount++;
        }
        if (inCount >= 31) {
            return error("Too many inputs (2^" + inCount + ")");
        }

        // Граф зависимостей: deps[target] = клетки-источники, влияющие на ns target (с кратностью).
        @SuppressWarnings("unchecked")
        ArrayList<Integer>[] deps = new ArrayList[n];
        @SuppressWarnings("unchecked")
        ArrayList<Integer>[] extDeps = new ArrayList[n];
        for (int i = 0; i < n; i++) {
            deps[i] = new ArrayList<>();
            extDeps[i] = new ArrayList<>();
        }

        // Внешние входы (порты IN на слое 0).
        for (int pi = 0; pi < portCount; pi++) {
            if (pinOut[pi]) continue;
            int inp = inPortIndex[pi];
            int idx = pinCell[pi];
            extDeps[idx].add(inp);
            if (types[idx] == World.TYPE_GETTER) {
                int local = idx % layerSize;
                int x = local % w;
                int y = local / w;
                int d = dirs[idx];
                int nx = x + DX[d];
                int ny = y + DY[d];
                if (nx >= 0 && nx < w && ny >= 0 && ny < h) {
                    extDeps[ny * w + nx].add(inp);
                }
            }
        }

        // Внутренние связи сигналов.
        for (int l = 0; l < layers; l++) {
            int base = l * layerSize;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int s = base + y * w + x;
                    int t = types[s];
                    if (t == World.TYPE_EMPTY) continue;
                    int dir = dirs[s];
                    if (t == World.TYPE_ARROW || t == World.TYPE_AND || t == World.TYPE_OR
                            || t == World.TYPE_XOR || t == World.TYPE_NOT) {
                        int nx = x + DX[dir];
                        int ny = y + DY[dir];
                        if (nx >= 0 && nx < w && ny >= 0 && ny < h) {
                            deps[base + ny * w + nx].add(s);
                        }
                    } else if (t == World.TYPE_BRIDGE) {
                        int nx = x + DX[dir] * 2;
                        int ny = y + DY[dir] * 2;
                        if (nx >= 0 && nx < w && ny >= 0 && ny < h) {
                            deps[base + ny * w + nx].add(s);
                        }
                    } else if (t == World.TYPE_POWER) {
                        if (y > 0 && types[base + (y - 1) * w + x] != World.TYPE_EMPTY)
                            deps[base + (y - 1) * w + x].add(s);
                        if (y + 1 < h && types[base + (y + 1) * w + x] != World.TYPE_EMPTY)
                            deps[base + (y + 1) * w + x].add(s);
                        if (x > 0 && types[base + y * w + (x - 1)] != World.TYPE_EMPTY)
                            deps[base + y * w + (x - 1)].add(s);
                        if (x + 1 < w && types[base + y * w + (x + 1)] != World.TYPE_EMPTY)
                            deps[base + y * w + (x + 1)].add(s);
                    }

                    // Любой сигнал подхватывается соседними getter'ами (как в CircuitRuntime.propagateChange).
                    if (y > 0) {
                        int g = base + (y - 1) * w + x;
                        if (types[g] == World.TYPE_GETTER && dirs[g] == 0) {
                            deps[g].add(s);
                            if (y - 2 >= 0) deps[base + (y - 2) * w + x].add(s);
                        }
                    }
                    if (x + 1 < w) {
                        int g = base + y * w + (x + 1);
                        if (types[g] == World.TYPE_GETTER && dirs[g] == 1) {
                            deps[g].add(s);
                            if (x + 2 < w) deps[base + y * w + (x + 2)].add(s);
                        }
                    }
                    if (y + 1 < h) {
                        int g = base + (y + 1) * w + x;
                        if (types[g] == World.TYPE_GETTER && dirs[g] == 2) {
                            deps[g].add(s);
                            if (y + 2 < h) deps[base + (y + 2) * w + x].add(s);
                        }
                    }
                    if (x > 0) {
                        int g = base + y * w + (x - 1);
                        if (types[g] == World.TYPE_GETTER && dirs[g] == 3) {
                            deps[g].add(s);
                            if (x - 2 >= 0) deps[base + y * w + (x - 2)].add(s);
                        }
                    }
                }
            }
        }

        // Power всегда 1 и не зависит от входов.
        for (int i = 0; i < n; i++) {
            if (types[i] == World.TYPE_POWER) {
                deps[i].clear();
                extDeps[i].clear();
            }
        }

        // Peg на разных слоях в одной точке: состояние = OR входов всех aligned-пегов.
        boolean hasPegs = false;
        for (int i = 0; i < layerSize; i++) {
            int count = 0;
            for (int l = 0; l < layers; l++) {
                if (types[l * layerSize + i] == World.TYPE_PEG) count++;
            }
            if (count <= 1) continue;
            hasPegs = true;
            ArrayList<Integer> unionDeps = new ArrayList<>();
            ArrayList<Integer> unionExt = new ArrayList<>();
            for (int l = 0; l < layers; l++) {
                int c = l * layerSize + i;
                if (types[c] == World.TYPE_PEG) {
                    unionDeps.addAll(deps[c]);
                    unionExt.addAll(extDeps[c]);
                }
            }
            for (int l = 0; l < layers; l++) {
                int c = l * layerSize + i;
                if (types[c] == World.TYPE_PEG) {
                    deps[c] = new ArrayList<>(unionDeps);
                    extDeps[c] = new ArrayList<>(unionExt);
                }
            }
        }

        // Топологическая сортировка. Цикл сам по себе не приговор:
        // схема может быть логически комбинационной, если петля замаскирована
        // (например AND с нулём на входе). Такие схемы проверим итерационно.
        int nonEmpty = 0;
        for (int i = 0; i < n; i++) if (types[i] != World.TYPE_EMPTY) nonEmpty++;
        int[] indeg = new int[n];
        @SuppressWarnings("unchecked")
        ArrayList<Integer>[] outs = new ArrayList[n];
        for (int i = 0; i < n; i++) outs[i] = new ArrayList<>();
        for (int c = 0; c < n; c++) {
            if (types[c] == World.TYPE_EMPTY) continue;
            for (int s : deps[c]) {
                if (types[s] == World.TYPE_EMPTY || s == c) continue;
                outs[s].add(c);
                indeg[c]++;
            }
        }
        int[] topo = new int[nonEmpty];
        int topoCount = 0;
        int[] queue = new int[nonEmpty];
        int qHead = 0, qTail = 0;
        for (int i = 0; i < n; i++) {
            if (types[i] != World.TYPE_EMPTY && indeg[i] == 0) queue[qTail++] = i;
        }
        while (qHead < qTail) {
            int u = queue[qHead++];
            topo[topoCount++] = u;
            for (int v : outs[u]) {
                if (--indeg[v] == 0) queue[qTail++] = v;
            }
        }
        boolean cyclic = topoCount != nonEmpty;

        int rows = 1 << inCount;
        int portWords = (portCount + 63) / 64;
        long totalLongs = (long) rows * (long) portWords;

        // Для схемы с циклом сразу строим план путей: он дешёвый (O(клеток)) и нужен,
        // чтобы не пытаться строить огромную таблицу истинности там, где всё равно будет PATH-режим.
        CircuitPathTable pathPlan = cyclic ? buildPathTable(def, types, dirs, layers, layerSize, w, h) : null;
        // Итерации сходимости: хватает на цепочки обратной связи до ~4096 клеток,
        // но не даёт квадратичного времени на больших нестабильных циклах.
        int maxIter = Math.max(1024, Math.min(4096, Math.max(1, nonEmpty) * 8));
        if (cyclic && pathPlan != null && totalLongs > CYCLIC_TABLE_MAX_LONGS) {
            // Цикл с огромной таблицей истинности (например, память): сразу PATH-план,
            // не пытаясь выделять сотни мегабайт и перебирать все входные наборы.
            return new Result(null, pathPlan, null);
        }
        if (totalLongs > Integer.MAX_VALUE - 8) {
            if (pathPlan != null) return new Result(null, pathPlan, null);
            return error("Truth table is too large");
        }
        long[] table;
        try {
            table = new long[(int) totalLongs];
        } catch (OutOfMemoryError oom) {
            if (pathPlan != null) return new Result(null, pathPlan, null);
            return error("Not enough memory for truth table");
        }

        long[] sig = new long[n];
        long[] inBits = new long[inCount];
        long[] scratch = cyclic ? new long[n] : null;
        long[] firstFixed = cyclic ? new long[n] : null;
        try {
            for (int baseRow = 0; baseRow < rows; baseRow += 64) {
                int chunk = Math.min(64, rows - baseRow);
                long valid = chunk == 64 ? -1L : ((1L << chunk) - 1L);
                for (int j = 0; j < inCount; j++) {
                    long bits = 0L;
                    for (int r = 0; r < chunk; r++) {
                        if ((((baseRow + r) >>> j) & 1) != 0) bits |= (1L << r);
                    }
                    inBits[j] = bits;
                }
                if (!cyclic) {
                    Arrays.fill(sig, 0L);
                    for (int ti = 0; ti < topoCount; ti++) {
                        int idx = topo[ti];
                        sig[idx] = evalCell(idx, types[idx], deps, extDeps, sig, inBits);
                    }
                } else {
                    // Первый запуск: начальное состояние из токенов схемы.
                    for (int i = 0; i < n; i++) {
                        if (types[i] == World.TYPE_EMPTY) sig[i] = 0L;
                        else if (types[i] == World.TYPE_POWER || initSignal[i]) sig[i] = -1L;
                        else sig[i] = 0L;
                    }
                    if (!iterateToFixedPoint(sig, scratch, valid, maxIter, n, types, deps, extDeps, inBits)) {
                        if (pathPlan != null) return new Result(null, pathPlan, null);
                        return error("Loop detected: oscillation");
                    }
                    System.arraycopy(sig, 0, firstFixed, 0, n);

                    // Второй запуск из противоположного состояния: проверяем,
                    // что петля не хранит состояние (как SR-защёлка).
                    for (int i = 0; i < n; i++) {
                        if (types[i] == World.TYPE_EMPTY) sig[i] = 0L;
                        else if (types[i] == World.TYPE_POWER) sig[i] = -1L;
                        else sig[i] = initSignal[i] ? 0L : -1L;
                    }
                    if (!iterateToFixedPoint(sig, scratch, valid, maxIter, n, types, deps, extDeps, inBits)) {
                        if (pathPlan != null) return new Result(null, pathPlan, null);
                        return error("Loop detected: oscillation");
                    }
                    for (int i = 0; i < n; i++) {
                        if (types[i] == World.TYPE_EMPTY) continue;
                        if (((sig[i] ^ firstFixed[i]) & valid) != 0L) {
                            if (pathPlan != null) return new Result(null, pathPlan, null);
                            return error("Loop detected: stateful feedback");
                        }
                    }
                }
                for (int pi = 0; pi < portCount; pi++) {
                    long bits = sig[pinCell[pi]] & valid;
                    if (bits == 0L) continue;
                    int word = pi >>> 6;
                    long maskBit = 1L << (pi & 63);
                    while (bits != 0L) {
                        int r = Long.numberOfTrailingZeros(bits);
                        table[(baseRow + r) * portWords + word] |= maskBit;
                        bits &= bits - 1L;
                    }
                }
            }
        } catch (OutOfMemoryError oom) {
            if (pathPlan != null) return new Result(null, pathPlan, null);
            return error("Not enough memory for truth table");
        }
        return new Result(new CircuitFastTable(def, inCount, portCount, portWords, rows, table), null, null);
    }

    /**
     * Путевая предкомпиляция для схем с циклом: находим цепочки стрелок arrow -> arrow,
     * которые можно схлопнуть в один такт. Логические блоки (and/or/xor/not/peg/getter)
     * остаются как есть и считаются потактово, поэтому цикл/память не ломаются.
     */
    private static CircuitPathTable buildPathTable(CircuitDefinition def, int[] types, int[] dirs,
                                                   int layers, int layerSize, int w, int h) {
        int n = types.length;
        int[] out = new int[n];
        Arrays.fill(out, -1);
        for (int l = 0; l < layers; l++) {
            int base = l * layerSize;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = base + y * w + x;
                    int t = types[i];
                    int d = dirs[i];
                    int nx, ny;
                    if (t == World.TYPE_ARROW || t == World.TYPE_AND || t == World.TYPE_OR
                            || t == World.TYPE_XOR || t == World.TYPE_NOT) {
                        nx = x + DX[d];
                        ny = y + DY[d];
                    } else if (t == World.TYPE_BRIDGE) {
                        nx = x + DX[d] * 2;
                        ny = y + DY[d] * 2;
                    } else {
                        continue;
                    }
                    if (nx >= 0 && nx < w && ny >= 0 && ny < h) out[i] = base + ny * w + nx;
                }
            }
        }
        int[] arrowNext = new int[n];
        Arrays.fill(arrowNext, -1);
        int[] incoming = new int[n];
        int links = 0;
        for (int i = 0; i < n; i++) {
            if (types[i] == World.TYPE_ARROW && out[i] >= 0 && types[out[i]] == World.TYPE_ARROW) {
                arrowNext[i] = out[i];
                incoming[out[i]]++;
                links++;
            }
        }
        if (links == 0) return null;
        int chains = 0;
        int maxLen = 0;
        boolean[] visited = new boolean[n];
        for (int i = 0; i < n; i++) {
            if (arrowNext[i] < 0 || incoming[i] != 0 || visited[i]) continue;
            int len = 1;
            int cur = i;
            visited[cur] = true;
            while (arrowNext[cur] >= 0 && len < n) {
                cur = arrowNext[cur];
                if (visited[cur]) break;
                visited[cur] = true;
                len++;
            }
            if (len >= 2) {
                chains++;
                if (len > maxLen) maxLen = len;
            }
        }
        // Чистые кольца из стрелок (без входа извне) тоже считаем путями.
        for (int i = 0; i < n; i++) {
            if (arrowNext[i] < 0 || visited[i]) continue;
            int len = 1;
            int cur = i;
            visited[cur] = true;
            while (arrowNext[cur] >= 0 && len < n) {
                cur = arrowNext[cur];
                if (visited[cur]) break;
                visited[cur] = true;
                len++;
            }
            if (len >= 2) {
                chains++;
                if (len > maxLen) maxLen = len;
            }
        }
        return new CircuitPathTable(def, n, arrowNext, links, chains, Math.max(2, maxLen));
    }

    private static boolean iterateToFixedPoint(long[] cur, long[] nxt, long valid, int maxIter,
                                               int n, int[] types,
                                               ArrayList<Integer>[] deps, ArrayList<Integer>[] extDeps,
                                               long[] inBits) {
        for (int iter = 0; iter < maxIter; iter++) {
            for (int i = 0; i < n; i++) {
                int t = types[i];
                if (t == World.TYPE_EMPTY) {
                    nxt[i] = 0L;
                } else {
                    nxt[i] = evalCell(i, t, deps, extDeps, cur, inBits);
                }
            }
            boolean same = true;
            for (int i = 0; i < n; i++) {
                if (types[i] == World.TYPE_EMPTY) continue;
                if (((cur[i] ^ nxt[i]) & valid) != 0L) {
                    same = false;
                    break;
                }
            }
            System.arraycopy(nxt, 0, cur, 0, n);
            if (same) return true;
        }
        return false;
    }

    private static long evalCell(int idx, int type,
                                 ArrayList<Integer>[] deps, ArrayList<Integer>[] extDeps,
                                 long[] sig, long[] inBits) {
        if (type == World.TYPE_EMPTY) return 0L;
        if (type == World.TYPE_POWER) return -1L;
        ArrayList<Integer> ds = deps[idx];
        ArrayList<Integer> es = extDeps[idx];
        switch (type) {
            case World.TYPE_NOT: {
                long any = 0L;
                for (int k = 0, sz = ds.size(); k < sz; k++) any |= sig[ds.get(k)];
                for (int k = 0, sz = es.size(); k < sz; k++) any |= inBits[es.get(k)];
                return ~any;
            }
            case World.TYPE_XOR: {
                long x = 0L;
                for (int k = 0, sz = ds.size(); k < sz; k++) x ^= sig[ds.get(k)];
                for (int k = 0, sz = es.size(); k < sz; k++) x ^= inBits[es.get(k)];
                return x;
            }
            case World.TYPE_AND: {
                long ge1 = 0L, ge2 = 0L;
                for (int k = 0, sz = ds.size(); k < sz; k++) {
                    long v = sig[ds.get(k)];
                    ge2 |= ge1 & v;
                    ge1 |= v;
                }
                for (int k = 0, sz = es.size(); k < sz; k++) {
                    long v = inBits[es.get(k)];
                    ge2 |= ge1 & v;
                    ge1 |= v;
                }
                return ge2;
            }
            default: {
                long any = 0L;
                for (int k = 0, sz = ds.size(); k < sz; k++) any |= sig[ds.get(k)];
                for (int k = 0, sz = es.size(); k < sz; k++) any |= inBits[es.get(k)];
                return any;
            }
        }
    }

    private static Result error(String msg) {
        return new Result(null, null, msg);
    }
}
