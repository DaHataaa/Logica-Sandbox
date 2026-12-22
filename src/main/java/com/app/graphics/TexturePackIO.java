package com.app.graphics;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import javafx.scene.image.Image;
import javafx.scene.image.PixelReader;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Файловые операции редактора текстурпаков: спрайты хранятся как 16×16 маски
 * (чёрные пиксели тонируются цветом блока из colors.json, белые — прозрачный фон),
 * ровно так же, как их читают SpriteLoader/SpriteCache и превью библиотеки.
 */
public final class TexturePackIO {
    public static final int SIZE = 16;
    public static final String[] REQUIRED_SPRITES = {
            "arrow", "getter", "bridge", "peg", "power", "not", "or", "and", "xor", "text"
    };
    public static final String[] PALETTE_KEYS = {
            "background", "grid", "signal_on", "arrow", "getter", "bridge", "peg",
            "power", "not", "or", "and", "xor", "text"
    };
    private static final int BLACK = 0xFF000000;
    private static final int WHITE = 0xFFFFFFFF;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private TexturePackIO() {
    }

    /** Стандартная палитра встроенного Classic (порядок ключей как в colors.json). */
    public static LinkedHashMap<String, String> defaultColors() {
        return new LinkedHashMap<>(DefaultTheme.colorsMap());
    }

    /** Читает colors.json пака; отсутствующие стандартные ключи добирает из Classic. */
    public static LinkedHashMap<String, String> readColors(Path dir) {
        LinkedHashMap<String, String> out = defaultColors();
        if (dir == null) return out;
        Path f = dir.resolve("colors.json");
        if (!Files.isRegularFile(f)) return out;
        try {
            JsonElement el = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8));
            if (el != null && el.isJsonObject()) {
                JsonObject o = el.getAsJsonObject();
                for (Map.Entry<String, JsonElement> en : o.entrySet()) {
                    try {
                        if (en.getValue().isJsonPrimitive()) {
                            out.put(en.getKey(), en.getValue().getAsString());
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Записывает colors.json, сохраняя стандартный порядок ключей и дополнительные поля пака. */
    public static void writeColors(Path dir, Map<String, String> colors) throws IOException {
        Files.createDirectories(dir);
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        LinkedHashMap<String, String> defaults = defaultColors();
        out.put("author", colors != null && colors.get("author") != null && !colors.get("author").trim().isEmpty()
                ? colors.get("author").trim() : defaults.get("author"));
        for (String key : PALETTE_KEYS) {
            String fallback = defaults.get(key);
            String val = colors == null ? null : colors.get(key);
            out.put(key, normalizeHex(val, fallback));
        }
        if (colors != null) {
            for (Map.Entry<String, String> en : colors.entrySet()) {
                String k = en.getKey();
                if ("author".equals(k) || out.containsKey(k)) continue;
                out.put(k, en.getValue() == null ? "" : en.getValue());
            }
        }
        Path target = dir.resolve("colors.json");
        Path tmp = dir.resolve(".colors.json.tmp");
        Files.writeString(tmp, GSON.toJson(out) + "\n", StandardCharsets.UTF_8);
        moveReplace(tmp, target);
    }

    public static String normalizeHex(String value, String fallback) {
        String v = value == null ? "" : value.trim();
        if (!v.startsWith("#")) v = "#" + v;
        if (v.matches("#[0-9a-fA-F]{6}")) return v.toUpperCase(Locale.ROOT);
        String fb = fallback == null ? "#000000" : fallback.trim();
        if (!fb.startsWith("#")) fb = "#" + fb;
        return fb.toUpperCase(Locale.ROOT);
    }

    /** Маска встроенного спрайта Classic (true = чёрный пиксель, который тонируется цветом блока). */
    public static boolean[] defaultMask(String spriteName) {
        int[] argb = DefaultTheme.sprite(spriteName);
        if (argb == null || argb.length != SIZE * SIZE) return new boolean[SIZE * SIZE];
        return maskFromArgb(argb, SIZE, SIZE);
    }

    /** Загружает маску спрайта из пака; если файла нет/он битый — берёт встроенный Classic. */
    public static boolean[] loadMask(Path packDir, String spriteName) {
        Path png = packDir == null ? null : packDir.resolve(spriteName + ".png");
        if (png != null && Files.isRegularFile(png)) {
            boolean[] m = loadMaskFile(png);
            if (m != null) return m;
        }
        return defaultMask(spriteName);
    }

    public static boolean[] loadMaskFile(Path png) {
        try {
            Image img = new Image(png.toUri().toString());
            int w = (int) Math.round(img.getWidth());
            int h = (int) Math.round(img.getHeight());
            if (w <= 0 || h <= 0) return null;
            PixelReader pr = img.getPixelReader();
            if (pr == null) return null;
            boolean[] mask = new boolean[SIZE * SIZE];
            for (int y = 0; y < SIZE; y++) {
                int sy = Math.min(h - 1, y * h / SIZE);
                for (int x = 0; x < SIZE; x++) {
                    int sx = Math.min(w - 1, x * w / SIZE);
                    mask[y * SIZE + x] = isInk(pr.getArgb(sx, sy));
                }
            }
            return mask;
        } catch (Exception ex) {
            return null;
        }
    }

    public static boolean[] maskFromArgb(int[] pixels, int w, int h) {
        boolean[] mask = new boolean[SIZE * SIZE];
        if (pixels == null || w <= 0 || h <= 0) return mask;
        for (int y = 0; y < SIZE; y++) {
            int sy = Math.min(h - 1, y * h / SIZE);
            for (int x = 0; x < SIZE; x++) {
                int sx = Math.min(w - 1, x * w / SIZE);
                int argb = sx + sy * w < pixels.length ? pixels[sx + sy * w] : 0;
                mask[y * SIZE + x] = isInk(argb);
            }
        }
        return mask;
    }

    private static boolean isInk(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        // Так же, как SpriteCache: цвет получает только чёрный пиксель, белый — фон.
        return a >= 16 && r < 40 && g < 40 && b < 40;
    }

    public static void writeMaskPng(Path file, boolean[] mask) throws IOException {
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        BufferedImage bi = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                boolean ink = mask != null && y * SIZE + x < mask.length && mask[y * SIZE + x];
                bi.setRGB(x, y, ink ? BLACK : WHITE);
            }
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        if (!ImageIO.write(bi, "png", tmp.toFile())) throw new IOException("PNG writer is unavailable.");
        moveReplace(tmp, file);
    }

    /** Сохраняет все спрайты и colors.json в папку пака. */
    public static void savePack(Path dir, Map<String, boolean[]> masks, Map<String, String> colors) throws IOException {
        Files.createDirectories(dir);
        for (Map.Entry<String, boolean[]> en : masks.entrySet()) {
            String name = en.getKey();
            if (name == null || name.isEmpty() || name.contains("/") || name.contains("\\") || name.startsWith(".")) continue;
            writeMaskPng(dir.resolve(name + ".png"), en.getValue());
        }
        writeColors(dir, colors);
    }

    /** Список спрайтов пака: обязательные 10 в стабильном порядке + дополнительные PNG. */
    public static List<String> spriteNames(Path packDir) {
        List<String> out = new ArrayList<>();
        for (String s : REQUIRED_SPRITES) out.add(s);
        if (packDir == null || !Files.isDirectory(packDir)) return out;
        List<String> extra = new ArrayList<>();
        try (java.util.stream.Stream<Path> stream = Files.list(packDir)) {
            stream.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.toLowerCase(Locale.ROOT).endsWith(".png"))
                    .filter(n -> !n.startsWith("."))
                    .forEach(n -> {
                        String stem = n.substring(0, n.length() - 4);
                        if (!out.contains(stem)) extra.add(stem);
                    });
        } catch (IOException ignored) {
        }
        extra.sort(String.CASE_INSENSITIVE_ORDER);
        out.addAll(extra);
        return out;
    }

    /**
     * Создаёт редактируемую локальную копию встроенного Classic в data/texturepacks:
     * "Classic Copy", "Classic Copy 2", ... Возвращает имя папки/пака.
     */
    public static String createCopyFromBuiltIn(Path packsDir) throws IOException {
        Files.createDirectories(packsDir);
        String base = DefaultTheme.PACK_NAME + " Copy";
        String name = base;
        int n = 2;
        while (Files.exists(packsDir.resolve(name))) {
            name = base + " " + n;
            n++;
        }
        Path dir = packsDir.resolve(name);
        Files.createDirectory(dir);
        try {
            LinkedHashMap<String, boolean[]> masks = new LinkedHashMap<>();
            for (String s : REQUIRED_SPRITES) masks.put(s, defaultMask(s));
            savePack(dir, masks, defaultColors());
        } catch (IOException ex) {
            try {
                deleteTree(dir);
            } catch (Exception ignored) {
            }
            throw ex;
        }
        return name;
    }

    public static void deleteTree(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) return;
        try (java.util.stream.Stream<Path> walk = Files.walk(dir)) {
            List<Path> paths = new ArrayList<>();
            walk.forEach(paths::add);
            paths.sort((a, b) -> b.compareTo(a));
            for (Path p : paths) Files.deleteIfExists(p);
        }
    }

    private static void moveReplace(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception ex) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
