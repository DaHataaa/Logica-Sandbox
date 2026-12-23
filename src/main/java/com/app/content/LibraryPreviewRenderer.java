package com.app.content;

import com.app.circuit.CircuitDefinition;
import com.app.circuit.CircuitRenderer;
import com.app.graphics.ColorConfig;
import com.app.graphics.DefaultTheme;
import com.app.graphics.SpriteManager;
import javafx.geometry.VPos;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.Image;
import javafx.scene.image.PixelReader;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Превью локальных элементов библиотеки (карты, схемы, текстурпаки), рисуемые на лету
 * и кешируемые по mtime/размеру файла. Должно вызываться на FX-потоке.
 */
public final class LibraryPreviewRenderer {
    public static final int W = 640, H = 260;

    private static final class Cached {
        final long stamp;
        final Image image;

        Cached(long stamp, Image image) {
            this.stamp = stamp;
            this.image = image;
        }
    }

    private static final Map<String, Cached> CACHE = new HashMap<>();

    private static final class ParsedCached {
        final long stamp;
        final Object parsed;

        ParsedCached(long stamp, Object parsed) {
            this.stamp = stamp;
            this.parsed = parsed;
        }
    }

    /** Разобранная геометрия карты (без привязки к палитре), чтобы перерисовка при смене пака была мгновенной. */
    public static final class MapShape {
        final int bw, bh;
        final int[] xs, ys;
        final byte[] codes;

        MapShape(int bw, int bh, int[] xs, int[] ys, byte[] codes) {
            this.bw = bw;
            this.bh = bh;
            this.xs = xs;
            this.ys = ys;
            this.codes = codes;
        }
    }

    private static final Map<String, ParsedCached> PARSED = new HashMap<>();

    private LibraryPreviewRenderer() {
    }

    private static long stampOf(LibraryEntry e) {
        try {
            Path p = e.localPath;
            if (p == null || !Files.exists(p)) return -1;
            if (Files.isDirectory(p)) {
                long stamp = Files.getLastModifiedTime(p).toMillis() * 31L + 7L;
                long files = 0;
                try (java.util.stream.Stream<Path> stream = Files.list(p)) {
                    for (Path f : (Iterable<Path>) stream::iterator) {
                        if (!Files.isRegularFile(f)) continue;
                        String n = f.getFileName().toString();
                        if (n.startsWith(".") || n.endsWith(".tmp")) continue;
                        long part = n.hashCode() * 131L + Files.getLastModifiedTime(f).toMillis() * 17L + Files.size(f) * 7L;
                        files += part;
                    }
                } catch (Exception ignored) {
                }
                // Содержимое файлов пака меняется при редактировании, а mtime папки — нет:
                // поэтому учитываем каждый PNG/colors.json, иначе превью карточки останется старым.
                return stamp * 31L + files;
            }
            return Files.getLastModifiedTime(p).toMillis() * 131L + Files.size(p);
        } catch (Exception ex) {
            return -1;
        }
    }

    /** Подпись активной палитры: при смене текстурпака кеш превью перерисовывается в новых цветах. */
    private static String themeSignature() {
        ColorConfig cc = SpriteManager.getInstance().getColors();
        if (cc == null) return "";
        return cc.getBackground() + "|" + cc.getGrid() + "|" + cc.getSignalOn() + "|" + cc.getArrow() + "|"
                + cc.getGetter() + "|" + cc.getBridge() + "|" + cc.getPeg() + "|" + cc.getPower() + "|"
                + cc.getNot() + "|" + cc.getOr() + "|" + cc.getAnd() + "|" + cc.getXor() + "|" + cc.getText();
    }

    /** Превью для записи; для локальных рисуется/берётся из кеша, для онлайн-без-локали — null. */
    public static Image get(LibraryEntry e) {
        if (e == null) return null;
        if (!e.builtIn && (e.localPath == null || !Files.exists(e.localPath))) return null;
        long stamp = e.builtIn ? 1L : stampOf(e);
        if (stamp < 0) return null;
        String key = e.key + "|" + (e.builtIn ? "builtin" : e.localPath.toAbsolutePath().normalize()) + "|" + themeSignature();
        Cached c = CACHE.get(key);
        if (c != null && c.stamp == stamp) return c.image;
        Object parsed = (e.kind == ContentItem.Kind.MAP || e.kind == ContentItem.Kind.CIRCUIT
                || e.kind == ContentItem.Kind.SCRIPT) ? localParsed(e) : null;
        Image img = render(e, parsed);
        if (img != null) CACHE.put(key, new Cached(stamp, img));
        return img;
    }

    /**
     * Превью элемента каталога (без локальной копии) по уже загруженному исходнику:
     * рисуется текущей палитрой, как и локальные карты/схемы.
     */
    public static Image getForItem(LibraryEntry e, Object parsed) {
        if (e == null || e.item == null || parsed == null) return null;
        if (e.kind != ContentItem.Kind.MAP && e.kind != ContentItem.Kind.CIRCUIT
                && e.kind != ContentItem.Kind.SCRIPT) return null;
        String key = "item|" + e.item.key() + "|" + e.item.sha256 + "|" + themeSignature();
        Cached c = CACHE.get(key);
        if (c != null) return c.image;
        Image img = renderParsed(e, parsed);
        if (img != null) CACHE.put(key, new Cached(1L, img));
        return img;
    }

    /** Разбор исходника карты/схемы для превью (безопасно вызывать из фонового потока). */
    public static Object parseSource(ContentItem.Kind kind, Path file) throws Exception {
        if (kind == ContentItem.Kind.MAP) return parseMap(file);
        if (kind == ContentItem.Kind.CIRCUIT) return parseCircuit(file);
        if (kind == ContentItem.Kind.SCRIPT) return parseScript(file);
        return null;
    }

    private static Object localParsed(LibraryEntry e) {
        long stamp = stampOf(e);
        String key = "file|" + e.kind + "|" + e.localPath.toAbsolutePath().normalize();
        synchronized (PARSED) {
            ParsedCached pc = PARSED.get(key);
            if (pc != null && pc.stamp == stamp) return pc.parsed;
        }
        Object parsed;
        try {
            parsed = parseSource(e.kind, e.localPath);
        } catch (Exception ex) {
            parsed = null;
        }
        synchronized (PARSED) {
            PARSED.put(key, new ParsedCached(stamp, parsed));
        }
        return parsed;
    }

    /**
     * Превью локального элемента в виде PNG (640x260) для публикации в каталог.
     * Должно вызываться на FX-потоке. Возвращает null, если превью недоступно.
     */
    public static byte[] renderPng(LibraryEntry e) {
        Image img = get(e);
        if (img == null) return null;
        try {
            int w = (int) Math.round(img.getWidth());
            int h = (int) Math.round(img.getHeight());
            java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            PixelReader pr = img.getPixelReader();
            if (pr == null) return null;
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) bi.setRGB(x, y, pr.getArgb(x, y));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!javax.imageio.ImageIO.write(bi, "png", out)) return null;
            return out.toByteArray();
        } catch (Exception ex) {
            return null;
        }
    }

    private static Image render(LibraryEntry e, Object parsed) {
        Canvas canvas = new Canvas(W, H);
        GraphicsContext gc = canvas.getGraphicsContext2D();
        try {
            switch (e.kind) {
                case MAP:
                    drawMapShape(gc, (MapShape) parsed, SpriteManager.getInstance().getColors());
                    break;
                case CIRCUIT:
                    drawCircuit(gc, (CircuitDefinition) parsed);
                    break;
                case SCRIPT:
                    drawScript(gc, castLines(parsed), SpriteManager.getInstance().getColors());
                    break;
                default:
                    drawPack(gc, e.localPath, e.builtIn, e.packColors, LibraryIndex.orderedSprites(e.packSprites));
            }
        } catch (Exception ex) {
            drawErrorCard(gc, e);
        }
        return snapshot(canvas);
    }

    private static Image renderParsed(LibraryEntry e, Object parsed) {
        Canvas canvas = new Canvas(W, H);
        GraphicsContext gc = canvas.getGraphicsContext2D();
        try {
            if (e.kind == ContentItem.Kind.MAP) {
                drawMapShape(gc, (MapShape) parsed, SpriteManager.getInstance().getColors());
            } else if (e.kind == ContentItem.Kind.CIRCUIT) {
                drawCircuit(gc, (CircuitDefinition) parsed);
            } else if (e.kind == ContentItem.Kind.SCRIPT) {
                drawScript(gc, castLines(parsed), SpriteManager.getInstance().getColors());
            }
        } catch (Exception ex) {
            drawErrorCard(gc, e);
        }
        return snapshot(canvas);
    }

    private static Image snapshot(Canvas canvas) {
        SnapshotParameters params = new SnapshotParameters();
        WritableImage out = new WritableImage(W, H);
        return canvas.snapshot(params, out);
    }

    private static void drawErrorCard(GraphicsContext gc, LibraryEntry e) {
        ColorConfig cc0 = SpriteManager.getInstance().getColors();
        Color errBg = cc0 == null ? Color.WHITE : Color.web(cc0.getBackground());
        Color errGrid = cc0 == null ? Color.BLACK : Color.web(cc0.getGrid());
        backdrop(gc, errBg, errGrid);
        gc.setFill(errGrid);
        gc.setFont(Font.font("Monospaced", FontWeight.BOLD, 18));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.fillText(e.displayTitle().toUpperCase(Locale.ROOT), W / 2.0, H / 2.0);
    }

    private static CircuitDefinition parseCircuit(Path p) {
        try (java.io.Reader reader = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            return new com.google.gson.Gson().fromJson(reader, CircuitDefinition.class);
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------- Scripts ----------------

    private static List<String> parseScript(Path p) throws Exception {
        List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
        if (lines.isEmpty()) return null;
        return lines;
    }

    @SuppressWarnings("unchecked")
    private static List<String> castLines(Object parsed) {
        return (List<String>) parsed;
    }

    /** Превью скрипта: строки кода в цветах активного текстурпака. */
    private static void drawScript(GraphicsContext gc, List<String> lines, ColorConfig cc) {
        Color bg = Color.web(cc.getBackground());
        Color grid = Color.web(cc.getGrid());
        backdrop(gc, bg, grid);
        Color panel = bg.interpolate(grid, 0.05);
        gc.setFill(panel);
        gc.fillRoundRect(14, 14, W - 28, H - 28, 10, 10);
        gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.45));
        gc.setLineWidth(1.5);
        gc.strokeRoundRect(14, 14, W - 28, H - 28, 10, 10);
        if (lines == null || lines.isEmpty()) return;
        Color codeCol = com.app.ui.UiKit.readableOn(panel, Color.web(cc.getText()), 5.0);
        Color commentCol = com.app.ui.UiKit.readableOn(panel, grid, 4.2);
        Color lineNoCol = com.app.ui.UiKit.readableOn(panel, grid, 3.4);
        double fs = 14.0;
        double lh = 18.0;
        gc.setFont(Font.font("Monospaced", FontWeight.BOLD, fs));
        gc.setTextBaseline(VPos.TOP);
        int maxLines = (int) Math.floor((H - 48) / lh);
        int start = 0;
        // Если строк много, показываем начало скрипта без пустых ведущих строк.
        while (start < lines.size() && lines.get(start).trim().isEmpty() && start < 3) start++;
        int shown = 0;
        // Отступ слева оставляет место угловой плашке LOCAL/ONLINE, которая рисуется поверх превью.
        final double numRight = 128, codeX = 138;
        for (int i = start; i < lines.size() && shown < maxLines; i++, shown++) {
            String raw = lines.get(i);
            String s = raw.length() > 58 ? raw.substring(0, 57) + "\u2026" : raw;
            double y = 26 + shown * lh;
            String no = String.valueOf(i + 1);
            gc.setTextAlign(TextAlignment.RIGHT);
            gc.setFill(lineNoCol);
            gc.fillText(no, numRight, y);
            gc.setTextAlign(TextAlignment.LEFT);
            String trimmed = s.trim();
            boolean comment = trimmed.startsWith("//");
            gc.setFill(comment ? commentCol : codeCol);
            gc.fillText(s, codeX, y, W - codeX - 16);
        }
    }

    private static void backdrop(GraphicsContext gc, Color bg, Color grid) {
        gc.setFill(bg);
        gc.fillRect(0, 0, W, H);
        gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.06));
        gc.setLineWidth(1);
        for (double x = 20; x < W; x += 20) gc.strokeLine(x, 0, x, H);
        for (double y = 20; y < H; y += 20) gc.strokeLine(0, y, W, y);
    }

    // ---------------- Maps ----------------

    private static MapShape parseMap(Path file) throws Exception {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        List<String[][]> allLayers = new ArrayList<>();
        List<String[]> rows = null;
        boolean reading = false;
        for (String raw : lines) {
            String s = raw.trim();
            if (s.startsWith("#layer")) {
                reading = true;
                rows = new ArrayList<>();
                continue;
            }
            if (s.equals("---")) {
                if (rows != null) {
                    String[][] cur = new String[rows.size()][];
                    for (int i = 0; i < rows.size(); i++) cur[i] = rows.get(i);
                    allLayers.add(cur);
                    rows = null;
                }
                reading = false;
                continue;
            }
            if (reading && rows != null && !s.isEmpty()) rows.add(s.split(" "));
        }
        String[][] best = null;
        int bestCount = -1;
        for (String[][] layer : allLayers) {
            int c = 0;
            for (String[] row : layer) for (String b : row) if (b != null && !b.isEmpty() && !b.equals("0")) c++;
            if (c > bestCount) {
                bestCount = c;
                best = layer;
            }
        }
        if (best == null) return null;
        int h = best.length;
        int w = 0;
        for (String[] row : best) w = Math.max(w, row.length);
        int minX = w, maxX = -1, minY = h, maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < best[y].length; x++) {
                String b = best[y][x];
                if (b != null && !b.isEmpty() && !b.equals("0")) {
                    minX = Math.min(minX, x);
                    maxX = Math.max(maxX, x);
                    minY = Math.min(minY, y);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        if (maxX < 0) return null;
        int bw = maxX - minX + 1, bh = maxY - minY + 1;
        int count = 0;
        for (int y = minY; y <= maxY; y++) {
            String[] row = best[y];
            for (int x = minX; x <= maxX && x < row.length; x++) {
                String b = row[x];
                if (b != null && !b.isEmpty() && !b.equals("0")) count++;
            }
        }
        int[] xs = new int[count], ys = new int[count];
        byte[] codes = new byte[count];
        int k = 0;
        for (int y = minY; y <= maxY; y++) {
            String[] row = best[y];
            for (int x = minX; x <= maxX && x < row.length; x++) {
                String b = row[x];
                if (b == null || b.isEmpty() || b.equals("0")) continue;
                xs[k] = x - minX;
                ys[k] = y - minY;
                codes[k] = blockCode(b);
                k++;
            }
        }
        return new MapShape(bw, bh, xs, ys, codes);
    }

    private static byte blockCode(String token) {
        if (token.startsWith("text")) return 9;
        if (token.equals("power")) return 8;
        int us = token.indexOf('_');
        String name = us > 0 ? token.substring(0, us) : token;
        switch (name) {
            case "not": return 0;
            case "and": return 1;
            case "or": return 2;
            case "xor": return 3;
            case "arrow": return 4;
            case "getter": return 5;
            case "bridge": return 6;
            case "peg": return 7;
            case "text": return 9;
            default: return 10;
        }
    }

    private static Color mapColorForCode(ColorConfig cc, byte code) {
        switch (code) {
            case 0: return Color.web(cc.getNot());
            case 1: return Color.web(cc.getAnd());
            case 2: return Color.web(cc.getOr());
            case 3: return Color.web(cc.getXor());
            case 4: return Color.web(cc.getArrow());
            case 5: return Color.web(cc.getGetter());
            case 6: return Color.web(cc.getBridge());
            case 7: return Color.web(cc.getPeg());
            case 8: return Color.web(cc.getPower());
            case 9: return Color.web(cc.getText());
            default: return Color.web(cc.getGrid());
        }
    }

    private static void drawMapShape(GraphicsContext gc, MapShape shape, ColorConfig cc) {
        Color bg = Color.web(cc.getBackground());
        Color grid = Color.web(cc.getGrid());
        backdrop(gc, bg, grid);
        if (shape == null || shape.bw <= 0 || shape.bh <= 0) return;
        double areaW = W - 52, areaH = H - 36;
        double scale = Math.min(areaW / shape.bw, areaH / shape.bh);
        double drawW = shape.bw * scale, drawH = shape.bh * scale;
        double ox = (W - drawW) / 2.0, oy = (H - drawH) / 2.0;
        // Панель под картой в цветах активного текстурпака (чуть отличается от фона)
        gc.setFill(bg.interpolate(grid, 0.05));
        gc.fillRoundRect(ox - 6, oy - 6, drawW + 12, drawH + 12, 10, 10);
        gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.42));
        gc.setLineWidth(1.5);
        gc.strokeRoundRect(ox - 6, oy - 6, drawW + 12, drawH + 12, 10, 10);
        double fill = Math.max(1.0, scale) * 1.15;
        for (int i = 0; i < shape.xs.length; i++) {
            gc.setFill(mapColorForCode(cc, shape.codes[i]));
            gc.fillRect(ox + shape.xs[i] * scale, oy + shape.ys[i] * scale, fill, fill);
        }
    }

    // ---------------- Circuits ----------------

    private static void drawCircuit(GraphicsContext gc, CircuitDefinition d) {
        ColorConfig cc = SpriteManager.getInstance().getColors();
        // Фон и сетка — в цветах активного текстурпака; сами блоки схемы CircuitRenderer тоже рисует текущей палитрой
        backdrop(gc, Color.web(cc.getBackground()), Color.web(cc.getGrid()));
        if (d == null) return;
        int bw = d.getBlockWidth(), bh = d.getBlockHeight();
        if (bw <= 0 || bh <= 0) return;
        double areaW = W - 70, areaH = H - 44;
        double cell = Math.min(areaW / bw, areaH / bh);
        cell = Math.max(5.0, Math.min(cell, 46.0));
        double ox = (W - bw * cell) / 2.0;
        double oy = (H - bh * cell) / 2.0;
        CircuitRenderer.render(gc, d, 0, false, ox, oy, cell, null, null, 999999, false);
    }

    // ---------------- Texture packs ----------------

    /** Источник исходного (чёрно-белого) спрайта пака для отрисовки превью. */
    public interface SpriteImageLookup {
        Image get(String sprite);
    }

    private static final Map<String, Image> DEFAULT_SPRITE_CACHE = new HashMap<>();

    /** Исходный спрайт встроенного Classic (чёрный рисунок на прозрачном фоне). */
    public static Image defaultSpriteImage(String spriteName) {
        synchronized (DEFAULT_SPRITE_CACHE) {
            Image cached = DEFAULT_SPRITE_CACHE.get(spriteName);
            if (cached != null) return cached;
        }
        int[] px = DefaultTheme.sprite(spriteName);
        if (px == null || px.length != DefaultTheme.SIZE * DefaultTheme.SIZE) return null;
        int w = DefaultTheme.SIZE, h = DefaultTheme.SIZE;
        WritableImage out = new WritableImage(w, h);
        PixelWriter pw = out.getPixelWriter();
        for (int i = 0; i < px.length; i++) {
            int argb = px[i];
            int a = (argb >>> 24) & 0xFF;
            int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
            // Рисунок блока — тёмные пиксели; фон (светлый/прозрачный) отбрасываем.
            if (a >= 16 && r < 40 && g < 40 && b < 40) pw.setArgb(i % w, i / w, 0xFF000000);
            else pw.setArgb(i % w, i / w, 0);
        }
        synchronized (DEFAULT_SPRITE_CACHE) {
            DEFAULT_SPRITE_CACHE.put(spriteName, out);
        }
        return out;
    }

    /**
     * Превью текстурпака: только сами блоки в клетках сетки, в цветах пака,
     * без цветовых прямоугольников/образцов палитры. Подходит для любого размера полосы.
     */
    public static void drawPackBlocks(GraphicsContext gc, double w, double h,
                                      Map<String, String> colors, List<String> sprites,
                                      SpriteImageLookup lookup) {
        Map<String, String> cols = colors == null ? java.util.Collections.emptyMap() : colors;
        Color bg = parseColor(cols.get("background"), Color.WHITE);
        Color grid = parseColor(cols.get("grid"), Color.BLACK);
        List<String> sprs = sprites == null || sprites.isEmpty()
                ? java.util.Arrays.asList(ContentInstaller.REQUIRED_SPRITES) : sprites;
        int n = Math.max(1, sprs.size());

        // Все блоки — вплотную друг к другу в один ряд, каждый занимает клетку сетки (как на поле редактора)
        int cell = (int) Math.floor((w - 32.0) / n);
        cell = Math.min(cell, 96);
        cell = Math.max(cell, 12);
        if (cell * n > w - 12) cell = Math.max(8, (int) ((w - 12) / n));
        if (h > 0 && cell > h - 6) cell = Math.max(8, (int) h - 6);
        int totalW = cell * n;
        int startX = (int) Math.round((w - totalW) / 2.0);
        int startY = (int) Math.round((h - cell) / 2.0);

        gc.setFill(bg);
        gc.fillRect(0, 0, w, h);

        // Сетка с шагом в клетку блока; линии проходят ровно по границам клеток ряда
        int gx0 = ((startX % cell) + cell) % cell;
        int gy0 = ((startY % cell) + cell) % cell;
        Color gridLine = Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.45);
        gc.setStroke(gridLine);
        gc.setLineWidth(1.2);
        for (double x = gx0; x < w; x += cell) gc.strokeLine(x, 0, x, h);
        for (double y = gy0; y < h; y += cell) gc.strokeLine(0, y, w, y);

        // Блоки в клетках: без подложек и зазоров — просто блоки на сетке
        gc.setImageSmoothing(false);
        for (int i = 0; i < n; i++) {
            int x = startX + i * cell;
            int y = startY;
            String spr = sprs.get(i);
            gc.setFill(bg);
            gc.fillRect(x, y, cell, cell);
            Image src = lookup == null ? null : lookup.get(spr);
            if (src != null) {
                Color tint = parseColor(cols.get(spr), grid);
                WritableImage img = tintedSprite(src, tint);
                if (img != null) {
                    double inset = Math.max(3, cell * 0.07);
                    gc.drawImage(img, x + inset, y + inset, cell - inset * 2, cell - inset * 2);
                }
            }
        }

        // Линии сетки поверх границ клеток, чтобы блоки читались как часть поля
        gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.62));
        gc.setLineWidth(1.3);
        for (double x = gx0; x < w; x += cell) gc.strokeLine(x, 0, x, h);
        for (double y = gy0; y < h; y += cell) gc.strokeLine(0, y, w, y);
    }

    private static void drawPack(GraphicsContext gc, Path dir, boolean builtIn, Map<String, String> colors, List<String> sprites) throws Exception {
        drawPackBlocks(gc, W, H, colors, sprites, spr -> {
            if (builtIn) return defaultSpriteImage(spr);
            if (dir == null) return null;
            Path sp = dir.resolve(spr + ".png");
            return Files.isRegularFile(sp) ? loadImageFile(sp) : null;
        });
    }

    private static Image loadImageFile(Path file) {
        try {
            Image img = new Image(file.toUri().toString());
            if (img.isError() || img.getWidth() <= 0 || img.getHeight() <= 0) return null;
            return img;
        } catch (Exception e) {
            return null;
        }
    }

    private static Color parseColor(String hex, Color fallback) {
        Color c = parseColorOrNull(hex);
        return c == null ? fallback : c;
    }

    private static Color parseColorOrNull(String hex) {
        if (hex == null) return null;
        try {
            return Color.web(hex.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static WritableImage tintedSprite(Image src, Color tint) {
        try {
            if (src == null || src.isError()) return null;
            int w = (int) src.getWidth(), h = (int) src.getHeight();
            if (w <= 0 || h <= 0) return null;
            PixelReader pr = src.getPixelReader();
            if (pr == null) return null;
            WritableImage out = new WritableImage(w, h);
            PixelWriter pw = out.getPixelWriter();
            int tr = (int) Math.round(tint.getRed() * 255);
            int tg = (int) Math.round(tint.getGreen() * 255);
            int tb = (int) Math.round(tint.getBlue() * 255);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int argb = pr.getArgb(x, y);
                    int a = (argb >>> 24) & 0xFF;
                    int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
                    if (a < 16) {
                        pw.setArgb(x, y, 0);
                    } else if (r > 248 && g > 248 && b > 248) {
                        pw.setArgb(x, y, 0);
                    } else if (r < 40 && g < 40 && b < 40) {
                        pw.setArgb(x, y, (0xFF << 24) | (tr << 16) | (tg << 8) | tb);
                    } else {
                        pw.setArgb(x, y, argb);
                    }
                }
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }
}
