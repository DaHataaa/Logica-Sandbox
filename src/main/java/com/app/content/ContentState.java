package com.app.content;

import com.app.Config;
import com.app.circuit.CircuitLibrary;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Реестр скачанных локальных копий: какой элемент каталога уже скачан и в какой файл он сохранён.
 * Никаких подписок, обновлений и отслеживания изменений: скачал — значит локальный файл на ПК.
 * Реестр хранится в data/content-state.json (старый формат читается как список скачанного).
 */
public final class ContentState {
    public static final class Entry {
        public String kind = "";
        public String id = "";
        public String localFile = "";
    }

    public static final class Conflict {
        public final boolean conflict;
        public final boolean alreadyDownloaded;
        public final String existingLocalFile;
        public final String message;

        Conflict(boolean conflict, boolean alreadyDownloaded, String existingLocalFile, String message) {
            this.conflict = conflict;
            this.alreadyDownloaded = alreadyDownloaded;
            this.existingLocalFile = existingLocalFile == null ? "" : existingLocalFile;
            this.message = message == null ? "" : message;
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final ContentState INSTANCE = new ContentState();

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private boolean loaded = false;

    private ContentState() {
    }

    public static ContentState get() {
        return INSTANCE;
    }

    public static Path mapsDir() {
        return Config.getDataDir().resolve("maps");
    }

    public static Path circuitsDir() {
        return Config.getDataDir().resolve("circuits");
    }

    public static Path scriptsDir() {
        return Config.getDataDir().resolve("scripts");
    }

    public static Path packsDir() {
        return Config.getDataDir().resolve("texturepacks");
    }

    private Path stateFile() {
        return Config.getDataDir().resolve("content-state.json");
    }

    public static String sanitizeFilename(String name) {
        String s = name == null ? "" : name.trim();
        s = s.replaceAll("[<>:\"/\\\\|?*]", "_");
        s = s.replaceAll("[. ]+$", "");
        if (s.isEmpty()) s = "item";
        return s;
    }

    /** Имя локального файла/папки по умолчанию для элемента каталога. */
    public static String defaultLocalFile(ContentItem item) {
        switch (item.kind) {
            case MAP:
                return sanitizeFilename(item.name) + ".logicmap";
            case CIRCUIT:
                return CircuitLibrary.fileNameFor(item.name);
            case SCRIPT:
                return sanitizeFilename(item.name) + ".logicscript";
            default:
                return sanitizeFilename(item.name);
        }
    }

    public static Path dirFor(ContentItem.Kind kind) {
        switch (kind) {
            case MAP: return mapsDir();
            case CIRCUIT: return circuitsDir();
            case SCRIPT: return scriptsDir();
            default: return packsDir();
        }
    }

    public static Path pathFor(ContentItem.Kind kind, String localFile) {
        return dirFor(kind).resolve(localFile);
    }

    public synchronized void load() {
        if (loaded) return;
        loaded = true;
        entries.clear();
        Path p = stateFile();
        if (!Files.isRegularFile(p)) return;
        try {
            JsonElement el = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8));
            if (el == null || !el.isJsonObject()) return;
            JsonObject root = el.getAsJsonObject();
            JsonArray arr = root.has("items") && root.get("items").isJsonArray()
                    ? root.getAsJsonArray("items") : null;
            if (arr == null) return;
            for (JsonElement e : arr) {
                if (e == null || !e.isJsonObject()) continue;
                Entry en = GSON.fromJson(e, Entry.class);
                if (en == null || en.kind == null || en.id == null || en.kind.isEmpty() || en.id.isEmpty()) continue;
                if (en.localFile == null || en.localFile.isEmpty()) continue;
                entries.put(en.kind + "|" + en.id, en);
            }
        } catch (Exception ignored) {
        }
    }

    public synchronized void reload() {
        loaded = false;
        load();
    }

    public synchronized void save() {
        try {
            Files.createDirectories(Config.getDataDir());
            JsonObject root = new JsonObject();
            root.addProperty("schema", 2);
            JsonArray arr = new JsonArray();
            for (Entry e : entries.values()) arr.add(GSON.toJsonTree(e));
            root.add("items", arr);
            Path p = stateFile();
            Path tmp = p.resolveSibling("content-state.json.tmp");
            Files.writeString(tmp, GSON.toJson(root) + "\n", StandardCharsets.UTF_8);
            try {
                Files.move(tmp, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                Files.move(tmp, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
        }
    }

    public synchronized Entry entryFor(ContentItem item) {
        load();
        return item == null ? null : entries.get(item.key());
    }

    /** Запись реестра, указывающая на локальный файл/папку с данным именем (без привязки к id каталога). */
    public synchronized Entry entryForLocalFile(ContentItem.Kind kind, String localFile) {
        load();
        if (kind == null || localFile == null || localFile.isEmpty()) return null;
        for (Entry e : entries.values()) {
            if (kind.name().equals(e.kind) && e.localFile != null && e.localFile.equalsIgnoreCase(localFile)) {
                return e;
            }
        }
        return null;
    }

    /** После переименования локального файла переносит запись реестра на новое имя. */
    public synchronized boolean relink(ContentItem.Kind kind, String oldLocalFile, String newLocalFile) {
        load();
        if (kind == null || oldLocalFile == null || newLocalFile == null
                || oldLocalFile.isEmpty() || newLocalFile.isEmpty()
                || oldLocalFile.equalsIgnoreCase(newLocalFile)) {
            return false;
        }
        boolean changed = false;
        for (Entry e : entries.values()) {
            if (kind.name().equals(e.kind) && e.localFile != null && e.localFile.equalsIgnoreCase(oldLocalFile)) {
                e.localFile = newLocalFile;
                changed = true;
            }
        }
        if (changed) save();
        return changed;
    }

    /** Убирает запись о скачивании по элементу каталога (локальный файл при этом остаётся). */
    public synchronized boolean unregister(ContentItem.Kind kind, String id) {
        load();
        if (kind == null || id == null || id.isEmpty()) return false;
        boolean removed = entries.remove(kind.name() + "|" + id) != null;
        if (removed) save();
        return removed;
    }

    /** Убирает из реестра записи, указывающие на удалённый локальный файл/папку. */
    public synchronized boolean unregisterByLocalFile(ContentItem.Kind kind, String localFile) {
        load();
        if (kind == null || localFile == null || localFile.isEmpty()) return false;
        boolean removed = entries.values().removeIf(e ->
                kind.name().equals(e.kind) && e.localFile != null && e.localFile.equalsIgnoreCase(localFile));
        if (removed) save();
        return removed;
    }

    /** Скачан ли элемент каталога: запись есть и файл реально лежит на диске. */
    public synchronized boolean isDownloaded(ContentItem item) {
        return localPathFor(item) != null;
    }

    /** Локальная копия скачанного элемента каталога или null, если она не найдена. */
    public synchronized Path localPathFor(ContentItem item) {
        load();
        Entry e = item == null ? null : entries.get(item.key());
        if (e == null || e.localFile == null || e.localFile.isEmpty()) return null;
        Path p = pathFor(item.kind, e.localFile);
        return Files.exists(p) ? p : null;
    }

    public synchronized String localFileFor(ContentItem item) {
        Path p = localPathFor(item);
        return p == null ? "" : p.getFileName().toString();
    }

    /**
     * Проверяет, что мешает скачать элемент: либо он уже скачан, либо на диске лежит
     * посторонний файл с тем же именем. Содержимое файлов не сравнивается.
     */
    public synchronized Conflict checkConflict(ContentItem item) {
        load();
        if (item == null) return new Conflict(false, false, "", "");
        Entry e = entries.get(item.key());
        if (e != null && e.localFile != null && !e.localFile.isEmpty()) {
            Path local = pathFor(item.kind, e.localFile);
            if (Files.exists(local)) {
                return new Conflict(false, true, e.localFile, "");
            }
        }
        String localFile = defaultLocalFile(item);
        Path local = pathFor(item.kind, localFile);
        if (Files.exists(local)) {
            return new Conflict(true, false, localFile, "A local file with the same name already exists.");
        }
        return new Conflict(false, false, "", "");
    }

    public synchronized String uniqueLocalFile(ContentItem item, String baseLocalFile) {
        String ext = "";
        String stem = baseLocalFile;
        if (item.kind != ContentItem.Kind.TEXTUREPACK) {
            int dot = baseLocalFile.lastIndexOf('.');
            if (dot > 0) {
                stem = baseLocalFile.substring(0, dot);
                ext = baseLocalFile.substring(dot);
            }
        }
        Path dir = dirFor(item.kind);
        int n = 2;
        String candidate = baseLocalFile;
        while (Files.exists(dir.resolve(candidate))) {
            candidate = stem + " (" + n + ")" + ext;
            n++;
        }
        return candidate;
    }

    /** Запоминает, что элемент каталога скачан в указанный локальный файл/папку. */
    public synchronized void markDownloaded(ContentItem item, String localFile) {
        load();
        if (item == null || localFile == null || localFile.isEmpty()) return;
        Entry e = new Entry();
        e.kind = item.kind.name();
        e.id = item.id;
        e.localFile = localFile;
        entries.put(item.key(), e);
        save();
    }

    // ============================================================
    // Хеши (используются для проверки целостности скачивания и публикации)
    // ============================================================

    public static String sha256(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) md.update(buf, 0, r);
            return hex(md.digest());
        } catch (Exception e) {
            return "";
        }
    }

    public static String sha256Bytes(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(data));
        } catch (Exception e) {
            return "";
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /** Тот же алгоритм, что в tools/build_index.py: sha256 от строк "rel:sha256\n". */
    public static String packDigest(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return "";
        try (Stream<Path> stream = Files.walk(dir)) {
            List<Path> files = stream.filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString();
                        return !n.startsWith(".") && !n.endsWith(".tmp");
                    })
                    .sorted(Comparator.comparing(p -> dir.relativize(p).toString().replace('\\', '/')))
                    .collect(Collectors.toList());
            if (files.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (Path f : files) {
                String rel = dir.relativize(f).toString().replace('\\', '/');
                String fsha = sha256(f);
                if (fsha.isEmpty()) return "";
                sb.append(rel).append(':').append(fsha).append('\n');
            }
            return sha256Bytes(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return "";
        }
    }
}
