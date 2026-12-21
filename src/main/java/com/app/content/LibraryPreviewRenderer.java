package com.app.content;

import com.app.circuit.CircuitDefinition;
import com.app.circuit.CircuitRenderer;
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

    private LibraryPreviewRenderer() {
    }

    private static long stampOf(LibraryEntry e) {
        try {
            Path p = e.localPath;
            if (p == null || !Files.exists(p)) return -1;
            if (Files.isDirectory(p)) {
                return Files.getLastModifiedTime(p).toMillis() * 31L + 7L;
            }
            return Files.getLastModifiedTime(p).toMillis() * 131L + Files.size(p);
        } catch (Exception ex) {
            return -1;
        }
    }

    /** Превью для записи; для локальных рисуется/берётся из кеша, для онлайн-без-локали — null. */
    public static Image get(LibraryEntry e) {
        if (e == null || e.localPath == null || !Files.exists(e.localPath)) return null;
        long stamp = stampOf(e);
        if (stamp < 0) return null;
        String key = e.key + "|" + e.localPath.toAbsolutePath().normalize();
        Cached c = CACHE.get(key);
        if (c != null && c.stamp == stamp) return c.image;
        Image img = render(e);
        if (img != null) CACHE.put(key, new Cached(stamp, img));
        return img;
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

    private static Image render(LibraryEntry e) {
        Canvas canvas = new Canvas(W, H);
        GraphicsContext gc = canvas.getGraphicsContext2D();
        try {
            switch (e.kind) {
                case MAP:
                    drawMap(gc, e.localPath);
                    break;
                case CIRCUIT:
                    drawCircuit(gc, e.circuit != null ? e.circuit : readCircuit(e.localPath));
                    break;
                default:
                    drawPack(gc, e.localPath, e.packColors, LibraryIndex.orderedSprites(e.packSprites));
            }
        } catch (Exception ex) {
            backdrop(gc, Color.web("#F4F0FF"), Color.web("#303030"));
            gc.setFill(Color.web("#303030"));
            gc.setFont(Font.font("Monospaced", FontWeight.BOLD, 18));
            gc.setTextAlign(TextAlignment.CENTER);
            gc.setTextBaseline(VPos.CENTER);
            gc.fillText(e.displayTitle().toUpperCase(Locale.ROOT), W / 2.0, H / 2.0);
        }
        SnapshotParameters params = new SnapshotParameters();
        WritableImage out = new WritableImage(W, H);
        return canvas.snapshot(params, out);
    }

    private static CircuitDefinition readCircuit(Path p) {
        try {
            return new com.google.gson.Gson().fromJson(Files.readString(p, StandardCharsets.UTF_8), CircuitDefinition.class);
        } catch (Exception e) {
            return null;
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

    private static void drawMap(GraphicsContext gc, Path file) throws Exception {
        Color bg = Color.web("#F4F0FF");
        Color grid = Color.web("#303030");
        backdrop(gc, bg, grid);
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
        if (best == null) return;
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
        if (maxX < 0) return;
        int bw = maxX - minX + 1, bh = maxY - minY + 1;
        double areaW = W - 52, areaH = H - 36;
        double scale = Math.min(areaW / bw, areaH / bh);
        double drawW = bw * scale, drawH = bh * scale;
        double ox = (W - drawW) / 2.0, oy = (H - drawH) / 2.0;
        gc.setFill(Color.WHITE);
        gc.fillRoundRect(ox - 6, oy - 6, drawW + 12, drawH + 12, 10, 10);
        gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.28));
        gc.setLineWidth(1.5);
        gc.strokeRoundRect(ox - 6, oy - 6, drawW + 12, drawH + 12, 10, 10);
        double cell = Math.max(1.0, scale);
        for (int y = minY; y <= maxY; y++) {
            String[] row = best[y];
            for (int x = minX; x <= maxX && x < row.length; x++) {
                String b = row[x];
                if (b == null || b.isEmpty() || b.equals("0")) continue;
                gc.setFill(blockColor(b));
                gc.fillRect(ox + (x - minX) * scale, oy + (y - minY) * scale, cell * 1.15, cell * 1.15);
            }
        }
    }

    private static Color blockColor(String token) {
        if (token.startsWith("text_")) return Color.web("#8A8A8A");
        if (token.equals("power")) return Color.web("#FF2200");
        int us = token.indexOf('_');
        String name = us > 0 ? token.substring(0, us) : token;
        switch (name) {
            case "not": case "and": case "or": case "xor": return Color.web("#BB22FF");
            case "bridge": return Color.web("#5522FF");
            case "peg": return Color.web("#55CC22");
            case "text": return Color.web("#8A8A8A");
            default: return Color.web("#303030");
        }
    }

    // ---------------- Circuits ----------------

    private static void drawCircuit(GraphicsContext gc, CircuitDefinition d) {
        Color bg = Color.web("#FFF2E6");
        Color grid = Color.web("#303030");
        backdrop(gc, bg, grid);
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

    private static void drawPack(GraphicsContext gc, Path dir, Map<String, String> colors, List<String> sprites) throws Exception {
        Color bg = parseColor(colors.get("background"), Color.WHITE);
        Color grid = parseColor(colors.get("grid"), Color.BLACK);
        gc.setFill(bg);
        gc.fillRect(0, 0, W, H);
        gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.22));
        gc.setLineWidth(1);
        for (double x = 20; x < W; x += 20) gc.strokeLine(x, 0, x, H);
        for (double y = 20; y < H; y += 20) gc.strokeLine(0, y, W, y);

        // Спрайты (все PNG пака)
        List<String> sprs = sprites == null || sprites.isEmpty()
                ? java.util.Arrays.asList(ContentInstaller.REQUIRED_SPRITES) : sprites;
        int perRow = 10;
        int rows = Math.max(1, (sprs.size() + perRow - 1) / perRow);
        double gap = 6;
        double tile = Math.min(44, (W - 40 - (perRow - 1) * gap) / perRow);
        double rowH = tile + 16;
        double totalH = rows * rowH;
        double paletteH = 44;
        double top = Math.max(8, (H - paletteH - totalH) / 2.0);
        gc.setImageSmoothing(false);
        for (int i = 0; i < sprs.size(); i++) {
            int r = i / perRow, c = i % perRow;
            int inRow = Math.min(perRow, sprs.size() - r * perRow);
            double rowW = inRow * tile + (inRow - 1) * gap;
            double startX = (W - rowW) / 2.0;
            double x = startX + c * (tile + gap);
            double y = top + r * rowH;
            String spr = sprs.get(i);
            gc.setFill(Color.color(bg.getRed(), bg.getGreen(), bg.getBlue(), 0.55));
            gc.fillRoundRect(x, y, tile, tile, 7, 7);
            gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.40));
            gc.setLineWidth(1.1);
            gc.strokeRoundRect(x + 0.55, y + 0.55, tile - 1.1, tile - 1.1, 7, 7);
            Path sp = dir.resolve(spr + ".png");
            if (Files.isRegularFile(sp)) {
                Color tint = parseColor(colors.get(spr), Color.BLACK);
                WritableImage img = tintedSprite(sp, tint);
                if (img != null) gc.drawImage(img, x + 5, y + 5, tile - 10, tile - 10);
            }
            gc.setFont(Font.font("Monospaced", FontWeight.BOLD, 8));
            gc.setFill(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.86));
            gc.setTextAlign(TextAlignment.CENTER);
            gc.setTextBaseline(VPos.TOP);
            gc.fillText(spr.toUpperCase(Locale.ROOT), x + tile / 2.0, y + tile + 3);
        }

        // Палитра (все цвета из colors.json, кроме author)
        List<Map.Entry<String, String>> pal = new ArrayList<>();
        for (Map.Entry<String, String> en : colors.entrySet()) {
            if ("author".equals(en.getKey())) continue;
            if (parseColorOrNull(en.getValue()) != null) pal.add(en);
        }
        if (!pal.isEmpty()) {
            int maxSw = 8;
            int n = Math.min(pal.size(), maxSw);
            double sw = Math.min(60, (W - 48 - (n - 1) * 8) / (double) n);
            double sh = 18;
            double totalW = n * sw + (n - 1) * 8;
            double cx0 = (W - totalW) / 2.0;
            double cy = H - 40;
            for (int i = 0; i < n; i++) {
                double x = cx0 + i * (sw + 8);
                Color v = parseColor(pal.get(i).getValue(), grid);
                gc.setFill(v);
                gc.fillRoundRect(x, cy, sw, sh, 5, 5);
                gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.5));
                gc.setLineWidth(1.1);
                gc.strokeRoundRect(x + 0.55, cy + 0.55, sw - 1.1, sh - 1.1, 5, 5);
                gc.setFont(Font.font("Monospaced", FontWeight.BOLD, 7));
                gc.setFill(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.72));
                gc.setTextAlign(TextAlignment.CENTER);
                gc.setTextBaseline(VPos.TOP);
                gc.fillText(pal.get(i).getKey().toUpperCase(Locale.ROOT), x + sw / 2.0, cy + sh + 3);
            }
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

    private static WritableImage tintedSprite(Path png, Color tint) {
        try {
            Image src = new Image(png.toUri().toString());
            int w = (int) src.getWidth(), h = (int) src.getHeight();
            if (w <= 0 || h <= 0) return null;
            WritableImage out = new WritableImage(w, h);
            PixelReader pr = src.getPixelReader();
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
