package com.app.graphics;

import com.app.Config;
import com.app.circuit.CircuitDefinition;
import com.app.circuit.CircuitInstance;
import com.app.circuit.CircuitRenderer;
import com.app.core.Direction;
import com.app.core.World;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public class GridRenderer {
    private final World world;
    private final Camera camera;
    private final SpriteManager spriteManager;
    private final ColorConfig colors;
    private final int baseCellSize;
    private final int worldSizeCells;

    private Canvas canvas;
    private GraphicsContext gc;

    // <<< TINY: при cellScreenSize <= этого значения спрайты не рисуем —
    // вместо спрайтов рисуем квадрат по центру клетки со стороной в половину клетки
    private static final int TINY_CELL_THRESHOLD = 5;

    // ===== Кадровый буфер: клетки + сетка рисуются в int[] и выводятся одним drawImage =====
    private int[] frame = new int[0];
    private WritableImage frameImage;
    private PixelWriter framePixelWriter;
    private int frameW = 0, frameH = 0;
    private boolean frameDirty = true;
    private int lastFrameRevision = -1;
    private int lastFrameLayer = -1;
    private int lastFrameW = 0, lastFrameH = 0;
    private double lastFrameCamX = Double.NaN, lastFrameCamY = Double.NaN, lastFrameCamZoom = Double.NaN;
    private int bgArgb, signalArgb, gridArgb;
    private int[] screenXs = new int[0];
    private int[] screenYs = new int[0];

    // Кэш готовых непрозрачных тайлов клеток: (cellSize) -> (type, dir, lit) -> int[cellSize^2]
    private static final int TILE_SLOTS = 11 * 4 * 2;
    private static final int TILE_CACHE_MAX_SETS = 32;
    private static final long TILE_CACHE_MAX_PIXELS = 6_000_000L;

    private static final class CellTileSet {
        final int[][] tiles = new int[TILE_SLOTS][];
        long pixels = 0;
    }

    private final java.util.LinkedHashMap<Integer, CellTileSet> tileCache =
            new java.util.LinkedHashMap<>(16, 0.75f, true);
    private long tileCachePixels = 0;
    private final Map<String, Integer> blockArgbCache = new HashMap<>();

    // Кэш WritableImage ДЛЯ drawSprite (по идентичности int[])
    private static final int SPRITE_ARRAY_CACHE_MAX = 256;
    private final IdentityHashMap<int[], WritableImage> spriteArrayImageCache = new IdentityHashMap<>();

    // КЭШ ЦВЕТОВ
    private Color bgColor;
    private Color signalOnColor;
    private Color gridColor;
    private Color textColor;
    // КЭШ ШРИФТА
    private Font textFont;
    private double textFontSize = -1;

    // Интегральные схемы
    private int circuitPreviewMinPx = 384;
    private java.util.function.IntFunction<boolean[]> circuitSignalsProvider;
    private java.util.function.IntFunction<Integer> circuitSignalVersionProvider;

    // Кэш растрового превью внутренней схемы (по одному изображению на экземпляр)
    private static final int PREVIEW_IMG_MAX_DIM = 1024;
    private static final long PREVIEW_IMG_MAX_PIXELS = 700_000L;
    private static final int PREVIEW_CACHE_MAX_ENTRIES = 24;
    private static final long PREVIEW_CACHE_MAX_TOTAL_PIXELS = 6_000_000L;

    private static final class CircuitPreviewEntry {
        final CircuitDefinition def;
        final int w, h;
        final int rotation;
        final boolean mirrored;
        final int version;
        final WritableImage image;

        CircuitPreviewEntry(CircuitDefinition def, int w, int h, int rotation, boolean mirrored,
                            int version, WritableImage image) {
            this.def = def;
            this.w = w;
            this.h = h;
            this.rotation = rotation;
            this.mirrored = mirrored;
            this.version = version;
            this.image = image;
        }
    }

    private final java.util.LinkedHashMap<Integer, CircuitPreviewEntry> circuitPreviewCache =
            new java.util.LinkedHashMap<>(16, 0.75f, true);
    private long circuitPreviewCachePixels = 0;

    // Кэш списка схем и максимальной длины текста на слой (не пересчитываем каждый кадр)
    private List<CircuitInstance> cachedCircuits = java.util.Collections.emptyList();
    private int cachedCircuitsRevision = -1;
    private int[] maxTextCellsCache;
    private int maxTextCellsRevision = -1;

    // id → имя (совпадает с TYPE_* в World)
    private static final String[] TYPE_NAMES = {
            "0",       // TYPE_EMPTY
            "arrow",   // TYPE_ARROW
            "and",     // TYPE_AND
            "or",      // TYPE_OR
            "xor",     // TYPE_XOR
            "not",     // TYPE_NOT
            "bridge",  // TYPE_BRIDGE
            "power",   // TYPE_POWER
            "getter",  // TYPE_GETTER
            "peg",     // TYPE_PEG
            "text"     // TYPE_TEXT
    };

    // dirIndex (0=u,1=r,2=d,3=l) → Direction
    private static final Direction[] DIR_BY_INDEX = {
            Direction.UP, Direction.RIGHT, Direction.DOWN, Direction.LEFT
    };

    public GridRenderer(World world, Camera camera) {
        this.world = world;
        this.camera = camera;
        this.spriteManager = SpriteManager.getInstance();
        this.colors = spriteManager.getColors();
        this.baseCellSize = spriteManager.getBaseSize();
        this.worldSizeCells = world.getSize();

        this.canvas = new Canvas(800, 600);
        this.gc = canvas.getGraphicsContext2D();

        canvas.setStyle("-fx-scale-shape: false;");

        refreshColorCache();

        canvas.widthProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal.intValue() > 0) {
                camera.setViewportSize(newVal.intValue(), (int) canvas.getHeight());
                render();
            }
        });
        canvas.heightProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal.intValue() > 0) {
                camera.setViewportSize((int) canvas.getWidth(), newVal.intValue());
                render();
            }
        });
    }

    public void refreshColorCache() {
        this.bgColor = Color.web(colors.getBackground());
        this.signalOnColor = Color.web(colors.getSignalOn());
        this.gridColor = Color.web(colors.getGrid());
        this.textColor = Color.web(colors.getText());
        this.bgArgb = toArgb(bgColor);
        this.signalArgb = toArgb(signalOnColor);
        this.gridArgb = toArgb(gridColor);
        this.blockArgbCache.clear();
        this.tileCache.clear();
        this.tileCachePixels = 0;
        this.textFont = null;
        this.textFontSize = -1;
        this.circuitPreviewMinPx = Config.getInstance().getCircuitPreviewMinPx();
        this.spriteArrayImageCache.clear();
        this.circuitPreviewCache.clear();
        this.circuitPreviewCachePixels = 0;
        this.maxTextCellsCache = null;
        this.maxTextCellsRevision = -1;
        this.frameDirty = true;
    }

    private static int toArgb(Color c) {
        int a = (int) Math.round(c.getOpacity() * 255.0);
        int r = (int) Math.round(c.getRed() * 255.0);
        int g = (int) Math.round(c.getGreen() * 255.0);
        int b = (int) Math.round(c.getBlue() * 255.0);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /** Источник живых сигналов внутренних схем (обычно SimulationEngine::getCircuitSignals). */
    public void setCircuitSignalsProvider(java.util.function.IntFunction<boolean[]> provider) {
        this.circuitSignalsProvider = provider;
    }

    /** Источник версии состояния сигналов схем (обычно SimulationEngine::getCircuitSignalVersion). */
    public void setCircuitSignalVersionProvider(java.util.function.IntFunction<Integer> provider) {
        this.circuitSignalVersionProvider = provider;
    }

    public void clearSpriteArrayCache() {
        spriteArrayImageCache.clear();
    }

    private int getBlockArgb(String name) {
        Integer cached = blockArgbCache.get(name);
        if (cached != null) return cached;
        Color c;
        try {
            c = Color.web(colors.getColorForBlock(name));
        } catch (Exception e) {
            c = gridColor;
        }
        int argb = toArgb(c);
        blockArgbCache.put(name, argb);
        return argb;
    }

    private Font getTextFont(double size) {
        if (textFont == null || Math.abs(textFontSize - size) > 0.01) {
            textFont = Font.font("Monospaced", FontWeight.BOLD, size);
            textFontSize = size;
        }
        return textFont;
    }

    /** Сброс кэшей изображений (например, при смене текстурпака). */
    public void clearImageCaches() {
        tileCache.clear();
        tileCachePixels = 0;
        spriteArrayImageCache.clear();
        circuitPreviewCache.clear();
        circuitPreviewCachePixels = 0;
        frameDirty = true;
    }

    // ============================================================
    // Тайлы клеток
    // ============================================================

    private CellTileSet getTileSet(int cellSize) {
        CellTileSet set = tileCache.get(cellSize);
        if (set == null) {
            set = new CellTileSet();
            tileCache.put(cellSize, set);
        }
        return set;
    }

    private int[] getTile(CellTileSet set, int typeId, int dirIdx, int cellSize, boolean lit) {
        int slot = ((typeId * 4) + (dirIdx & 3)) * 2 + (lit ? 1 : 0);
        if (slot < 0 || slot >= TILE_SLOTS) slot = 0;
        int[] tile = set.tiles[slot];
        if (tile != null) return tile;

        tile = buildTile(typeId, dirIdx, cellSize, lit);
        set.tiles[slot] = tile;
        long px = (long) cellSize * cellSize;
        set.pixels += px;
        tileCachePixels += px;
        trimTileCache(cellSize);
        return tile;
    }

    private void trimTileCache(int keepCellSize) {
        while (tileCache.size() > TILE_CACHE_MAX_SETS || tileCachePixels > TILE_CACHE_MAX_PIXELS) {
            java.util.Iterator<Map.Entry<Integer, CellTileSet>> it = tileCache.entrySet().iterator();
            if (!it.hasNext()) break;
            Map.Entry<Integer, CellTileSet> eldest = it.next();
            if (eldest.getKey() == keepCellSize && tileCache.size() == 1) break;
            tileCachePixels -= eldest.getValue().pixels;
            it.remove();
        }
    }

    private int[] buildTile(int typeId, int dirIdx, int cellSize, boolean lit) {
        int[] tile = new int[cellSize * cellSize];
        Arrays.fill(tile, lit ? signalArgb : bgArgb);
        String blockName = (typeId >= 0 && typeId < TYPE_NAMES.length) ? TYPE_NAMES[typeId] : "0";

        if (cellSize <= TINY_CELL_THRESHOLD) {
            int dotSize = Math.max(1, cellSize / 2);
            int off = (cellSize - dotSize) / 2;
            int col = getBlockArgb(blockName);
            for (int y = 0; y < dotSize; y++) {
                int row = (off + y) * cellSize + off;
                for (int x = 0; x < dotSize; x++) tile[row + x] = col;
            }
            return tile;
        }

        Direction spriteDir = DIR_BY_INDEX[dirIdx & 3];
        int[] sprite = spriteManager.getSpriteWithDirection(blockName, cellSize, spriteDir, false);
        if (sprite != null && sprite.length == cellSize * cellSize) {
            for (int i = 0; i < tile.length; i++) {
                int c = sprite[i];
                int a = (c >>> 24) & 0xFF;
                if (a == 0) continue;
                if (a == 255) {
                    tile[i] = c;
                } else {
                    int bg = tile[i];
                    int r = (((c >> 16) & 0xFF) * a + ((bg >> 16) & 0xFF) * (255 - a)) / 255;
                    int g = (((c >> 8) & 0xFF) * a + ((bg >> 8) & 0xFF) * (255 - a)) / 255;
                    int b = ((c & 0xFF) * a + (bg & 0xFF) * (255 - a)) / 255;
                    tile[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            }
        }
        return tile;
    }

    // ============================================================
    // Кадровый буфер и базовый проход (клетки + сигналы + сетка)
    // ============================================================

    private void ensureFrame(int cw, int ch) {
        if (frameW == cw && frameH == ch && frameImage != null) return;
        frameW = cw;
        frameH = ch;
        frame = new int[cw * ch];
        frameImage = new WritableImage(cw, ch);
        framePixelWriter = frameImage.getPixelWriter();
        frameDirty = true;
    }

    public void render() {
        double cwD = canvas.getWidth();
        double chD = canvas.getHeight();
        if (cwD <= 0 || chD <= 0) return;
        int cw = (int) Math.ceil(cwD);
        int ch = (int) Math.ceil(chD);
        ensureFrame(cw, ch);

        // Непрерывный размер клетки: во время плавного зума он дробный, в покое — целое число px.
        double cellPx = camera.getZoom() * baseCellSize;
        int tileCell = Math.max(1, (int) Math.round(cellPx));
        int currentLayer = world.getCurrentLayer();
        int revision = world.getRenderRevision();
        double camX = camera.getX(), camY = camera.getY(), camZoom = camera.getZoom();

        boolean same = !frameDirty && lastFrameW == cw && lastFrameH == ch
                && lastFrameRevision == revision && lastFrameLayer == currentLayer
                && lastFrameCamX == camX && lastFrameCamY == camY && lastFrameCamZoom == camZoom;
        if (!same) {
            buildBaseFrame(cw, ch, currentLayer, cellPx, tileCell);
            framePixelWriter.setPixels(0, 0, cw, ch, PixelFormat.getIntArgbInstance(), frame, 0, cw);
            lastFrameW = cw;
            lastFrameH = ch;
            lastFrameRevision = revision;
            lastFrameLayer = currentLayer;
            lastFrameCamX = camX;
            lastFrameCamY = camY;
            lastFrameCamZoom = camZoom;
            frameDirty = false;
        }

        // Один вывод готового кадра на Canvas
        gc.drawImage(frameImage, 0, 0);

        // Схемы и текст — поверх базового кадра
        renderCircuits(currentLayer, cellPx);
        int startX = Math.max(0, camera.getVisibleStartX(worldSizeCells));
        int startY = Math.max(0, camera.getVisibleStartY(worldSizeCells));
        int endX = Math.min(worldSizeCells, camera.getVisibleEndX(worldSizeCells));
        int endY = Math.min(worldSizeCells, camera.getVisibleEndY(worldSizeCells));
        renderTextBlocks(currentLayer, startX, startY, endX, endY, cellPx);
    }

    private void buildBaseFrame(int cw, int ch, int layer, double cellPx, int tileCell) {
        Arrays.fill(frame, bgArgb);

        int startX = Math.max(0, camera.getVisibleStartX(worldSizeCells));
        int startY = Math.max(0, camera.getVisibleStartY(worldSizeCells));
        int endX = Math.min(worldSizeCells, camera.getVisibleEndX(worldSizeCells));
        int endY = Math.min(worldSizeCells, camera.getVisibleEndY(worldSizeCells));
        int cols = endX - startX;
        int rows = endY - startY;
        if (cols <= 0 || rows <= 0) return;

        if (screenXs.length < cols + 1) screenXs = new int[cols + 1];
        if (screenYs.length < rows + 1) screenYs = new int[rows + 1];
        // Границы клеток считаем от мировых координат и округляем каждую отдельно:
        // при дробном зуме соседние клетки отличаются шириной на 1 px, но общие границы
        // совпадают — щелей и перекрытий нет, а масштаб меняется непрерывно и плавно.
        for (int i = 0; i <= cols; i++) {
            screenXs[i] = (int) Math.round(camera.worldToScreenX((startX + i) * baseCellSize));
        }
        for (int j = 0; j <= rows; j++) {
            screenYs[j] = (int) Math.round(camera.worldToScreenY((startY + j) * baseCellSize));
        }

        int layerOffset = layer * world.sizeSq;
        boolean[] signals = world.getSignalsArray();
        int[] blockTypes = world.blockTypes;
        int[] blockDirs = world.blockDirs;
        CellTileSet tileSet = getTileSet(tileCell);
        for (int y = startY; y < endY; y++) {
            int iy = screenYs[y - startY];
            int ih = screenYs[y - startY + 1] - iy;
            if (ih <= 0) continue;
            int rowStart = layerOffset + y * worldSizeCells;
            for (int x = startX; x < endX; x++) {
                int idx = rowStart + x;
                int typeId = blockTypes[idx];
                if (typeId == World.TYPE_EMPTY || typeId == World.TYPE_CIRCUIT) continue;
                int ix = screenXs[x - startX];
                int iw = screenXs[x - startX + 1] - ix;
                if (iw <= 0) continue;
                int dirIdx = blockDirs[idx] & 3;
                int[] tile = getTile(tileSet, typeId, dirIdx, tileCell, signals[idx]);
                blitTile(tile, tileCell, ix, iy, iw, ih, cw, ch);
            }
        }
        drawGridLines(cols, rows, tileCell, cw, ch);
    }

    // Кэш отображения dst→src для nearest-neighbor масштабирования тайла при дробном зуме
    private int[] scaleMapX = new int[0];
    private int[] scaleMapY = new int[0];
    private int scaleMapTile = -1, scaleMapW = -1, scaleMapH = -1;

    private void ensureScaleMaps(int tileSize, int dw, int dh) {
        if (scaleMapTile == tileSize && scaleMapW == dw && scaleMapH == dh) return;
        if (scaleMapX.length < dw) scaleMapX = new int[dw];
        if (scaleMapY.length < dh) scaleMapY = new int[dh];
        for (int i = 0; i < dw; i++) scaleMapX[i] = (i * tileSize) / dw;
        for (int j = 0; j < dh; j++) scaleMapY[j] = (j * tileSize) / dh;
        scaleMapTile = tileSize;
        scaleMapW = dw;
        scaleMapH = dh;
    }

    private void blitTile(int[] tile, int tileSize, int dx, int dy, int dw, int dh, int cw, int ch) {
        if (tile == null || dw <= 0 || dh <= 0) return;
        if (dw == tileSize && dh == tileSize) {
            // Быстрый путь: клетка целиком в кадре и масштаб целочисленный (в покое всегда так)
            if (dx >= 0 && dy >= 0 && dx + tileSize <= cw && dy + tileSize <= ch) {
                int src = 0;
                int dst = dy * cw + dx;
                if (tileSize <= 5) {
                    // Мелкие клетки: без накладных расходов System.arraycopy на каждую строку
                    for (int row = 0; row < tileSize; row++) {
                        for (int col = 0; col < tileSize; col++) {
                            frame[dst + col] = tile[src + col];
                        }
                        src += tileSize;
                        dst += cw;
                    }
                    return;
                }
                for (int row = 0; row < tileSize; row++, src += tileSize, dst += cw) {
                    System.arraycopy(tile, src, frame, dst, tileSize);
                }
                return;
            }
            int sx = 0, sy = 0, w = tileSize, h = tileSize;
            if (dx < 0) { sx = -dx; w += dx; dx = 0; }
            if (dy < 0) { sy = -dy; h += dy; dy = 0; }
            if (dx + w > cw) w = cw - dx;
            if (dy + h > ch) h = ch - dy;
            if (w <= 0 || h <= 0) return;
            for (int row = 0; row < h; row++) {
                System.arraycopy(tile, (sy + row) * tileSize + sx, frame, (dy + row) * cw + dx, w);
            }
            return;
        }
        // Дробный зум: клетка шире/уже кэшированного тайла на 1 px — nearest-neighbor без размытия.
        ensureScaleMaps(tileSize, dw, dh);
        int x0 = Math.max(0, dx), y0 = Math.max(0, dy);
        int x1 = Math.min(cw, dx + dw), y1 = Math.min(ch, dy + dh);
        if (x0 >= x1 || y0 >= y1) return;
        for (int y = y0; y < y1; y++) {
            int srcRow = scaleMapY[y - dy] * tileSize;
            int dstRow = y * cw;
            for (int x = x0; x < x1; x++) {
                frame[dstRow + x] = tile[srcRow + scaleMapX[x - dx]];
            }
        }
    }

    private void drawGridLines(int cols, int rows, int cellScreenSize, int cw, int ch) {
        int x0 = screenXs[0], x1 = screenXs[cols];
        int y0 = screenYs[0], y1 = screenYs[rows];
        int xa = Math.max(0, Math.min(x0, x1));
        int xb = Math.min(cw - 1, Math.max(x0, x1));
        int ya = Math.max(0, Math.min(y0, y1));
        int yb = Math.min(ch - 1, Math.max(y0, y1));
        if (cellScreenSize >= 10) {
            if (ya <= yb) {
                for (int i = 0; i <= cols; i++) {
                    int x = screenXs[i];
                    if (x < 0 || x >= cw) continue;
                    for (int y = ya; y <= yb; y++) frame[y * cw + x] = gridArgb;
                }
            }
            if (xa <= xb) {
                for (int j = 0; j <= rows; j++) {
                    int y = screenYs[j];
                    if (y < 0 || y >= ch) continue;
                    int row = y * cw;
                    for (int x = xa; x <= xb; x++) frame[row + x] = gridArgb;
                }
            }
        } else {
            if (ya <= yb && xa <= xb) {
                int rowA = ya * cw, rowB = yb * cw;
                for (int x = xa; x <= xb; x++) {
                    frame[rowA + x] = gridArgb;
                    frame[rowB + x] = gridArgb;
                }
            }
            if (xa <= xb && ya <= yb) {
                for (int y = ya; y <= yb; y++) {
                    frame[y * cw + xa] = gridArgb;
                    frame[y * cw + xb] = gridArgb;
                }
            }
        }
    }
    private List<CircuitInstance> getCircuitsForRender() {
        int rev = world.getCircuitsRevision();
        if (rev == cachedCircuitsRevision) return cachedCircuits;

        cachedCircuits = world.getCircuitsSnapshot();
        cachedCircuitsRevision = rev;
        if (cachedCircuits.isEmpty()) {
            circuitPreviewCache.clear();
            circuitPreviewCachePixels = 0;
            return cachedCircuits;
        }

        // Убираем из кэша превью экземпляры, которых больше нет в мире (только при изменении списка)
        java.util.HashSet<Integer> alive = new java.util.HashSet<>();
        for (CircuitInstance ci : cachedCircuits) alive.add(ci.id);
        java.util.Iterator<java.util.Map.Entry<Integer, CircuitPreviewEntry>> it =
                circuitPreviewCache.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<Integer, CircuitPreviewEntry> en = it.next();
            if (!alive.contains(en.getKey())) {
                circuitPreviewCachePixels -= (long) en.getValue().w * en.getValue().h;
                it.remove();
            }
        }
        return cachedCircuits;
    }

    public void invalidateCircuitPreviews() {
        circuitPreviewCache.clear();
        circuitPreviewCachePixels = 0;
        frameDirty = true;
    }

    private void renderCircuits(int layer, double cellScreenSize) {
        List<CircuitInstance> insts = getCircuitsForRender();
        if (insts.isEmpty()) return;
        boolean[] signals = world.getSignalsArray();
        double base = baseCellSize;
        int worldSize = worldSizeCells;

        for (CircuitInstance inst : insts) {
            if (inst.layer != layer) continue;
            inst.initGeometry();
            int fw = inst.getWidth();
            int fh = inst.getHeight();
            double cellPx = cellScreenSize;
            // Привязываем схему к той же сетке, что и клетки; при дробном зуме размер клетки дробный.
            double sx1 = Math.round(camera.worldToScreenX(inst.x * base));
            double sy1 = Math.round(camera.worldToScreenY(inst.y * base));
            double sx2 = sx1 + fw * cellPx;
            double sy2 = sy1 + fh * cellPx;

            if (sx2 < -4 || sy2 < -4 || sx1 > canvas.getWidth() + 4 || sy1 > canvas.getHeight() + 4) continue;
            boolean preview = Math.max(sx2 - sx1, sy2 - sy1) >= circuitPreviewMinPx;
            boolean[] internal = (preview && circuitSignalsProvider != null)
                    ? circuitSignalsProvider.apply(inst.id) : null;
            WritableImage cachedPreview = null;
            if (preview && internal != null && circuitSignalVersionProvider != null) {
                int version = circuitSignalVersionProvider.apply(inst.id);
                if (version >= 0) cachedPreview = getCachedCircuitPreview(inst, cellPx, internal, version);
            }

            CircuitRenderer.LitProvider lit = (ox, oy) -> {
                int wx = inst.x + ox;
                int wy = inst.y + oy;
                if (wx < 0 || wy < 0 || wx >= worldSize || wy >= worldSize) return false;
                return signals[world.getIdx(layer, wx, wy)];
            };

            if (cachedPreview != null) {
                CircuitRenderer.renderWithCachedPreview(gc, inst.def, inst.rotation, inst.mirrored,
                        sx1, sy1, cellPx, lit, circuitPreviewMinPx, true, cachedPreview);
            } else {
                CircuitRenderer.render(gc, inst.def, inst.rotation, inst.mirrored, sx1, sy1, cellPx,
                        lit, internal, circuitPreviewMinPx, preview);
            }
        }
    }

    private WritableImage getCachedCircuitPreview(CircuitInstance inst, double cellPx,
                                                  boolean[] internal, int version) {
        int defW = inst.def.getBlockWidth();
        int defH = inst.def.getBlockHeight();
        if (defW < 3 || defH < 3) return null;
        if (cellPx <= 0) return null;
        // Квантуем размер превью по бакетам: при плавном зуме картинка не пересоздаётся на каждый пиксель
        double qCell = quantizePreviewCell(cellPx);
        double wantW = (defW - 2) * qCell;
        double wantH = (defH - 2) * qCell;
        if (wantW <= 1 || wantH <= 1) return null;
        double maxDim = Math.max(wantW, wantH);
        double scale = Math.min(1.0, PREVIEW_IMG_MAX_DIM / maxDim);
        double area = wantW * wantH;
        if (area > 0) scale = Math.min(scale, Math.sqrt(PREVIEW_IMG_MAX_PIXELS / area));
        int imgW = Math.max(2, (int) Math.round(wantW * scale));
        int imgH = Math.max(2, (int) Math.round(wantH * scale));

        CircuitPreviewEntry e = circuitPreviewCache.get(inst.id);
        if (e != null && e.def == inst.def && e.w == imgW && e.h == imgH
                && e.rotation == inst.rotation && e.mirrored == inst.mirrored
                && e.version == version) {
            return e.image;
        }
        WritableImage img = CircuitRenderer.createInternalPreviewImage(inst.def, imgW, imgH, internal);
        if (img == null) return null;
        if (e != null) circuitPreviewCachePixels -= (long) e.w * e.h;
        CircuitPreviewEntry ne = new CircuitPreviewEntry(inst.def, imgW, imgH,
                inst.rotation, inst.mirrored, version, img);
        circuitPreviewCache.put(inst.id, ne);
        circuitPreviewCachePixels += (long) imgW * imgH;

        while (circuitPreviewCache.size() > PREVIEW_CACHE_MAX_ENTRIES
                || circuitPreviewCachePixels > PREVIEW_CACHE_MAX_TOTAL_PIXELS) {
            java.util.Iterator<java.util.Map.Entry<Integer, CircuitPreviewEntry>> it =
                    circuitPreviewCache.entrySet().iterator();
            if (!it.hasNext()) break;
            java.util.Map.Entry<Integer, CircuitPreviewEntry> eldest = it.next();
            if (eldest.getKey() == inst.id && circuitPreviewCache.size() == 1) break;
            circuitPreviewCachePixels -= (long) eldest.getValue().w * eldest.getValue().h;
            it.remove();
        }
        return img;
    }

    private static double quantizePreviewCell(double cellPx) {
        double q = 6.0;
        if (cellPx <= q) return q;
        while (q < cellPx && q < 256.0) q *= 1.25;
        return q;
    }

    private void renderTextBlocks(int layer, int startX, int startY, int endX, int endY, double cellScreenSize) {
        if (cellScreenSize <= TINY_CELL_THRESHOLD) return;

        double fontSize = Math.max(6.0, cellScreenSize / 1);
        gc.setFont(getTextFont(fontSize));
        gc.setFill(textColor);

        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);

        int layerOffset = layer * world.sizeSq;
        boolean[] signals = world.getSignalsArray();

        // Максимальная длина текста (в клетках) среди всех текстовых блоков
        // на этом слое. Нужна, чтобы захватить блоки, которые находятся левее
        // startX, но чей текст «заезжает» в видимую область.
        int maxTextCells = getMaxTextCells(layer);

        // Расширяем диапазон по X влево на maxTextCells, чтобы не пропустить
        // блоки, текст которых продолжается в видимую область.
        int scanStartX = Math.max(0, startX - maxTextCells);
        int scanEndX   = Math.min(worldSizeCells, endX);

        for (int y = startY; y < endY; y++) {
            int rowStart = layerOffset + y * worldSizeCells;
            for (int x = scanStartX; x < scanEndX; x++) {
                int idx = rowStart + x;

                if (world.blockTypes[idx] != World.TYPE_TEXT) continue;

                String raw = world.blockTexts[idx];
                if (raw == null || raw.isEmpty()) continue;

                boolean signalOn = signals[idx];
                String text = extractText(raw, signalOn);
                if (text == null || text.isEmpty()) continue;

                int len = text.length();
                double cellScreenY = Math.round(camera.worldToScreenY(y * baseCellSize));

                for (int c = 0; c < len; c++) {
                    int cellX = x + c;

                    // Рисуем только те символы, чья клетка попадает в видимую область
                    // (плюс небольшая погрешность на границе).
                    if (cellX < startX - 1 || cellX > endX + 1) continue;

                    char ch = text.charAt(c);

                    double cellScreenX = Math.round(camera.worldToScreenX(cellX * baseCellSize));
                    double centerX = cellScreenX + cellScreenSize * 0.5;
                    double centerY = cellScreenY + cellScreenSize * 0.52;

                    gc.fillText(String.valueOf(ch), centerX, centerY);
                }
            }
        }

        gc.setTextAlign(TextAlignment.LEFT);
        gc.setTextBaseline(VPos.BASELINE);
    }

    /**
     * Максимальная длина текста (в клетках) среди всех текстовых блоков
     * на указанном слое. Используется, чтобы расширить зону сканирования
     * и не пропустить блоки, чей текст «заезжает» в видимую область.
     */
    private int getMaxTextCells(int layer) {
        int rev = world.getBlocksRevision();
        int layers = world.getLayers();
        if (maxTextCellsCache == null || maxTextCellsCache.length != layers || maxTextCellsRevision != rev) {
            maxTextCellsCache = new int[layers];
            Arrays.fill(maxTextCellsCache, -1);
            maxTextCellsRevision = rev;
        }
        if (layer >= 0 && layer < layers && maxTextCellsCache[layer] >= 0) return maxTextCellsCache[layer];
        int v = computeMaxTextCells(layer);
        if (layer >= 0 && layer < layers) maxTextCellsCache[layer] = v;
        return v;
    }

    private int computeMaxTextCells(int layer) {
        int layerOffset = layer * world.sizeSq;
        int max = 0;
        for (int i = 0; i < world.sizeSq; i++) {
            int idx = layerOffset + i;
            if (world.blockTypes[idx] != World.TYPE_TEXT) continue;
            String raw = world.blockTexts[idx];
            if (raw == null || raw.isEmpty()) continue;

            int pipe = raw.indexOf('|');
            if (pipe < 0) {
                if (raw.length() > max) max = raw.length();
            } else {
                int trueLen  = pipe;
                int falseLen = raw.length() - pipe - 1;
                if (trueLen  > max) max = trueLen;
                if (falseLen > max) max = falseLen;
            }
        }
        return max;
    }

    private String extractText(String raw, boolean signalOn) {
        int pipe = raw.indexOf('|');
        if (pipe < 0) return raw;
        if (signalOn) {
            return raw.substring(0, pipe);
        } else {
            return raw.substring(pipe + 1);
        }
    }

    public Canvas getCanvas() {
        return canvas;
    }

    public void drawSprite(GraphicsContext gc, int[] sprite, int size, int x, int y) {
        if (sprite == null || size <= 0) return;

        WritableImage image = spriteArrayImageCache.get(sprite);
        if (image == null || (int) image.getWidth() != size) {
            image = new WritableImage(size, size);
            PixelWriter pw = image.getPixelWriter();
            for (int py = 0; py < size; py++) {
                for (int px = 0; px < size; px++) {
                    int color = sprite[py * size + px];
                    if ((color & 0xFF000000) != 0) {
                        pw.setArgb(px, py, color);
                    }
                }
            }
            if (spriteArrayImageCache.size() >= SPRITE_ARRAY_CACHE_MAX) {
                spriteArrayImageCache.clear();
            }
            spriteArrayImageCache.put(sprite, image);
        }
        gc.drawImage(image, x, y);
    }
}