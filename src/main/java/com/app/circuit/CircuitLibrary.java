package com.app.circuit;

import com.app.Config;
import com.app.content.ContentItem;
import com.app.content.ContentState;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Локальная библиотека схем: data/circuits/<Название схемы>.logiccircuit (JSON).
 * Внутри JSON хранится стабильный id, а имя файла — человекочитаемое название схемы,
 * как у карт (data/maps/<Название карты>.logicmap).
 */
public final class CircuitLibrary {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String EXT = ".logiccircuit";
    private static final Pattern ID_PATTERN =
            Pattern.compile("\"id\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
    private static long idCounter = 0;

    private CircuitLibrary() {
    }

    public static Path getDir() {
        return Config.getDataDir().resolve("circuits");
    }

    public static String newId() {
        long now = System.currentTimeMillis();
        long n = ++idCounter;
        return "c" + Long.toString(now, 36) + Long.toString(n, 36);
    }

    /** Имя файла схемы по её названию (без пути). */
    public static String fileNameFor(String circuitName) {
        return sanitizeFilename(circuitName) + EXT;
    }

    private static Path fileFor(String id) {
        return getDir().resolve(sanitizeFilename(id) + EXT);
    }

    private static String sanitizeFilename(String name) {
        String s = name == null ? "" : name.trim();
        s = s.replaceAll("[<>:\"/\\\\|?*]", "_");
        // Windows не разрешает имена, оканчивающиеся точкой или пробелом.
        s = s.replaceAll("[. ]+$", "");
        if (s.isEmpty()) s = "circuit";
        return s;
    }

    public static List<CircuitDefinition> loadAll() {
        List<CircuitDefinition> out = new ArrayList<>();
        Path dir = getDir();
        try {
            Files.createDirectories(dir);
            for (Path p : listCircuitFiles(dir)) {
                CircuitDefinition d;
                try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                    d = GSON.fromJson(r, CircuitDefinition.class);
                } catch (Exception e) {
                    System.err.println("Failed to load circuit " + p.getFileName() + ": " + e.getMessage());
                    continue;
                }
                if (d == null || d.blocks == null || d.width <= 0 || d.height <= 0) continue;
                String stem = p.getFileName().toString();
                stem = stem.substring(0, stem.length() - EXT.length());
                if (d.id == null || d.id.isEmpty()) d.id = stem;
                if (d.name == null) d.name = "";
                if (d.description == null) d.description = "";
                if (d.label == null) d.label = "";

                // Старые файлы вида <id>.logiccircuit переименовываем в <Название>.logiccircuit.
                p = migrateFileName(dir, p, d);

                if (d.ports == null) d.ports = new ArrayList<>();
                if (d.extraLayers == null) d.extraLayers = new String[0][][];
                d.layerCount = Math.max(1, Math.min(d.getLayerCount(),
                        Math.max(1, d.extraLayers.length + 1)));
                d.invalidateGeometry();
                d.normalizeBuses();
                out.add(d);
            }
        } catch (IOException e) {
            System.err.println("Failed to list circuits: " + e.getMessage());
        }
        out.sort(Comparator.comparing(d -> d.name == null ? "" : d.name.toLowerCase(Locale.ROOT)));
        return out;
    }

    private static List<Path> listCircuitFiles(Path dir) throws IOException {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(EXT))
                    .sorted()
                    .collect(Collectors.toList());
        }
    }

    private static Path migrateFileName(Path dir, Path current, CircuitDefinition d) {
        String display = (d.name != null && !d.name.trim().isEmpty()) ? d.name : d.id;
        String desiredName = fileNameFor(display);
        String currentName = current.getFileName().toString();
        if (currentName.equalsIgnoreCase(desiredName)) return current;
        Path target = uniqueTargetFor(dir, sanitizeFilename(display), current);
        if (samePath(target, current)) return current;
        try {
            Files.move(current, target);
            System.out.println("Circuit file renamed: " + currentName + " -> " + target.getFileName());
            return target;
        } catch (IOException e) {
            System.err.println("Failed to rename circuit file " + currentName + ": " + e.getMessage());
            return current;
        }
    }

    private static Path uniqueTargetFor(Path dir, String stem, Path exclude) {
        Set<String> taken = new HashSet<>();
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : stream.collect(Collectors.toList())) {
                if (exclude != null && samePath(p, exclude)) continue;
                taken.add(p.getFileName().toString().toLowerCase(Locale.ROOT));
            }
        } catch (IOException ignored) {
        }
        String candidate = stem;
        int n = 2;
        while (taken.contains((candidate + EXT).toLowerCase(Locale.ROOT))) {
            candidate = stem + " (" + (n++) + ")";
        }
        return dir.resolve(candidate + EXT);
    }

    private static boolean samePath(Path a, Path b) {
        if (a == null || b == null) return false;
        return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
    }

    public static CircuitDefinition findById(String id) {
        if (id == null || id.isEmpty()) return null;
        for (CircuitDefinition d : loadAll()) {
            if (id.equals(d.id)) return d;
        }
        return null;
    }

    /** Путь к файлу схемы по её id (null, если файл не найден). */
    public static Path fileOf(String id) {
        if (id == null || id.isEmpty()) return null;
        return findFileById(id);
    }

    public static boolean save(CircuitDefinition def) {
        if (def == null) return false;
        if (def.id == null || def.id.isEmpty()) def.id = newId();
        if (def.name == null) def.name = "";
        try {
            Path dir = getDir();
            Files.createDirectories(dir);
            Path oldFile = findFileById(def.id);
            String display = def.name.trim().isEmpty() ? def.id : def.name;
            Path target = dir.resolve(fileNameFor(display));
            if (Files.exists(target) && (oldFile == null || !samePath(target, oldFile))) {
                String targetId = readId(target);
                if (!def.id.equals(targetId)) {
                    target = uniqueTargetFor(dir, sanitizeFilename(display), oldFile);
                }
            }
            try (Writer w = Files.newBufferedWriter(target, StandardCharsets.UTF_8)) {
                GSON.toJson(def, w);
            }
            if (oldFile != null && !samePath(oldFile, target)) {
                try {
                    Files.deleteIfExists(oldFile);
                } catch (IOException e) {
                    System.err.println("Failed to remove old circuit file " + oldFile.getFileName()
                            + ": " + e.getMessage());
                }
                // Если схема была скачана из каталога и переименована (в т.ч. из встроенного
                // редактора), переносим запись реестра на новый файл, чтобы связь с Online не терялась.
                try {
                    ContentState.get().relink(ContentItem.Kind.CIRCUIT,
                            oldFile.getFileName().toString(), target.getFileName().toString());
                } catch (Exception ignored) {
                }
            }
            System.out.println("Circuit saved: " + def.name + " -> " + target.getFileName());
            return true;
        } catch (IOException e) {
            System.err.println("Failed to save circuit: " + e.getMessage());
            return false;
        }
    }

    public static boolean delete(String id) {
        if (id == null || id.isEmpty()) return false;
        try {
            Path file = findFileById(id);
            if (file == null) file = fileFor(id);
            boolean ok = Files.deleteIfExists(file);
            if (ok) {
                System.out.println("Circuit deleted: " + file.getFileName());
                try {
                    ContentState.get().unregisterByLocalFile(ContentItem.Kind.CIRCUIT,
                            file.getFileName().toString());
                } catch (Exception ignored) {
                }
            }
            return ok;
        } catch (IOException e) {
            System.err.println("Failed to delete circuit: " + e.getMessage());
            return false;
        }
    }

    private static Path findFileById(String id) {
        if (id == null || id.isEmpty()) return null;
        Path dir = getDir();
        if (!Files.isDirectory(dir)) return null;
        try {
            for (Path p : listCircuitFiles(dir)) {
                if (id.equals(readId(p))) return p;
            }
            Path legacy = fileFor(id);
            if (Files.exists(legacy)) {
                String fid = readId(legacy);
                if (fid == null || fid.isEmpty() || id.equals(fid)) return legacy;
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    /** Быстро читает id из начала JSON-файла; при необходимости разбирает файл целиком. */
    private static String readId(Path p) {
        try (BufferedReader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            char[] buf = new char[4096];
            int n = r.read(buf);
            if (n > 0) {
                Matcher m = ID_PATTERN.matcher(new String(buf, 0, n));
                if (m.find()) {
                    try {
                        return GSON.fromJson("\"" + m.group(1) + "\"", String.class);
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            CircuitDefinition d = GSON.fromJson(r, CircuitDefinition.class);
            return d == null ? null : d.id;
        } catch (Exception e) {
            return null;
        }
    }
}
