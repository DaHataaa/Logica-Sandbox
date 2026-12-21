#include <jni.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <thread>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace {

constexpr uint8_t KIND_EMPTY = 0;
constexpr uint8_t KIND_WIRE  = 1; // arrow/or/bridge/getter/text: ns > 0
constexpr uint8_t KIND_NOT   = 2; // ns == 0
constexpr uint8_t KIND_AND   = 3; // ns > 1
constexpr uint8_t KIND_XOR   = 4; // (ns & 1) != 0
constexpr uint8_t KIND_PEG   = 5;
constexpr uint8_t KIND_POWER = 6;

// Биты одной клетки в uint16_t cellState:
//   0..2 — kind, 3..6 — ns (0..15), 7 — сигнал, 8/9 — dirty-биты текущего/следующего тика
constexpr uint16_t SIG_BIT = 0x0080;
constexpr int NS_SHIFT = 3;
constexpr uint16_t NS_MASK = 0x0078;
constexpr uint16_t KIND_MASK = 0x0007;
constexpr uint16_t DIRTY_A = 0x0100;
constexpr uint16_t DIRTY_B = 0x0200;
constexpr uint16_t SYNC_BIT = 0x0400;
constexpr uint16_t WANT_BIT = 0x0800;

// World.TYPE_* (должны совпадать с World.java)
constexpr int TYPE_EMPTY = 0;
constexpr int TYPE_ARROW = 1;
constexpr int TYPE_AND = 2;
constexpr int TYPE_OR = 3;
constexpr int TYPE_XOR = 4;
constexpr int TYPE_NOT = 5;
constexpr int TYPE_BRIDGE = 6;
constexpr int TYPE_POWER = 7;
constexpr int TYPE_GETTER = 8;
constexpr int TYPE_PEG = 9;
constexpr int TYPE_TEXT = 10;

constexpr int DX[4] = {0, 1, 0, -1};
constexpr int DY[4] = {-1, 0, 1, 0};

// Таблица: бит n = состояние при ns == n
constexpr uint32_t EVAL_MASK[7] = {
        0u,
        0xFFFFFFFEu, // WIRE
        1u,          // NOT
        0xFFFFFFFCu, // AND
        0xAAAAAAAAu, // XOR
        0u,          // PEG
        0xFFFFFFFFu  // POWER
};

inline uint8_t kindOf(int type) {
    switch (type) {
        case TYPE_ARROW:
        case TYPE_OR:
        case TYPE_BRIDGE:
        case TYPE_GETTER:
        case TYPE_TEXT:
            return KIND_WIRE;
        case TYPE_NOT:
            return KIND_NOT;
        case TYPE_AND:
            return KIND_AND;
        case TYPE_XOR:
            return KIND_XOR;
        case TYPE_PEG:
            return KIND_PEG;
        case TYPE_POWER:
            return KIND_POWER;
        default:
            return KIND_EMPTY;
    }
}

struct CircuitRT {
    int id = 0;
    int w = 1, h = 1, layers = 1, layerSize = 1, n = 1;
    std::vector<int32_t> types, dirs, ns, outNeighbor, bridgeNeighbor;
    std::vector<uint8_t> signals, states;
    std::vector<int32_t> dirty, nextDirty, pending;
    std::vector<uint8_t> inDirty, inNextDirty;
    int dirtyCount = 0, nextDirtyCount = 0;
    bool hasPegs = false;
    std::atomic<int> signalVersion{0};
    struct Port {
        int pinLocal = 0;
        int pinWorld = -1;
        int adjWorld = -1;
        uint8_t isOut = 0;
        uint8_t extState = 0;
        uint8_t lastOut = 0;
    };
    std::vector<Port> ports;

    bool fastActive = false;
    int fastInputs = 0;
    int fastWords = 0;
    uint64_t fastInputMask = 0;
    std::vector<uint64_t> fastTable;

    // Путевой fast-режим для схем с циклом: цепочки arrow->arrow проходят за такт.
    bool pathActive = false;
    std::vector<int32_t> arrowNext;
    // Стрелки, входящие в цепочку arrow->arrow (первая, средние, последняя); одиночные — 0.
    std::vector<uint8_t> fastArrow;
    int fastSteps = 0;
    // Итеративная очередь стрелок пути (без рекурсии — длинные цепочки не переполняют стек).
    std::vector<int32_t> fastQueue;
    std::vector<uint8_t> inFastQueue;
    int fastHead = 0, fastTail = 0;
    bool fastDraining = false;

    void setPath(int cells, const int64_t* plan) {
        if (cells <= 0 || !plan) {
            bool was = pathActive;
            pathActive = false;
            arrowNext.clear();
            fastArrow.clear();
            fastHead = fastTail = 0;
            if (was) signalVersion.fetch_add(1, std::memory_order_relaxed);
            return;
        }
        bool changed = !pathActive || (int) arrowNext.size() != cells;
        if ((int) arrowNext.size() != cells) arrowNext.resize(cells);
        for (int i = 0; i < cells; i++) {
            int32_t v = (int32_t) plan[i];
            if (!changed && arrowNext[i] != v) changed = true;
            arrowNext[i] = v;
        }
        if ((int) fastArrow.size() != cells) fastArrow.assign(cells, 0);
        else std::fill(fastArrow.begin(), fastArrow.end(), 0);
        for (int i = 0; i < cells; i++) {
            int32_t nx = arrowNext[i];
            if (nx >= 0 && nx < cells) {
                fastArrow[i] = 1;
                fastArrow[nx] = 1;
            }
        }
        pathActive = true;
        fastHead = fastTail = 0;
        if (changed) signalVersion.fetch_add(1, std::memory_order_relaxed);
    }

    void setFast(int inputs, int words, const int64_t* table) {
        if (inputs < 0 || words <= 0 || !table) {
            bool was = fastActive;
            fastActive = false;
            fastInputs = 0;
            fastWords = 0;
            fastInputMask = 0;
            if (was) signalVersion.fetch_add(1, std::memory_order_relaxed);
            fastTable.clear();
            return;
        }
        size_t rows = size_t(1) << (unsigned) inputs;
        size_t total = rows * (size_t) words;
        bool changed = !fastActive || fastInputs != inputs || fastWords != words || fastTable.size() != total ||
                       (total > 0 && std::memcmp(fastTable.data(), table, total * sizeof(int64_t)) != 0);
        if (changed) {
            fastTable.resize(total);
            if (total > 0) std::memcpy(fastTable.data(), table, total * sizeof(int64_t));
            fastActive = true;
            fastInputs = inputs;
            fastWords = words;
            fastInputMask = 0;
            signalVersion.fetch_add(1, std::memory_order_relaxed);
        }
    }

    void init(int id_, int w_, int h_, int layers_, const int32_t* codes,
              const int32_t* portData, int portCount) {
        id = id_;
        w = std::max(1, w_);
        h = std::max(1, h_);
        layers = std::max(1, layers_);
        layerSize = w * h;
        n = layerSize * layers;
        types.assign(n, TYPE_EMPTY);
        dirs.assign(n, 0);
        ns.assign(n, 0);
        outNeighbor.assign(n, -1);
        bridgeNeighbor.assign(n, -1);
        signals.assign(n, 0);
        states.assign(n, 0);
        hasPegs = false;
        for (int i = 0; i < n; i++) {
            int code = codes ? codes[i] : 0;
            int t = code & 15;
            int d = (code >> 4) & 3;
            uint8_t s = (code & 256) ? 1 : 0;
            types[i] = t;
            dirs[i] = d;
            signals[i] = s;
            states[i] = s;
            if (t == TYPE_PEG) hasPegs = true;
        }
        for (int i = 0; i < n; i++) {
            int t = types[i];
            if (t == TYPE_EMPTY) continue;
            int d = dirs[i];
            int local = i % layerSize;
            int layer = i / layerSize;
            int base = layer * layerSize;
            int x = local % w;
            int y = local / w;
            if (t == TYPE_ARROW || t == TYPE_AND || t == TYPE_OR || t == TYPE_XOR || t == TYPE_NOT) {
                int nx = x + DX[d], ny = y + DY[d];
                if (nx >= 0 && nx < w && ny >= 0 && ny < h) outNeighbor[i] = base + ny * w + nx;
            } else if (t == TYPE_BRIDGE) {
                int nx = x + DX[d] * 2, ny = y + DY[d] * 2;
                if (nx >= 0 && nx < w && ny >= 0 && ny < h) bridgeNeighbor[i] = base + ny * w + nx;
            }
        }
        dirty.assign(n + 16, 0);
        nextDirty.assign(n + 16, 0);
        pending.assign(n + 16, 0);
        inDirty.assign(n, 0);
        inNextDirty.assign(n, 0);
        dirtyCount = 0;
        nextDirtyCount = 0;
        for (int i = 0; i < n; i++) {
            if (signals[i]) {
                contributeForwardInitial(i, +1);
                contributeGettersInitial(i, +1);
            }
        }
        for (int i = 0; i < n; i++) {
            inDirty[i] = 1;
            dirty[dirtyCount++] = i;
        }
        ports.resize(portCount);
        for (int pi = 0; pi < portCount; pi++) {
            const int32_t* pd = portData + pi * 4;
            Port& p = ports[pi];
            p.pinLocal = pd[0];
            p.pinWorld = pd[1];
            p.adjWorld = pd[2];
            p.isOut = (uint8_t) (pd[3] ? 1 : 0);
            p.extState = 0;
            p.lastOut = 0;
        }
        signalVersion.store(0, std::memory_order_relaxed);
        fastActive = false;
        fastInputs = 0;
        fastWords = 0;
        fastInputMask = 0;
        fastTable.clear();
        pathActive = false;
        arrowNext.clear();
        fastArrow.clear();
        fastSteps = 0;
        fastQueue.assign(n, 0);
        inFastQueue.assign(n, 0);
        fastHead = fastTail = 0;
        fastDraining = false;
    }

    inline bool isFastArrow(int idx) const {
        return pathActive && idx >= 0 && idx < (int) fastArrow.size() && fastArrow[idx] != 0;
    }

    void contributeForwardInitial(int sid, int delta) {
        int type = types[sid];
        if (type == TYPE_ARROW || type == TYPE_AND || type == TYPE_OR
                || type == TYPE_XOR || type == TYPE_NOT) {
            int target = outNeighbor[sid];
            if (target != -1) ns[target] += delta;
        } else if (type == TYPE_BRIDGE) {
            int target = bridgeNeighbor[sid];
            if (target != -1) ns[target] += delta;
        } else if (type == TYPE_POWER) {
            int local = sid % layerSize;
            int base = sid - local;
            int x = local % w;
            int y = local / w;
            if (y > 0 && types[base + (y - 1) * w + x] != TYPE_EMPTY) ns[base + (y - 1) * w + x] += delta;
            if (y + 1 < h && types[base + (y + 1) * w + x] != TYPE_EMPTY) ns[base + (y + 1) * w + x] += delta;
            if (x > 0 && types[base + y * w + (x - 1)] != TYPE_EMPTY) ns[base + y * w + (x - 1)] += delta;
            if (x + 1 < w && types[base + y * w + (x + 1)] != TYPE_EMPTY) ns[base + y * w + (x + 1)] += delta;
        }
    }

    void contributeGettersInitial(int sid, int delta) {
        int local = sid % layerSize;
        int base = sid - local;
        int x = local % w;
        int y = local / w;
        if (y > 0) {
            int t = base + (y - 1) * w + x;
            if (types[t] == TYPE_GETTER && dirs[t] == 0) {
                ns[t] += delta;
                if (y - 2 >= 0) ns[base + (y - 2) * w + x] += delta;
            }
        }
        if (x + 1 < w) {
            int t = base + y * w + (x + 1);
            if (types[t] == TYPE_GETTER && dirs[t] == 1) {
                ns[t] += delta;
                if (x + 2 < w) ns[base + y * w + (x + 2)] += delta;
            }
        }
        if (y + 1 < h) {
            int t = base + (y + 1) * w + x;
            if (types[t] == TYPE_GETTER && dirs[t] == 2) {
                ns[t] += delta;
                if (y + 2 < h) ns[base + (y + 2) * w + x] += delta;
            }
        }
        if (x > 0) {
            int t = base + y * w + (x - 1);
            if (types[t] == TYPE_GETTER && dirs[t] == 3) {
                ns[t] += delta;
                if (x - 2 >= 0) ns[base + y * w + (x - 2)] += delta;
            }
        }
    }

    inline void markDirtyNow(int idx) {
        if (!inDirty[idx]) {
            inDirty[idx] = 1;
            dirty[dirtyCount++] = idx;
        }
    }

    bool computeNextState(int idx) const {
        int type = types[idx];
        if (type == TYPE_EMPTY) return false;
        if (type == TYPE_POWER) return true;
        int value = ns[idx];
        switch (type) {
            case TYPE_AND: return value > 1;
            case TYPE_OR: return value >= 1;
            case TYPE_XOR: return (value & 1) == 1;
            case TYPE_NOT: return value == 0;
            case TYPE_PEG: {
                if (value >= 1) return true;
                if (!hasPegs) return false;
                int layer = idx / layerSize;
                int local = idx - layer * layerSize;
                for (int ol = 0; ol < layers; ol++) {
                    if (ol == layer) continue;
                    int otherIdx = ol * layerSize + local;
                    if (types[otherIdx] == TYPE_PEG && ns[otherIdx] >= 1) return true;
                }
                return false;
            }
            case TYPE_TEXT: return value >= 1;
            default: return value > 0;
        }
    }

    void feedExternalInput(int portIdx, bool on) {
        Port& p = ports[portIdx];
        uint8_t v = on ? 1 : 0;
        if (p.extState == v) return;
        p.extState = v;
        int delta = on ? 1 : -1;
        int idx = p.pinLocal;
        ns[idx] += delta;
        markDirtyNow(idx);
        if (types[idx] == TYPE_GETTER) {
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

    inline void applyDelta(int targetIdx, int delta) {
        int oldNs = ns[targetIdx];
        int newNs = oldNs + delta;
        ns[targetIdx] = newNs;
        if (!inNextDirty[targetIdx]) {
            inNextDirty[targetIdx] = 1;
            nextDirty[nextDirtyCount++] = targetIdx;
        }
        if (hasPegs && types[targetIdx] == TYPE_PEG) {
            bool wasPos = oldNs >= 1;
            bool isPos = newNs >= 1;
            if (wasPos != isPos) {
                int layer = targetIdx / layerSize;
                int local = targetIdx - layer * layerSize;
                for (int ol = 0; ol < layers; ol++) {
                    if (ol == layer) continue;
                    int otherIdx = ol * layerSize + local;
                    if (types[otherIdx] == TYPE_PEG && !inNextDirty[otherIdx]) {
                        inNextDirty[otherIdx] = 1;
                        nextDirty[nextDirtyCount++] = otherIdx;
                    }
                }
            }
        }
        if (isFastArrow(targetIdx)) resolveArrowFast(targetIdx);
    }

    /**
     * Путевой режим: стрелка цепочки оценивается сразу в этом такте, её сигнал идёт дальше.
     * Очередь итеративная (длинные цепочки не переполняют стек), одиночные стрелки
     * вне цепочек (fastArrow == 0) не ускоряются. Логические блоки ждут следующего такта.
     */
    void resolveArrowFast(int arrowIdx) {
        if (n <= 0) return;
        if (!inFastQueue[arrowIdx]) {
            inFastQueue[arrowIdx] = 1;
            fastQueue[fastTail % n] = arrowIdx;
            fastTail++;
        }
        if (fastDraining) return;
        fastDraining = true;
        int limit = n * 8 + 16;
        while (fastHead < fastTail) {
            int id = fastQueue[fastHead % n];
            fastHead++;
            inFastQueue[id] = 0;
            if (++fastSteps > limit) {
                while (fastHead < fastTail) {
                    int rest = fastQueue[fastHead % n];
                    fastHead++;
                    inFastQueue[rest] = 0;
                }
                break;
            }
            bool newState = computeNextState(id);
            if (newState == (signals[id] != 0)) continue;
            signals[id] = newState ? 1 : 0;
            states[id] = newState ? 1 : 0;
            signalVersion.fetch_add(1, std::memory_order_relaxed);
            propagateChange(id, newState ? 1 : -1);
        }
        fastHead = fastTail = 0;
        fastDraining = false;
    }

    void propagateChange(int sid, int delta) {
        int type = types[sid];
        if (type == TYPE_ARROW || type == TYPE_AND || type == TYPE_OR
                || type == TYPE_XOR || type == TYPE_NOT) {
            int target = outNeighbor[sid];
            if (target != -1) applyDelta(target, delta);
        } else if (type == TYPE_BRIDGE) {
            int target = bridgeNeighbor[sid];
            if (target != -1) applyDelta(target, delta);
        } else if (type == TYPE_POWER) {
            int local = sid % layerSize;
            int base = sid - local;
            int x = local % w;
            int y = local / w;
            if (y > 0 && types[base + (y - 1) * w + x] != TYPE_EMPTY) applyDelta(base + (y - 1) * w + x, delta);
            if (y + 1 < h && types[base + (y + 1) * w + x] != TYPE_EMPTY) applyDelta(base + (y + 1) * w + x, delta);
            if (x > 0 && types[base + y * w + (x - 1)] != TYPE_EMPTY) applyDelta(base + y * w + (x - 1), delta);
            if (x + 1 < w && types[base + y * w + (x + 1)] != TYPE_EMPTY) applyDelta(base + y * w + (x + 1), delta);
        }

        int local = sid % layerSize;
        int base = sid - local;
        int x = local % w;
        int y = local / w;
        if (y > 0) {
            int t = base + (y - 1) * w + x;
            if (types[t] == TYPE_GETTER && dirs[t] == 0) {
                applyDelta(t, delta);
                if (y - 2 >= 0) applyDelta(base + (y - 2) * w + x, delta);
            }
        }
        if (x + 1 < w) {
            int t = base + y * w + (x + 1);
            if (types[t] == TYPE_GETTER && dirs[t] == 1) {
                applyDelta(t, delta);
                if (x + 2 < w) applyDelta(base + y * w + (x + 2), delta);
            }
        }
        if (y + 1 < h) {
            int t = base + (y + 1) * w + x;
            if (types[t] == TYPE_GETTER && dirs[t] == 2) {
                applyDelta(t, delta);
                if (y + 2 < h) applyDelta(base + (y + 2) * w + x, delta);
            }
        }
        if (x > 0) {
            int t = base + y * w + (x - 1);
            if (types[t] == TYPE_GETTER && dirs[t] == 3) {
                applyDelta(t, delta);
                if (x - 2 >= 0) applyDelta(base + y * w + (x - 2), delta);
            }
        }
    }

    bool tick() {
        if (dirtyCount == 0) return false;
        fastSteps = 0;
        int pc = 0;
        for (int i = 0; i < dirtyCount; i++) {
            int id = dirty[i];
            inDirty[id] = 0;
            bool newState = computeNextState(id);
            if (newState != (signals[id] != 0)) pending[pc++] = id;
        }
        dirtyCount = 0;
        if (pc > 0) signalVersion.fetch_add(1, std::memory_order_relaxed);
        for (int i = 0; i < pc; i++) {
            int id = pending[i];
            bool newState;
            if (isFastArrow(id)) {
                // Стрелка пути могла переключиться раньше в этом же такте при схлопывании цепочки.
                newState = computeNextState(id);
                if (newState == (signals[id] != 0)) continue;
            } else {
                // Обычные блоки и одиночные стрелки вне цепочек переключаются синхронно:
                // решение принято в фазе 1, изменения ns в этой же фазе влияют только на следующий такт.
                newState = signals[id] == 0;
            }
            signals[id] = newState ? 1 : 0;
            states[id] = newState ? 1 : 0;
            propagateChange(id, newState ? 1 : -1);
        }
        std::swap(dirty, nextDirty);
        std::swap(inDirty, inNextDirty);
        dirtyCount = nextDirtyCount;
        nextDirtyCount = 0;
        return pc > 0;
    }
};

struct Engine {
    int size = 0;
    int layers = 0;
    int layerSize = 0;
    int capacity = 0;

    std::vector<uint8_t> gridType;
    std::vector<uint8_t> gridDir;
    std::vector<uint8_t> worldSig;
    std::vector<uint8_t> worldState;

    std::vector<int32_t> denseOfWorld;
    std::vector<int32_t> worldIndex;
    std::vector<uint16_t> cellState;
    struct Link {
        int32_t out;
        int32_t extra;
    };
    std::vector<Link> links;

    std::vector<uint8_t> isCircuitPort;
    std::unordered_map<int, std::unique_ptr<CircuitRT>> circuitMap;
    std::vector<CircuitRT*> circuits;

    uint16_t curDirtyMask = DIRTY_A;
    uint16_t nextDirtyMask = DIRTY_B;

    // Отложенная синхронизация сигналов с миром (список изменённых dense-индексов)
    std::vector<int32_t> syncList;
    int syncListCount = 0;
    std::mutex controlMutex;

    std::vector<int32_t> edgeTarget;
    std::vector<int32_t> edgeNext;
    int edgeCount = 0;
    int freeEdge = -1;

    int denseCount = 0;
    int activeCellsCount = 0;
    std::vector<int32_t> freeSlots;
    int freeSlotCount = 0;

    std::vector<int32_t> dirty;
    std::vector<int32_t> nextDirty;
    std::vector<int32_t> pendingChanges;
    int dirtyCount = 0;
    int nextDirtyCount = 0;
    int pendingChangesCount = 0;

    std::atomic<bool> running{true};
    std::atomic<bool> paused{false};
    std::atomic<bool> unlimited{false};
    std::atomic<bool> stopFlag{false};
    std::atomic<bool> pauseReq{false};
    std::atomic<bool> safePoint{false};
    std::atomic<uint64_t> publishedTicks{0};
    std::atomic<uint64_t> worldRevision{0};
    std::atomic<int> actualTps{0};
    std::atomic<int> speed{60};
    std::atomic<int64_t> intervalNanos{16666667};
    std::atomic<bool> configDirty{false};

    std::thread worker;
    double tpsSmoothed = 0.0;
    uint64_t tpsLastTicks = 0;
    std::chrono::steady_clock::time_point tpsLastTime;
    uint64_t lastSecondTicks = 0;
    std::chrono::steady_clock::time_point lastSecondTime;

    void initGeometry(int sz, int lyr) {
        size = sz;
        layers = lyr;
        layerSize = size * size;
        capacity = layers * layerSize;
        gridType.assign(capacity, 0);
        gridDir.assign(capacity, 0);
        worldSig.assign(capacity, 0);
        worldState.assign(capacity, 0);
        denseOfWorld.assign(capacity, -1);
        worldIndex.assign(capacity, 0);
        cellState.assign(capacity, 0);
        syncList.assign(capacity + 16, 0);
        links.assign(capacity, Link{-1, -1});
        isCircuitPort.assign(capacity, 0);
        dirty.assign(capacity + 16, 0);
        nextDirty.assign(capacity + 16, 0);
        pendingChanges.assign(capacity + 16, 0);
        freeSlots.assign(capacity + 16, 0);
        freeSlotCount = 0;
        edgeTarget.assign(1024, 0);
        edgeNext.assign(1024, 0);
    }

    inline int idx(int layer, int x, int y) const {
        return layer * layerSize + y * size + x;
    }

    inline int allocEdge(int target, int next) {
        int e;
        if (freeEdge >= 0) {
            e = freeEdge;
            freeEdge = edgeNext[e];
            edgeTarget[e] = target;
            edgeNext[e] = next;
            return e;
        }
        e = edgeCount++;
        if (e >= (int) edgeTarget.size()) {
            int nc = (int) edgeTarget.size() * 2;
            if (nc < 64) nc = 64;
            edgeTarget.resize(nc);
            edgeNext.resize(nc);
        }
        edgeTarget[e] = target;
        edgeNext[e] = next;
        return e;
    }

    inline void addExtraEdge(int source, int target) {
        if (target < 0) return;
        links[source].extra = allocEdge(target, links[source].extra);
    }

    inline void addEdgeToWorld(int source, int targetWorldIdx) {
        if (targetWorldIdx < 0 || targetWorldIdx >= capacity) return;
        int td = denseOfWorld[targetWorldIdx];
        if (td >= 0) addExtraEdge(source, td);
    }

    inline void clearEdges(int id) {
        int e = links[id].extra;
        while (e != -1) {
            int nx = edgeNext[e];
            edgeNext[e] = freeEdge;
            freeEdge = e;
            e = nx;
        }
        links[id].extra = -1;
        links[id].out = -1;
    }

    void rebuildSourceEdges(int w, int id) {
        clearEdges(id);
        int layer = w / layerSize;
        int base = layer * layerSize;
        int local = w - base;
        int x = local % size;
        int y = local / size;
        int type = gridType[w];
        int dir = gridDir[w] & 3;

        if (type == TYPE_ARROW || type == TYPE_AND || type == TYPE_OR
                || type == TYPE_XOR || type == TYPE_NOT) {
            int nx = x + DX[dir], ny = y + DY[dir];
            if (nx >= 0 && nx < size && ny >= 0 && ny < size) {
                int td = denseOfWorld[base + ny * size + nx];
                if (td >= 0) links[id].out = td;
            }
        } else if (type == TYPE_BRIDGE) {
            int nx = x + DX[dir] * 2, ny = y + DY[dir] * 2;
            if (nx >= 0 && nx < size && ny >= 0 && ny < size) {
                int td = denseOfWorld[base + ny * size + nx];
                if (td >= 0) links[id].out = td;
            }
        } else if (type == TYPE_POWER) {
            if (y > 0) addEdgeToWorld(id, w - size);
            if (y + 1 < size) addEdgeToWorld(id, w + size);
            if (x > 0) addEdgeToWorld(id, w - 1);
            if (x + 1 < size) addEdgeToWorld(id, w + 1);
        }

        if (y > 0) {
            int gw = w - size;
            if (gridType[gw] == TYPE_GETTER && (gridDir[gw] & 3) == 0) {
                addEdgeToWorld(id, gw);
                if (y >= 2) addEdgeToWorld(id, gw - size);
            }
        }
        if (x + 1 < size) {
            int gw = w + 1;
            if (gridType[gw] == TYPE_GETTER && (gridDir[gw] & 3) == 1) {
                addEdgeToWorld(id, gw);
                if (x + 2 < size) addEdgeToWorld(id, gw + 1);
            }
        }
        if (y + 1 < size) {
            int gw = w + size;
            if (gridType[gw] == TYPE_GETTER && (gridDir[gw] & 3) == 2) {
                addEdgeToWorld(id, gw);
                if (y + 2 < size) addEdgeToWorld(id, gw + size);
            }
        }
        if (x > 0) {
            int gw = w - 1;
            if (gridType[gw] == TYPE_GETTER && (gridDir[gw] & 3) == 3) {
                addEdgeToWorld(id, gw);
                if (x >= 2) addEdgeToWorld(id, gw - 1);
            }
        }
    }

    void rebuild() {
        std::fill(denseOfWorld.begin(), denseOfWorld.end(), -1);
        denseCount = 0;
        activeCellsCount = 0;
        freeSlotCount = 0;
        edgeCount = 0;
        freeEdge = -1;
        bool clearedVisual = false;

        for (int w = 0; w < capacity; w++) {
            int type = gridType[w];
            if (type != TYPE_EMPTY && type != 11 /* CIRCUIT */) {
                int d = denseCount++;
                denseOfWorld[w] = d;
                worldIndex[d] = w;
                cellState[d] = (uint16_t) (kindOf(type) | (worldSig[w] ? SIG_BIT : 0));
                links[d] = Link{-1, -1};
            } else if (type == TYPE_EMPTY) {
                if (worldSig[w] || worldState[w]) clearedVisual = true;
                worldSig[w] = 0;
                worldState[w] = 0;
            }
        }
        if (clearedVisual) worldRevision.fetch_add(1, std::memory_order_relaxed);
        activeCellsCount = denseCount;

        for (int d = 0; d < denseCount; d++) {
            rebuildSourceEdges(worldIndex[d], d);
        }

        for (int d = 0; d < denseCount; d++) {
            if ((cellState[d] & SIG_BIT) == 0) continue;
            int t = links[d].out;
            if (t >= 0) cellState[t] = (uint16_t) (cellState[t] + (1 << NS_SHIFT));
            int e = links[d].extra;
            while (e != -1) {
                int et = edgeTarget[e];
                cellState[et] = (uint16_t) (cellState[et] + (1 << NS_SHIFT));
                e = edgeNext[e];
            }
        }

        for (CircuitRT* cr : circuits) {
            for (CircuitRT::Port& p : cr->ports) {
                bool pinVal;
                if (cr->fastActive) {
                    pinVal = p.isOut && p.pinWorld >= 0 && p.pinWorld < capacity && worldSig[p.pinWorld] != 0;
                } else {
                    pinVal = cr->signals[p.pinLocal] != 0;
                }
                p.lastOut = (p.isOut && pinVal) ? 1 : 0;
                if (!p.isOut || !pinVal) continue;
                int adj = p.adjWorld;
                if (adj < 0 || adj >= capacity) continue;
                if (gridType[adj] != 11) {
                    int td = denseOfWorld[adj];
                    if (td >= 0) cellState[td] = (uint16_t) (cellState[td] + (1 << NS_SHIFT));
                }
            }
        }

        curDirtyMask = DIRTY_A;
        nextDirtyMask = DIRTY_B;
        dirtyCount = 0;
        for (int d = 0; d < denseCount; d++) {
            uint16_t st = cellState[d];
            bool desired = desiredStateOf(d, st);
            if (desired != ((st & SIG_BIT) != 0)) st = (uint16_t) (st | WANT_BIT);
            else st = (uint16_t) (st & ~WANT_BIT);
            cellState[d] = (uint16_t) (st | curDirtyMask);
            dirty[dirtyCount++] = d;
        }
        nextDirtyCount = 0;
        pendingChangesCount = 0;
        syncListCount = 0;
        worldRevision.fetch_add(1, std::memory_order_relaxed);
    }

    inline void markDirtyNow(int id) {
        uint16_t st = cellState[id];
        if (!(st & curDirtyMask)) {
            cellState[id] = (uint16_t) (st | curDirtyMask);
            dirty[dirtyCount++] = id;
        }
    }

    inline bool desiredStateOf(int id, uint16_t st) const {
        int k = st & KIND_MASK;
        if (__builtin_expect(k == KIND_PEG, 0)) {
            if (((st >> NS_SHIFT) & 15) > 0) return true;
            int w = worldIndex[id];
            int layer = w / layerSize;
            int local = w - layer * layerSize;
            for (int ol = 0; ol < layers; ol++) {
                if (ol == layer) continue;
                int od = denseOfWorld[ol * layerSize + local];
                if (od >= 0) {
                    uint16_t ost = cellState[od];
                    if ((ost & KIND_MASK) == KIND_PEG && ((ost >> NS_SHIFT) & 15) >= 1) return true;
                }
            }
            return false;
        }
        int n = (st >> NS_SHIFT) & 15;
        return ((EVAL_MASK[k] >> n) & 1u) != 0;
    }

    inline void refreshWantAfterEdit(int id) {
        uint16_t st = cellState[id];
        if ((st & KIND_MASK) == KIND_EMPTY) return;
        bool needed = desiredStateOf(id, st) != ((st & SIG_BIT) != 0);
        if (needed) st = (uint16_t) (st | WANT_BIT);
        else st = (uint16_t) (st & ~WANT_BIT);
        cellState[id] = st;
        markDirtyNow(id);
    }

    void refreshAlignedPegsAfterEdit(int w) {
        int layer = w / layerSize;
        int local = w - layer * layerSize;
        for (int ol = 0; ol < layers; ol++) {
            if (ol == layer) continue;
            int od = denseOfWorld[ol * layerSize + local];
            if (od >= 0 && (cellState[od] & KIND_MASK) == KIND_PEG) refreshWantAfterEdit(od);
        }
    }

    void refreshPegNext(int id) {
        uint16_t st = cellState[id];
        if ((st & KIND_MASK) == KIND_EMPTY) return;
        bool needed = desiredStateOf(id, st) != ((st & SIG_BIT) != 0);
        if (needed) st = (uint16_t) (st | WANT_BIT);
        else st = (uint16_t) (st & ~WANT_BIT);
        if (!(st & nextDirtyMask)) {
            if (needed) {
                st = (uint16_t) (st | nextDirtyMask);
                nextDirty[nextDirtyCount++] = id;
            }
        }
        cellState[id] = st;
    }

    void refreshAlignedPegsNext(int w) {
        int layer = w / layerSize;
        int local = w - layer * layerSize;
        for (int ol = 0; ol < layers; ol++) {
            if (ol == layer) continue;
            int od = denseOfWorld[ol * layerSize + local];
            if (od >= 0 && (cellState[od] & KIND_MASK) == KIND_PEG) refreshPegNext(od);
        }
    }

    void updateCircuits(int count, const int32_t* meta, const int32_t* cellCodes, const int32_t* portData,
                        const int64_t* fastTables) {
        if (!circuits.empty() || count > 0) std::fill(isCircuitPort.begin(), isCircuitPort.end(), 0);
        if (count <= 0) {
            circuits.clear();
            circuitMap.clear();
            return;
        }
        std::unordered_set<int> alive;
        alive.reserve(count * 2 + 1);
        std::vector<CircuitRT*> newOrder;
        newOrder.reserve(count);
        for (int ci = 0; ci < count; ci++) {
            const int32_t* hd = meta + ci * 12;
            int id = hd[0], cw = hd[1], ch = hd[2], cl = hd[3];
            int cellOff = hd[4];
            int portOff = hd[6];
            int portCount = hd[7];
            int fastIn = hd[8];
            int fastWords = hd[9];
            int fastOff = hd[10];
            int cellCount = hd[5];
            alive.insert(id);
            auto it = circuitMap.find(id);
            CircuitRT* cr;
            if (it == circuitMap.end()) {
                auto ptr = std::make_unique<CircuitRT>();
                ptr->init(id, cw, ch, cl, cellCodes + cellOff, portData + portOff * 4, portCount);
                cr = ptr.get();
                circuitMap.emplace(id, std::move(ptr));
            } else {
                cr = it->second.get();
                std::vector<uint8_t> oldExt(cr->ports.size());
                for (size_t pi = 0; pi < cr->ports.size(); pi++) oldExt[pi] = cr->ports[pi].extState;
                cr->ports.resize(portCount);
                for (int pi = 0; pi < portCount; pi++) {
                    const int32_t* pd = portData + (portOff + pi) * 4;
                    CircuitRT::Port& p = cr->ports[pi];
                    p.pinLocal = pd[0];
                    p.pinWorld = pd[1];
                    p.adjWorld = pd[2];
                    p.isOut = (uint8_t) (pd[3] ? 1 : 0);
                    p.extState = pi < (int) oldExt.size() ? oldExt[pi] : 0;
                    p.lastOut = 0;
                }
            }
            if (fastIn >= 0 && fastWords > 0 && fastTables) {
                cr->setFast(fastIn, fastWords, fastTables + fastOff);
                cr->setPath(0, nullptr);
            } else if (fastIn == -2 && fastTables) {
                cr->setFast(-1, 0, nullptr);
                cr->setPath(cellCount, fastTables + fastOff);
            } else {
                cr->setFast(-1, 0, nullptr);
                cr->setPath(0, nullptr);
            }
            for (size_t pi = 0; pi < cr->ports.size(); pi++) {
                int pw = cr->ports[pi].pinWorld;
                if (pw >= 0 && pw < capacity) isCircuitPort[pw] = 1;
            }
            newOrder.push_back(cr);
        }
        for (auto it = circuitMap.begin(); it != circuitMap.end();) {
            if (!alive.count(it->first)) it = circuitMap.erase(it);
            else ++it;
        }
        circuits.swap(newOrder);
    }

    inline void refreshPegNextExt(int id, int32_t* ndArr, int& ndCnt, uint16_t nextMask) {
        uint16_t st = cellState[id];
        if ((st & KIND_MASK) == KIND_EMPTY) return;
        bool needed = desiredStateOf(id, st) != ((st & SIG_BIT) != 0);
        if (needed) st = (uint16_t) (st | WANT_BIT);
        else st = (uint16_t) (st & ~WANT_BIT);
        if (!(st & nextMask)) {
            if (needed) {
                st = (uint16_t) (st | nextMask);
                ndArr[ndCnt++] = id;
            }
        }
        cellState[id] = st;
    }

    inline void refreshAlignedPegsNextExt(int w, int32_t* ndArr, int& ndCnt, uint16_t nextMask) {
        int layer = w / layerSize;
        int local = w - layer * layerSize;
        for (int ol = 0; ol < layers; ol++) {
            if (ol == layer) continue;
            int od = denseOfWorld[ol * layerSize + local];
            if (od >= 0 && (cellState[od] & KIND_MASK) == KIND_PEG) {
                refreshPegNextExt(od, ndArr, ndCnt, nextMask);
            }
        }
    }

    inline void applyWorldDeltaExternal(int td, int delta, int32_t* ndArr, int& ndCnt, uint16_t nextMask) {
        uint16_t st = cellState[td];
        int k = st & KIND_MASK;
        int oldNs = (st >> NS_SHIFT) & 15;
        int newNs = oldNs + delta;
        uint16_t nst = (uint16_t) ((st & ~NS_MASK) | ((newNs & 15) << NS_SHIFT));
        if (__builtin_expect(k == KIND_PEG, 0)) {
            cellState[td] = nst;
            refreshPegNextExt(td, ndArr, ndCnt, nextMask);
            if ((oldNs == 0) != (newNs == 0)) {
                refreshAlignedPegsNextExt(worldIndex[td], ndArr, ndCnt, nextMask);
            }
            return;
        }
        bool sig = (st & SIG_BIT) != 0;
        bool desired = ((EVAL_MASK[k] >> newNs) & 1u) != 0;
        bool needed = desired != sig;
        if (needed) nst = (uint16_t) (nst | WANT_BIT);
        else nst = (uint16_t) (nst & ~WANT_BIT);
        if (!(nst & nextMask)) {
            if (needed) {
                nst = (uint16_t) (nst | nextMask);
                ndArr[ndCnt++] = td;
            }
        }
        cellState[td] = nst;
    }

    inline bool readExternalCircuitSignal(int worldIdx) const {
        if (worldIdx < 0 || worldIdx >= capacity) return false;
        int type = gridType[worldIdx];
        if (type == TYPE_EMPTY) return false;
        if (type == 11 /* CIRCUIT */) {
            return isCircuitPort[worldIdx] && worldSig[worldIdx];
        }
        int d = denseOfWorld[worldIdx];
        if (d < 0) return false;
        return (cellState[d] & SIG_BIT) != 0;
    }

    void tickCircuits(int32_t* ndArr, int& ndCnt, uint16_t nextMask) {
        for (CircuitRT* cr : circuits) {
            if (cr->fastActive) {
                uint64_t mask = 0;
                int inBit = 0;
                for (CircuitRT::Port& p : cr->ports) {
                    if (p.isOut) continue;
                    if (readExternalCircuitSignal(p.adjWorld)) mask |= (uint64_t(1) << inBit);
                    inBit++;
                }
                cr->fastInputMask = mask;
                continue;
            }
            int pc = (int) cr->ports.size();
            for (int pi = 0; pi < pc; pi++) {
                CircuitRT::Port& p = cr->ports[pi];
                if (p.isOut) continue;
                bool ext = readExternalCircuitSignal(p.adjWorld);
                cr->feedExternalInput(pi, ext);
            }
        }
        bool anyCircuitChanged = false;
        for (CircuitRT* cr : circuits) {
            if (!cr->fastActive && cr->tick()) anyCircuitChanged = true;
        }
        bool portChanged = false;
        for (CircuitRT* cr : circuits) {
            if (cr->fastActive) {
                bool crChanged = false;
                size_t rowOff = (size_t) cr->fastInputMask * (size_t) cr->fastWords;
                int pi = 0;
                for (CircuitRT::Port& p : cr->ports) {
                    uint64_t word = cr->fastTable[rowOff + (size_t) (pi >> 6)];
                    bool val = ((word >> (pi & 63)) & 1ULL) != 0;
                    if (p.pinWorld >= 0 && p.pinWorld < capacity) {
                        uint8_t v = val ? 1 : 0;
                        if (worldSig[p.pinWorld] != v) {
                            worldSig[p.pinWorld] = v;
                            portChanged = true;
                            crChanged = true;
                        }
                        if (worldState[p.pinWorld] != v) worldState[p.pinWorld] = v;
                    }
                    if (p.isOut && (uint8_t) (val ? 1 : 0) != p.lastOut) {
                        p.lastOut = val ? 1 : 0;
                        int adj = p.adjWorld;
                        if (adj >= 0 && adj < capacity && gridType[adj] != 11) {
                            int td = denseOfWorld[adj];
                            if (td >= 0) {
                                applyWorldDeltaExternal(td, val ? 1 : -1, ndArr, ndCnt, nextMask);
                            }
                        }
                    }
                    pi++;
                }
                if (crChanged) cr->signalVersion.fetch_add(1, std::memory_order_relaxed);
            } else {
                for (CircuitRT::Port& p : cr->ports) {
                    bool val = cr->signals[p.pinLocal] != 0;
                    if (p.pinWorld >= 0 && p.pinWorld < capacity) {
                        uint8_t v = val ? 1 : 0;
                        if (worldSig[p.pinWorld] != v) {
                            worldSig[p.pinWorld] = v;
                            portChanged = true;
                        }
                        if (worldState[p.pinWorld] != v) worldState[p.pinWorld] = v;
                    }
                    if (p.isOut && (uint8_t) (val ? 1 : 0) != p.lastOut) {
                        p.lastOut = val ? 1 : 0;
                        int adj = p.adjWorld;
                        if (adj >= 0 && adj < capacity && gridType[adj] != 11) {
                            int td = denseOfWorld[adj];
                            if (td >= 0) {
                                applyWorldDeltaExternal(td, val ? 1 : -1, ndArr, ndCnt, nextMask);
                            }
                        }
                    }
                }
            }
        }
        if (anyCircuitChanged || portChanged) {
            worldRevision.fetch_add(1, std::memory_order_relaxed);
        }
    }

    inline void markAlignedPegsDirtyNow(int w) {
        int layer = w / layerSize;
        int local = w - layer * layerSize;
        for (int ol = 0; ol < layers; ol++) {
            if (ol == layer) continue;
            int ow = ol * layerSize + local;
            int od = denseOfWorld[ow];
            if (od >= 0 && (cellState[od] & KIND_MASK) == KIND_PEG) markDirtyNow(od);
        }
    }

    int computeNsAt(int targetW, int targetDense, int layer, int x, int y) const {
        int base = layer * layerSize;
        int sum = 0;

        for (int d = 0; d < 4; d++) {
            int nx = x + DX[d], ny = y + DY[d];
            if (nx < 0 || nx >= size || ny < 0 || ny >= size) continue;
            int sw = base + ny * size + nx;
            int sd = denseOfWorld[sw];
            if (sd < 0) continue;
            uint16_t st = cellState[sd];
            if ((st & SIG_BIT) == 0) continue;
            int k = st & KIND_MASK;
            if (k == KIND_POWER || links[sd].out == targetDense) sum++;
        }

        for (int d = 0; d < 4; d++) {
            int nx = x - DX[d] * 2, ny = y - DY[d] * 2;
            if (nx < 0 || nx >= size || ny < 0 || ny >= size) continue;
            int sw = base + ny * size + nx;
            int sd = denseOfWorld[sw];
            if (sd >= 0 && (cellState[sd] & SIG_BIT) && links[sd].out == targetDense) sum++;
        }

        if (gridType[targetW] == TYPE_GETTER) {
            int d = gridDir[targetW] & 3;
            int sx = x - DX[d], sy = y - DY[d];
            if (sx >= 0 && sx < size && sy >= 0 && sy < size) {
                int sw = base + sy * size + sx;
                int sd = denseOfWorld[sw];
                if (sd >= 0 && (cellState[sd] & SIG_BIT)) sum++;
            }
        }

        for (int d = 0; d < 4; d++) {
            int gx = x - DX[d], gy = y - DY[d];
            if (gx < 0 || gx >= size || gy < 0 || gy >= size) continue;
            int gw = base + gy * size + gx;
            if (gridType[gw] != TYPE_GETTER || (gridDir[gw] & 3) != d) continue;
            int sx = gx - DX[d], sy = gy - DY[d];
            if (sx < 0 || sx >= size || sy < 0 || sy >= size) continue;
            int sw = base + sy * size + sx;
            int sd = denseOfWorld[sw];
            if (sd >= 0 && (cellState[sd] & SIG_BIT)) sum++;
        }
        return sum;
    }

    void applyIncrementalEdit(int w) {
        int layer = w / layerSize;
        int base = layer * layerSize;
        int local = w - base;
        int x = local % size;
        int y = local / size;

        int type = gridType[w];
        int slot = denseOfWorld[w];
        bool shouldActive = type != TYPE_EMPTY && type != 11;
        int oldSlot = slot;
        uint8_t oldKind = slot >= 0 ? (uint8_t) (cellState[slot] & KIND_MASK) : (uint8_t) KIND_EMPTY;
        uint8_t newKind = shouldActive ? kindOf(type) : (uint8_t) KIND_EMPTY;

        if (!shouldActive) {
            if (slot >= 0) {
                clearEdges(slot);
                cellState[slot] = KIND_EMPTY;
                denseOfWorld[w] = -1;
                freeSlots[freeSlotCount++] = slot;
                if (activeCellsCount > 0) activeCellsCount--;
            }
            if (type == TYPE_EMPTY) {
                worldSig[w] = 0;
                worldState[w] = 0;
            }
        } else {
            if (slot < 0) {
                if (freeSlotCount > 0) {
                    slot = freeSlots[--freeSlotCount];
                } else {
                    if (denseCount >= capacity) return;
                    slot = denseCount++;
                }
                denseOfWorld[w] = slot;
                worldIndex[slot] = w;
                activeCellsCount++;
                cellState[slot] = (uint16_t) (kindOf(type) | (worldSig[w] ? SIG_BIT : 0));
                links[slot] = Link{-1, -1};
            } else {
                cellState[slot] = (uint16_t) (kindOf(type) | (worldSig[w] ? SIG_BIT : 0));
            }
        }

        if (oldKind == KIND_PEG || newKind == KIND_PEG) markAlignedPegsDirtyNow(w);

        int y0 = std::max(0, y - 2), y1 = std::min(size - 1, y + 2);
        int x0 = std::max(0, x - 2), x1 = std::min(size - 1, x + 2);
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

        y0 = std::max(0, y - 4);
        y1 = std::min(size - 1, y + 4);
        x0 = std::max(0, x - 4);
        x1 = std::min(size - 1, x + 4);
        for (int yy = y0; yy <= y1; yy++) {
            int row = base + yy * size;
            for (int xx = x0; xx <= x1; xx++) {
                int tw = row + xx;
                int td = denseOfWorld[tw];
                if (td < 0 || (cellState[td] & KIND_MASK) == KIND_EMPTY) continue;
                int val = computeNsAt(tw, td, layer, xx, yy);
                uint16_t st = cellState[td];
                int oldNs = (st >> NS_SHIFT) & 15;
                cellState[td] = (uint16_t) ((st & ~NS_MASK) | ((val & 15) << NS_SHIFT));
                markDirtyNow(td);
                refreshWantAfterEdit(td);
                if ((st & KIND_MASK) == KIND_PEG && ((oldNs == 0) != (((val & 15) == 0)))) {
                    markAlignedPegsDirtyNow(tw);
                    refreshAlignedPegsAfterEdit(tw);
                }
            }
        }
        if (oldKind == KIND_PEG || newKind == KIND_PEG) refreshAlignedPegsAfterEdit(w);
        worldRevision.fetch_add(1, std::memory_order_relaxed);
    }

    void simulateTick() {
        if (dirtyCount == 0 && circuits.empty()) return;

        int dc = dirtyCount;
        uint16_t* cs = cellState.data();
        Link* lks = links.data();
        int32_t* dArr = dirty.data();
        int32_t* ndArr = nextDirty.data();
        int32_t* pend = pendingChanges.data();
        int32_t* syncArr = syncList.data();
        int32_t* eTarget = edgeTarget.data();
        int32_t* eNext = edgeNext.data();
        const int32_t* wi = worldIndex.data();
        const uint16_t curMask = curDirtyMask;
        const uint16_t nextMask = nextDirtyMask;
        int syncCnt = syncListCount;
        int ndCnt = 0;
        int pc0 = 0;

        for (int i = 0; i < dc; i++) {
            int id = dArr[i];
            uint16_t st = cs[id];
            uint16_t nst = (uint16_t) (st & ~(curMask | WANT_BIT));
            if (st & WANT_BIT) {
                nst = (uint16_t) (nst ^ SIG_BIT);
                if (!(nst & SYNC_BIT)) {
                    nst = (uint16_t) (nst | SYNC_BIT);
                    syncArr[syncCnt++] = id;
                }
                pend[pc0++] = (nst & SIG_BIT) ? id : ~id;
            }
            cs[id] = nst;
        }
        pendingChangesCount = pc0;
        dirtyCount = 0;

#define LC_APPLY_DELTA(tgt, dlt) do { \
            int _t = (tgt); \
            uint16_t _st = cs[_t]; \
            int _k = _st & KIND_MASK; \
            int _old = (_st >> NS_SHIFT) & 15; \
            int _new = _old + (dlt); \
            uint16_t _nst = (uint16_t) ((_st & ~NS_MASK) | ((_new & 15) << NS_SHIFT)); \
            if (__builtin_expect(_k == KIND_PEG, 0)) { \
                cs[_t] = _nst; \
                nextDirtyCount = ndCnt; \
                refreshPegNext(_t); \
                if ((_old == 0) != (_new == 0)) refreshAlignedPegsNext(wi[_t]); \
                ndCnt = nextDirtyCount; \
            } else { \
                bool _sig = (_st & SIG_BIT) != 0; \
                bool _des = ((EVAL_MASK[_k] >> _new) & 1u) != 0; \
                bool _need = _des != _sig; \
                if (_need) _nst = (uint16_t) (_nst | WANT_BIT); \
                else _nst = (uint16_t) (_nst & ~WANT_BIT); \
                if (!(_nst & nextMask)) { \
                    if (_need) { \
                        _nst = (uint16_t) (_nst | nextMask); \
                        ndArr[ndCnt++] = _t; \
                    } \
                } \
                cs[_t] = _nst; \
            } \
        } while (0)
        if (pc0 > 0) {
            for (int i = 0; i < pc0; i++) {
                int v = pend[i];
                int id = v ^ (v >> 31);
                int delta = 1 + 2 * (v >> 31);
                Link l = lks[id];
                if (l.out >= 0) LC_APPLY_DELTA(l.out, delta);
                int e = l.extra;
                while (e != -1) {
                    LC_APPLY_DELTA(eTarget[e], delta);
                    e = eNext[e];
                }
            }
            worldRevision.fetch_add(1, std::memory_order_relaxed);
        }
#undef LC_APPLY_DELTA

        if (__builtin_expect(!circuits.empty(), 0)) {
            tickCircuits(ndArr, ndCnt, nextMask);
        }

        syncListCount = syncCnt;
        std::swap(dirty, nextDirty);
        curDirtyMask = nextMask;
        nextDirtyMask = curMask;
        dirtyCount = ndCnt;
        nextDirtyCount = 0;
    }

    void updateIntervalFromSpeed() {
        if (unlimited.load(std::memory_order_relaxed)) {
            intervalNanos.store(-1, std::memory_order_relaxed);
            return;
        }
        int s = speed.load(std::memory_order_relaxed);
        intervalNanos.store(s <= 0 ? 0 : (1000000000LL / s), std::memory_order_relaxed);
    }

    void publishTps(bool zero) {
        auto now = std::chrono::steady_clock::now();
        double elapsed = std::chrono::duration<double>(now - tpsLastTime).count();
        if (elapsed >= 0.2) {
            uint64_t total = publishedTicks.load(std::memory_order_relaxed);
            uint64_t ticks = total - tpsLastTicks;
            tpsLastTicks = total;
            tpsLastTime = now;
            if (zero) {
                tpsSmoothed = 0.0;
                actualTps.store(0, std::memory_order_relaxed);
                return;
            }
            double inst = ticks / elapsed;
            if (tpsSmoothed == 0.0) tpsSmoothed = inst;
            else tpsSmoothed = tpsSmoothed * 0.7 + inst * 0.3;
            long long v = (long long) (tpsSmoothed + 0.5);
            if (v < 0) v = 0;
            int maxInt = 2147483647;
            if (v > maxInt) v = maxInt;
            actualTps.store((int) v, std::memory_order_relaxed);
        }
    }

    void sleepInterruptible(int micros) {
        auto end = std::chrono::steady_clock::now() + std::chrono::microseconds(micros);
        while (!stopFlag.load(std::memory_order_relaxed) && !pauseReq.load(std::memory_order_relaxed)) {
            auto now = std::chrono::steady_clock::now();
            if (now >= end) break;
            int64_t remainUs = std::chrono::duration_cast<std::chrono::microseconds>(end - now).count();
            if (remainUs > 200) remainUs = 200;
            std::this_thread::sleep_for(std::chrono::microseconds(remainUs));
        }
    }

    void workerLoop() {
        tpsLastTime = std::chrono::steady_clock::now();
        tpsLastTicks = publishedTicks.load(std::memory_order_relaxed);
        int64_t nextTickNanos = 0;
        uint64_t localTicks = 0;

        while (!stopFlag.load(std::memory_order_relaxed)) {
            if (pauseReq.load(std::memory_order_acquire)) {
                safePoint.store(true, std::memory_order_release);
                while (pauseReq.load(std::memory_order_acquire) && !stopFlag.load(std::memory_order_relaxed)) {
                    std::this_thread::yield();
                }
                safePoint.store(false, std::memory_order_release);
                continue;
            }

            if (configDirty.exchange(false, std::memory_order_acq_rel)) {
                int64_t iv = intervalNanos.load(std::memory_order_relaxed);
                if (iv > 0) nextTickNanos = std::chrono::duration_cast<std::chrono::nanoseconds>(
                        std::chrono::steady_clock::now().time_since_epoch()).count() + iv;
            }

            bool run = running.load(std::memory_order_relaxed) && !paused.load(std::memory_order_relaxed);
            int64_t iv = intervalNanos.load(std::memory_order_relaxed);
            if (!run || iv == 0) {
                if (localTicks > 0) {
                    publishedTicks.fetch_add(localTicks, std::memory_order_relaxed);
                    tpsLastTicks = publishedTicks.load(std::memory_order_relaxed);
                    localTicks = 0;
                }
                publishTps(true);
                sleepInterruptible(200);
                continue;
            }

            if (iv < 0) {
                for (int outer = 0; outer < 32; outer++) {
                    if (pauseReq.load(std::memory_order_relaxed)) break;
                    for (int b = 0; b < 32; b++) {
                        simulateTick();
                        localTicks++;
                    }
                }
                if (localTicks > 0) {
                    publishedTicks.fetch_add(localTicks, std::memory_order_relaxed);
                    localTicks = 0;
                }
                publishTps(false);
                continue;
            }

            // limited speed scheduling
            auto now = std::chrono::steady_clock::now();
            int64_t nowNs = std::chrono::duration_cast<std::chrono::nanoseconds>(now.time_since_epoch()).count();
            if (nextTickNanos == 0) nextTickNanos = nowNs;
            int64_t wait = nextTickNanos - nowNs;
            if (wait > 2000000LL) {
                int64_t sleepUs = (wait - 1000000LL) / 1000LL;
                if (sleepUs > 200) sleepUs = 200;
                if (sleepUs > 0) sleepInterruptible((int) sleepUs);
            } else if (wait > 100000LL) {
                std::this_thread::yield();
            }
            if (pauseReq.load(std::memory_order_relaxed)) continue;
            nowNs = std::chrono::duration_cast<std::chrono::nanoseconds>(
                    std::chrono::steady_clock::now().time_since_epoch()).count();
            if (nowNs < nextTickNanos) continue;
            simulateTick();
            publishedTicks.fetch_add(1, std::memory_order_relaxed);
            publishTps(false);
            iv = intervalNanos.load(std::memory_order_relaxed);
            if (iv <= 0) {
                nextTickNanos = nowNs;
                continue;
            }
            nextTickNanos += iv;
            int64_t lateBy = nowNs - nextTickNanos;
            if (lateBy > iv * 2) nextTickNanos = nowNs + iv;
        }
    }

    void start() {
        paused.store(false, std::memory_order_relaxed);
        running.store(true, std::memory_order_relaxed);
        updateIntervalFromSpeed();
        configDirty.store(true, std::memory_order_release);
    }

    void pauseEngine() {
        paused.store(true, std::memory_order_relaxed);
        publishTps(true);
        actualTps.store(0, std::memory_order_relaxed);
        tpsSmoothed = 0.0;
        configDirty.store(true, std::memory_order_release);
    }

    void setUnlimited(bool u) {
        unlimited.store(u, std::memory_order_relaxed);
        updateIntervalFromSpeed();
        configDirty.store(true, std::memory_order_release);
    }

    void setSpeed(int s) {
        speed.store(s, std::memory_order_relaxed);
        updateIntervalFromSpeed();
        configDirty.store(true, std::memory_order_release);
    }

    void pauseForControl() {
        pauseReq.store(true, std::memory_order_release);
        while (!safePoint.load(std::memory_order_acquire)) {
            std::this_thread::yield();
        }
    }

    void resumeControl() {
        pauseReq.store(false, std::memory_order_release);
    }

    // Применяет накопленные переключения к мировым массивам (вызывается из syncWorld под паузой)
    void applyPendingSync() {
        for (int i = 0; i < syncListCount; i++) {
            int id = syncList[i];
            uint16_t st = cellState[id];
            if (st & SYNC_BIT) cellState[id] = (uint16_t) (st & ~SYNC_BIT);
            if ((st & KIND_MASK) != KIND_EMPTY) {
                int w = worldIndex[id];
                uint8_t s = (st & SIG_BIT) ? 1 : 0;
                worldSig[w] = s;
                worldState[w] = s;
            }
        }
        syncListCount = 0;
    }
};

Engine* fromHandle(jlong h) {
    return reinterpret_cast<Engine*>(h);
}

void copyFromJava(Engine* e, JNIEnv* env, jintArray types, jintArray dirs,
                  jbooleanArray signals, jbooleanArray states) {
    jint* t = env->GetIntArrayElements(types, nullptr);
    jint* d = env->GetIntArrayElements(dirs, nullptr);
    jboolean* s = env->GetBooleanArrayElements(signals, nullptr);
    jboolean* bs = env->GetBooleanArrayElements(states, nullptr);
    int n = e->capacity;
    for (int i = 0; i < n; i++) {
        e->gridType[i] = (uint8_t) t[i];
        e->gridDir[i] = (uint8_t) (d[i] & 3);
        e->worldSig[i] = s[i] ? 1 : 0;
        e->worldState[i] = bs[i] ? 1 : 0;
    }
    env->ReleaseIntArrayElements(types, t, JNI_ABORT);
    env->ReleaseIntArrayElements(dirs, d, JNI_ABORT);
    env->ReleaseBooleanArrayElements(signals, s, JNI_ABORT);
    env->ReleaseBooleanArrayElements(states, bs, JNI_ABORT);
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_com_app_core_NativeCore_create(
        JNIEnv* env, jclass, jint size, jint layers,
        jintArray types, jintArray dirs, jbooleanArray signals, jbooleanArray states,
        jint speed, jboolean unlimited,
        jint circuitCount, jintArray circuitMeta, jintArray circuitCells, jintArray circuitPorts,
        jlongArray circuitFastTables) {
    Engine* e = new Engine();
    e->initGeometry((int) size, (int) layers);
    copyFromJava(e, env, types, dirs, signals, states);
    if (circuitCount > 0 && circuitMeta && circuitCells && circuitPorts) {
        jint* meta = env->GetIntArrayElements(circuitMeta, nullptr);
        jint* codes = env->GetIntArrayElements(circuitCells, nullptr);
        jint* ports = env->GetIntArrayElements(circuitPorts, nullptr);
        jlong* fast = circuitFastTables ? env->GetLongArrayElements(circuitFastTables, nullptr) : nullptr;
        e->updateCircuits((int) circuitCount, meta, codes, ports,
                          fast ? reinterpret_cast<const int64_t*>(fast) : nullptr);
        if (fast) env->ReleaseLongArrayElements(circuitFastTables, fast, JNI_ABORT);
        env->ReleaseIntArrayElements(circuitMeta, meta, JNI_ABORT);
        env->ReleaseIntArrayElements(circuitCells, codes, JNI_ABORT);
        env->ReleaseIntArrayElements(circuitPorts, ports, JNI_ABORT);
    }
    e->speed.store((int) speed, std::memory_order_relaxed);
    e->unlimited.store(unlimited != 0, std::memory_order_relaxed);
    e->updateIntervalFromSpeed();
    // начальная пересборка под контролем (поток ещё не запущен)
    e->rebuild();
    e->tpsLastTime = std::chrono::steady_clock::now();
    e->tpsLastTicks = 0;
    e->worker = std::thread([e]() { e->workerLoop(); });
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT void JNICALL Java_com_app_core_NativeCore_destroy(JNIEnv*, jclass, jlong handle) {
    Engine* e = fromHandle(handle);
    if (!e) return;
    e->stopFlag.store(true, std::memory_order_release);
    e->pauseReq.store(false, std::memory_order_release);
    if (e->worker.joinable()) e->worker.join();
    delete e;
}

JNIEXPORT void JNICALL Java_com_app_core_NativeCore_rebuild(
        JNIEnv* env, jclass, jlong handle,
        jintArray types, jintArray dirs, jbooleanArray signals, jbooleanArray states,
        jint circuitCount, jintArray circuitMeta, jintArray circuitCells, jintArray circuitPorts,
        jlongArray circuitFastTables) {
    Engine* e = fromHandle(handle);
    if (!e) return;
    std::lock_guard<std::mutex> lk(e->controlMutex);
    e->pauseForControl();
    copyFromJava(e, env, types, dirs, signals, states);
    if (circuitCount > 0 && circuitMeta && circuitCells && circuitPorts) {
        jint* meta = env->GetIntArrayElements(circuitMeta, nullptr);
        jint* codes = env->GetIntArrayElements(circuitCells, nullptr);
        jint* ports = env->GetIntArrayElements(circuitPorts, nullptr);
        jlong* fast = circuitFastTables ? env->GetLongArrayElements(circuitFastTables, nullptr) : nullptr;
        e->updateCircuits((int) circuitCount, meta, codes, ports,
                          fast ? reinterpret_cast<const int64_t*>(fast) : nullptr);
        if (fast) env->ReleaseLongArrayElements(circuitFastTables, fast, JNI_ABORT);
        env->ReleaseIntArrayElements(circuitMeta, meta, JNI_ABORT);
        env->ReleaseIntArrayElements(circuitCells, codes, JNI_ABORT);
        env->ReleaseIntArrayElements(circuitPorts, ports, JNI_ABORT);
    } else {
        e->updateCircuits(0, nullptr, nullptr, nullptr, nullptr);
    }
    e->rebuild();
    e->resumeControl();
}

JNIEXPORT void JNICALL Java_com_app_core_NativeCore_cellChanged(
        JNIEnv*, jclass, jlong handle, jint layer, jint x, jint y,
        jint type, jint dir, jboolean sig, jboolean state) {
    Engine* e = fromHandle(handle);
    if (!e) return;
    std::lock_guard<std::mutex> lk(e->controlMutex);
    e->pauseForControl();
    int w = layer * e->layerSize + y * e->size + x;
    if (w >= 0 && w < e->capacity) {
        e->gridType[w] = (uint8_t) type;
        e->gridDir[w] = (uint8_t) (dir & 3);
        e->worldSig[w] = sig ? 1 : 0;
        e->worldState[w] = state ? 1 : 0;
        e->applyIncrementalEdit(w);
    }
    e->resumeControl();
}

JNIEXPORT void JNICALL Java_com_app_core_NativeCore_start(JNIEnv*, jclass, jlong handle) {
    Engine* e = fromHandle(handle);
    if (e) e->start();
}

JNIEXPORT void JNICALL Java_com_app_core_NativeCore_pause(JNIEnv*, jclass, jlong handle) {
    Engine* e = fromHandle(handle);
    if (e) e->pauseEngine();
}

JNIEXPORT void JNICALL Java_com_app_core_NativeCore_stop(JNIEnv*, jclass, jlong handle) {
    Engine* e = fromHandle(handle);
    if (!e) return;
    e->running.store(false, std::memory_order_relaxed);
    e->paused.store(false, std::memory_order_relaxed);
    e->publishTps(true);
    e->actualTps.store(0, std::memory_order_relaxed);
    e->configDirty.store(true, std::memory_order_release);
}

JNIEXPORT void JNICALL Java_com_app_core_NativeCore_setUnlimited(JNIEnv*, jclass, jlong handle, jboolean u) {
    Engine* e = fromHandle(handle);
    if (e) e->setUnlimited(u != 0);
}

JNIEXPORT void JNICALL Java_com_app_core_NativeCore_setSpeed(JNIEnv*, jclass, jlong handle, jint speed) {
    Engine* e = fromHandle(handle);
    if (e) e->setSpeed((int) speed);
}

JNIEXPORT void JNICALL Java_com_app_core_NativeCore_step(JNIEnv*, jclass, jlong handle) {
    Engine* e = fromHandle(handle);
    if (!e) return;
    std::lock_guard<std::mutex> lk(e->controlMutex);
    e->pauseForControl();
    e->simulateTick();
    e->publishedTicks.fetch_add(1, std::memory_order_relaxed);
    e->resumeControl();
}

JNIEXPORT jint JNICALL Java_com_app_core_NativeCore_getActualTps(JNIEnv*, jclass, jlong handle) {
    Engine* e = fromHandle(handle);
    return e ? e->actualTps.load(std::memory_order_relaxed) : 0;
}

JNIEXPORT jlong JNICALL Java_com_app_core_NativeCore_getPublishedTicks(JNIEnv*, jclass, jlong handle) {
    Engine* e = fromHandle(handle);
    return e ? (jlong) e->publishedTicks.load(std::memory_order_relaxed) : 0L;
}

JNIEXPORT jint JNICALL Java_com_app_core_NativeCore_getActiveCells(JNIEnv*, jclass, jlong handle) {
    Engine* e = fromHandle(handle);
    return e ? (jint) e->activeCellsCount : 0;
}

JNIEXPORT jlong JNICALL Java_com_app_core_NativeCore_getSignalRevision(JNIEnv*, jclass, jlong handle) {
    Engine* e = fromHandle(handle);
    return e ? (jlong) e->worldRevision.load(std::memory_order_relaxed) : 0L;
}

JNIEXPORT jint JNICALL Java_com_app_core_NativeCore_getCircuitSignalVersion(
        JNIEnv*, jclass, jlong handle, jint instanceId) {
    Engine* e = fromHandle(handle);
    if (!e) return -1;
    std::lock_guard<std::mutex> lk(e->controlMutex);
    for (CircuitRT* cr : e->circuits) {
        if (cr->id == (int) instanceId) return cr->signalVersion.load(std::memory_order_relaxed);
    }
    return -1;
}

JNIEXPORT jint JNICALL Java_com_app_core_NativeCore_syncCircuitSignals(
        JNIEnv* env, jclass, jlong handle, jint instanceId, jbooleanArray out) {
    Engine* e = fromHandle(handle);
    if (!e) return -1;
    std::lock_guard<std::mutex> lk(e->controlMutex);
    e->pauseForControl();
    CircuitRT* found = nullptr;
    for (CircuitRT* cr : e->circuits) {
        if (cr->id == (int) instanceId) {
            found = cr;
            break;
        }
    }
    int version = -1;
    if (found) {
        int n = found->n;
        jint outLen = env->GetArrayLength(out);
        if (outLen >= n) {
            if (found->fastActive) {
                std::vector<jboolean> tmp((size_t) n, 0);
                for (const CircuitRT::Port& p : found->ports) {
                    if (p.pinLocal >= 0 && p.pinLocal < n) {
                        tmp[(size_t) p.pinLocal] = (p.pinWorld >= 0 && p.pinWorld < e->capacity &&
                                e->worldSig[p.pinWorld] != 0) ? 1 : 0;
                    }
                }
                env->SetBooleanArrayRegion(out, 0, n, tmp.data());
            } else {
                env->SetBooleanArrayRegion(out, 0, n,
                        reinterpret_cast<const jboolean*>(found->signals.data()));
            }
            version = found->signalVersion.load(std::memory_order_relaxed);
        }
    }
    e->resumeControl();
    return version;
}

JNIEXPORT void JNICALL Java_com_app_core_NativeCore_syncWorld(
        JNIEnv* env, jclass, jlong handle, jbooleanArray sig, jbooleanArray state) {
    Engine* e = fromHandle(handle);
    if (!e) return;
    std::lock_guard<std::mutex> lk(e->controlMutex);
    e->pauseForControl();
    e->applyPendingSync();
    int n = e->capacity;
    env->SetBooleanArrayRegion(sig, 0, n, reinterpret_cast<const jboolean*>(e->worldSig.data()));
    env->SetBooleanArrayRegion(state, 0, n, reinterpret_cast<const jboolean*>(e->worldState.data()));
    e->resumeControl();
}

} // extern "C"
