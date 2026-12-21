package com.app.circuit;

import java.util.Arrays;

/**
 * Размещённый экземпляр схемы на карте: привязка к определению, позиция, слой, поворот.
 * Геометрия портов/клеток вычисляется лениво и не сериализуется.
 */
public class CircuitInstance {
    public int id;
    public CircuitDefinition def;
    public int x;
    public int y;
    public int layer;
    /** 0 = как в определении, 1 = 90° CW, 2 = 180°, 3 = 270° CW. */
    public int rotation;
    /** Зеркальное отражение по горизонтали (до поворота). */
    public boolean mirrored;

    // Fast mode: только на время текущей сессии, не сериализуется в карту.
    public transient volatile boolean fastEnabled;
    public transient volatile CircuitFastTable fastTable;
    /** Путевой режим для схем с циклом (не таблица истинности): схлопывает цепочки стрелок. */
    public transient volatile CircuitPathTable fastPath;
    public transient volatile int fastSignalVersion;
    public transient long fastInputMask;
    public transient boolean[] fastPreviewSignals;

    public void clearFastState() {
        fastEnabled = false;
        fastTable = null;
        fastPath = null;
        fastSignalVersion++;
        fastPreviewSignals = null;
    }

    /** Есть ли готовая таблица истинности (обычная предкомпиляция). */
    public boolean hasFastTable() {
        return fastTable != null && fastTable.def == def;
    }

    /** Есть ли путевой план для схемы с циклом. */
    public boolean hasFastPath() {
        return fastPath != null && fastPath.def == def;
    }

    private transient int fw;
    private transient int fh;
    private transient boolean geomReady;
    /** Индекс порта по смещению (oy * fw + ox), -1 если не порт. */
    private transient int[] portIndexAtOffset;
    private transient int[] portOffX;
    private transient int[] portOffY;
    /** def-клетка (cy * defW + cx) -> индекс смещения (oy * fw + ox). */
    private transient int[] defCellToOffsetIdx;
    /** def-клетка -> индекс порта или -1. */
    private transient int[] defCellPortIdx;

    public CircuitInstance() {
    }

    public CircuitInstance(int id, CircuitDefinition def, int x, int y, int layer, int rotation) {
        this(id, def, x, y, layer, rotation, false);
    }

    public CircuitInstance(int id, CircuitDefinition def, int x, int y, int layer, int rotation, boolean mirrored) {
        this.id = id;
        this.def = def;
        this.x = x;
        this.y = y;
        this.layer = layer;
        this.rotation = ((rotation % 4) + 4) % 4;
        this.mirrored = mirrored;
    }

    public static int rotateCellX(int cx, int cy, int defW, int defH, int rot) {
        switch (((rot % 4) + 4) % 4) {
            case 1: return defH - 1 - cy;
            case 2: return defW - 1 - cx;
            case 3: return cy;
            default: return cx;
        }
    }

    public static int rotateCellY(int cx, int cy, int defW, int defH, int rot) {
        switch (((rot % 4) + 4) % 4) {
            case 1: return cx;
            case 2: return defH - 1 - cy;
            case 3: return defW - 1 - cx;
            default: return cy;
        }
    }

    public static Side rotateSide(Side s, int rot) {
        return s.rotateCW(rot);
    }

    /** Ориентация «зеркало по X (до поворота) + поворот по часовой». */
    public static int orientCellX(int cx, int cy, int defW, int defH, int rot, boolean mirrored) {
        int mx = mirrored ? defW - 1 - cx : cx;
        return rotateCellX(mx, cy, defW, defH, rot);
    }

    public static int orientCellY(int cx, int cy, int defW, int defH, int rot, boolean mirrored) {
        int mx = mirrored ? defW - 1 - cx : cx;
        return rotateCellY(mx, cy, defW, defH, rot);
    }

    public static Side orientSide(Side s, int rot, boolean mirrored) {
        Side ms = s;
        if (mirrored) {
            if (s == Side.LEFT) ms = Side.RIGHT;
            else if (s == Side.RIGHT) ms = Side.LEFT;
        }
        return rotateSide(ms, rot);
    }

    public static int footprintWidth(CircuitDefinition def, int rotation) {
        return (rotation & 1) == 0 ? def.getBlockWidth() : def.getBlockHeight();
    }

    public static int footprintHeight(CircuitDefinition def, int rotation) {
        return (rotation & 1) == 0 ? def.getBlockHeight() : def.getBlockWidth();
    }

    public void initGeometry() {
        if (geomReady) return;
        geomReady = true;
        int defW = def.getBlockWidth();
        int defH = def.getBlockHeight();
        int r = ((rotation % 4) + 4) % 4;
        rotation = r;
        boolean mir = mirrored;
        fw = (r & 1) == 0 ? defW : defH;
        fh = (r & 1) == 0 ? defH : defW;

        portIndexAtOffset = new int[fw * fh];
        Arrays.fill(portIndexAtOffset, -1);
        defCellToOffsetIdx = new int[defW * defH];
        defCellPortIdx = new int[defW * defH];
        Arrays.fill(defCellPortIdx, -1);

        for (int cy = 0; cy < defH; cy++) {
            for (int cx = 0; cx < defW; cx++) {
                int ox = orientCellX(cx, cy, defW, defH, r, mir);
                int oy = orientCellY(cx, cy, defW, defH, r, mir);
                defCellToOffsetIdx[cy * defW + cx] = oy * fw + ox;
            }
        }

        int n = def.ports == null ? 0 : def.ports.size();
        portOffX = new int[n];
        portOffY = new int[n];
        for (int i = 0; i < n; i++) {
            Port p = def.ports.get(i);
            int bx = def.portBlockX(p);
            int by = def.portBlockY(p);
            int ox = orientCellX(bx, by, defW, defH, r, mir);
            int oy = orientCellY(bx, by, defW, defH, r, mir);
            portOffX[i] = ox;
            portOffY[i] = oy;
            portIndexAtOffset[oy * fw + ox] = i;
            defCellPortIdx[by * defW + bx] = i;
        }
    }

    public int getWidth() {
        initGeometry();
        return fw;
    }

    public int getHeight() {
        initGeometry();
        return fh;
    }

    public int getPortOffsetX(int portIndex) {
        initGeometry();
        return portOffX[portIndex];
    }

    public int getPortOffsetY(int portIndex) {
        initGeometry();
        return portOffY[portIndex];
    }

    /** Индекс порта в клетке блока (смещение от левого верхнего угла), -1 если не порт. */
    public int getPortIndexAtOffset(int ox, int oy) {
        initGeometry();
        if (ox < 0 || oy < 0 || ox >= fw || oy >= fh) return -1;
        return portIndexAtOffset[oy * fw + ox];
    }

    public int getDefCellOffsetIndex(int defCellIdx) {
        initGeometry();
        return defCellToOffsetIdx[defCellIdx];
    }

    public int getDefCellPortIndex(int defCellIdx) {
        initGeometry();
        return defCellPortIdx[defCellIdx];
    }

    public int getPortWorldX(int portIndex) {
        return x + getPortOffsetX(portIndex);
    }

    public int getPortWorldY(int portIndex) {
        return y + getPortOffsetY(portIndex);
    }

    /** Сторона порта с учётом поворота экземпляра. */
    public Side getPortWorldSide(int portIndex) {
        return orientSide(def.ports.get(portIndex).side, rotation, mirrored);
    }
}
