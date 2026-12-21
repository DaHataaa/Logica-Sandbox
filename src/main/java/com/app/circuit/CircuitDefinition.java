package com.app.circuit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Определение интегральной схемы (снимок области мира + порты + подпись).
 * Хранится в библиотеке (data/circuits/*.logiccircuit) и встраивается в карту
 * для каждого размещённого экземпляра.
 */
public class CircuitDefinition {
    public int format = 1;
    public String id = "";
    public String name = "";
    public String description = "";
    public String label = "";
    public int width;
    public int height;
    /** Главный слой (слой 1): на нём всегда находятся порты. */
    public String[][] blocks;
    /** Количество слоёв схемы (1 = обычная однослойная). */
    public int layerCount = 1;
    /** Дополнительные слои 2..N (индекс 0 = слой 2, ...). */
    public String[][][] extraLayers = new String[0][][];
    public List<Port> ports = new ArrayList<>();
    /** Показывать номера битов на шинах вместо общей подписи [MSB:LSB]. */
    public boolean busNumbersExpanded = false;

    private transient int cachedW = -1;
    private transient int cachedH = -1;

    public CircuitDefinition() {
    }

    public void invalidateGeometry() {
        cachedW = -1;
        cachedH = -1;
    }

    /** Пересчитывает шины по геометрии портов (сохраняет уже заданные имена шин). */
    public void normalizeBuses() {
        if (ports == null || blocks == null || width <= 0 || height <= 0) return;
        CircuitBuses.apply(ports, getLayerBlocks(0), width, height);
    }

    public List<Port> portsOnSide(Side side) {
        List<Port> list = new ArrayList<>();
        if (ports == null) return list;
        for (Port p : ports) {
            if (p != null && p.side == side) list.add(p);
        }
        list.sort(Comparator.comparingInt((Port p) -> p.order));
        return list;
    }

    public int countOnSide(Side side) {
        int n = 0;
        if (ports == null) return 0;
        for (Port p : ports) if (p != null && p.side == side) n++;
        return n;
    }

    public boolean hasKindOnSide(Side side, Port.Kind kind) {
        if (ports == null) return false;
        for (Port p : ports) {
            if (p != null && p.side == side && p.kind == kind) return true;
        }
        return false;
    }

    public int countKind(Port.Kind kind) {
        int n = 0;
        if (ports == null) return 0;
        for (Port p : ports) if (p != null && p.kind == kind) n++;
        return n;
    }

    private void ensureGeometry() {
        if (cachedW > 0 && cachedH > 0) return;
        int nTop = countOnSide(Side.TOP);
        int nRight = countOnSide(Side.RIGHT);
        int nBottom = countOnSide(Side.BOTTOM);
        int nLeft = countOnSide(Side.LEFT);

        int w = Math.max(Math.max(nTop, nBottom) + 2, 3);
        int h = Math.max(Math.max(nLeft, nRight) + 2, 3);

        if (label != null && !label.isEmpty()) {
            int need = (int) Math.ceil(label.length() * 0.62) + 2;
            if (need > w) w = need;
        }
        cachedW = w;
        cachedH = h;
    }

    /** Ширина блока в клетках мира. */
    public int getBlockWidth() {
        ensureGeometry();
        return cachedW;
    }

    /** Высота блока в клетках мира. */
    public int getBlockHeight() {
        ensureGeometry();
        return cachedH;
    }

    /**
     * Позиция порта на стороне. Сначала ищем по ссылке, затем по координатам в снимке (x, y):
     * в UI мастера часто передаются копии портов из другого списка, и поиск только по ссылке
     * ошибочно возвращал позицию первого порта на стороне.
     */
    private int indexOnSide(List<Port> list, Port p) {
        int idx = list.indexOf(p);
        if (idx >= 0) return idx;
        for (int i = 0; i < list.size(); i++) {
            Port q = list.get(i);
            if (q != null && q.x == p.x && q.y == p.y) return i;
        }
        return -1;
    }

    /** X клетки порта в системе координат блока (без поворота). */
    public int portBlockX(Port p) {
        if (p == null) return 0;
        ensureGeometry();
        if (p.side == Side.TOP || p.side == Side.BOTTOM) {
            List<Port> list = portsOnSide(p.side);
            int idx = indexOnSide(list, p);
            if (idx < 0) idx = 0;
            int n = list.size();
            int start = 1 + ((cachedW - 2) - n) / 2;
            return start + idx;
        }
        return p.side == Side.LEFT ? 0 : cachedW - 1;
    }

    /** Y клетки порта в системе координат блока (без поворота). */
    public int portBlockY(Port p) {
        if (p == null) return 0;
        ensureGeometry();
        if (p.side == Side.LEFT || p.side == Side.RIGHT) {
            List<Port> list = portsOnSide(p.side);
            int idx = indexOnSide(list, p);
            if (idx < 0) idx = 0;
            int n = list.size();
            int start = 1 + ((cachedH - 2) - n) / 2;
            return start + idx;
        }
        return p.side == Side.TOP ? 0 : cachedH - 1;
    }

    /** Является ли клетка блока (в ориентации определения) клеткой порта. */
    public boolean isPortBlockCell(int cx, int cy) {
        if (ports == null) return false;
        for (Port p : ports) {
            if (p == null) continue;
            if (portBlockX(p) == cx && portBlockY(p) == cy) return true;
        }
        return false;
    }

    public int getLayerCount() {
        int n = 1;
        if (extraLayers != null) n = Math.max(n, extraLayers.length + 1);
        if (layerCount > n) n = layerCount;
        return n;
    }

    /** Блоки слоя: 0 — главный, 1.. — дополнительные. */
    public String[][] getLayerBlocks(int layer) {
        if (layer <= 0) return blocks;
        if (extraLayers != null && layer - 1 < extraLayers.length) return extraLayers[layer - 1];
        return null;
    }

    private String[][] copyLayer(String[][] src) {
        String[][] out = new String[height][width];
        if (src != null) {
            for (int y = 0; y < height; y++) {
                if (y < src.length && src[y] != null) {
                    System.arraycopy(src[y], 0, out[y], 0, Math.min(width, src[y].length));
                }
            }
        }
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (out[y][x] == null) out[y][x] = "0";
            }
        }
        return out;
    }

    public CircuitDefinition copy() {
        CircuitDefinition d = new CircuitDefinition();
        d.format = format;
        d.id = id;
        d.name = name;
        d.description = description == null ? "" : description;
        d.label = label;
        d.width = width;
        d.height = height;
        int lc = getLayerCount();
        d.layerCount = lc;
        d.blocks = copyLayer(blocks);
        d.extraLayers = new String[Math.max(0, lc - 1)][][];
        for (int l = 1; l < lc; l++) {
            d.extraLayers[l - 1] = copyLayer(getLayerBlocks(l));
        }
        d.ports = new ArrayList<>();
        if (ports != null) {
            for (Port p : ports) if (p != null) d.ports.add(p.copy());
        }
        d.busNumbersExpanded = busNumbersExpanded;
        d.invalidateGeometry();
        return d;
    }
}
