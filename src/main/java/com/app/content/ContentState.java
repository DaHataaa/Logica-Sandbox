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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Состояние локальной библиотеки относительно каталога: что установлено, что можно обновить,
 * и что лежит в data/ локально. Реестр хранится в data/content-state.json.
 */
public final class ContentState {
    public enum Status { NOT_INSTALLED, INSTALLED, UPDATE, LOCAL }

    public static final class Entry {
        public String kind = "";
        public String id = "";
        public String name = "";
        public String localFile = "";
        public String sha256 = "";
        public int version = 1;
        public long installedAt = 0;
    }

    public static final class Conflict {
        public final boolean conflict;
        public final boolean cleanUpdate;
        public final boolean localModified;
        public final boolean alreadyInstalled;
        public final String existingLocalFile;
        public final String message;

        Conflict(boolean conflict, boolean cleanUpdate, boolean localModified, boolean alreadyInstalled,
                 String existingLocalFile, String message) {
            this.conflict = conflict;
            this.cleanUpdate = cleanUpdate;
            this.localModified = localModified;
            this.alreadyInstalled = alreadyInstalled;
            this.existingLocalFile = existingLocalFile == null ? "" : existingLocalFile;
            this.message = message == null ? "" : message;
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final ContentState INSTANCE = new ContentState();

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<String, String> shaCache = new HashMap<>();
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
            root.addProperty("schema", 1);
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
        return entries.get(item.key());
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

    /** После переименования локального файла переносит привязку реестра на новое имя. */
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

    /** Убирает запись реестра по элементу каталога (локальный файл при этом остаётся). */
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

    public synchronized Path localPathFor(ContentItem item) {
        load();
        Entry e = entries.get(item.key());
        if (e != null && e.localFile != null && !e.localFile.isEmpty()) {
            Path p = pathFor(item.kind, e.localFile);
            if (Files.exists(p)) return p;
        }
        Path fallback = pathFor(item.kind, defaultLocalFile(item));
        return Files.exists(fallback) ? fallback : null;
    }

    public synchronized String localFileFor(ContentItem item) {
        Path p = localPathFor(item);
        return p == null ? "" : p.getFileName().toString();
    }

    public synchronized Status status(ContentItem item) {
        load();
        Entry e = entries.get(item.key());
        if (e != null) {
            Path local = pathFor(item.kind, e.localFile);
            if (Files.exists(local)) {
                if (item.sha256 != null && !item.sha256.equalsIgnoreCase(e.sha256)) {
                    return Status.UPDATE;
                }
                return Status.INSTALLED;
            }
        }
        Path local = pathFor(item.kind, defaultLocalFile(item));
        if (Files.exists(local)) {
            String sha = localSha(item.kind, local);
            if (item.sha256 != null && item.sha256.equalsIgnoreCase(sha)) return Status.INSTALLED;
            return Status.LOCAL;
        }
        return Status.NOT_INSTALLED;
    }

    public synchronized boolean isLocallyModified(ContentItem item) {
        load();
        Entry e = entries.get(item.key());
        if (e == null) return false;
        Path local = pathFor(item.kind, e.localFile);
        if (!Files.exists(local)) return false;
        String sha = localSha(item.kind, local);
        return sha != null && !sha.isEmpty() && !sha.equalsIgnoreCase(e.sha256);
    }

    public synchronized Conflict checkConflict(ContentItem item) {
        load();
        Entry e = entries.get(item.key());
        String localFile;
        Path local;
        boolean registered = false;
        if (e != null && e.localFile != null && !e.localFile.isEmpty() && Files.exists(pathFor(item.kind, e.localFile))) {
            localFile = e.localFile;
            local = pathFor(item.kind, localFile);
            registered = true;
        } else {
            localFile = defaultLocalFile(item);
            local = pathFor(item.kind, localFile);
            if (!Files.exists(local)) {
                return new Conflict(false, false, false, false, "", "");
            }
        }
        String localSha = localSha(item.kind, local);
        if (registered) {
            if (item.sha256 != null && item.sha256.equalsIgnoreCase(localSha)) {
                return new Conflict(false, false, false, true, localFile, "");
            }
            if (e.sha256 != null && item.sha256 != null && item.sha256.equalsIgnoreCase(e.sha256)) {
                // удалённая версия та же, что установлена, но файл изменён локально
                return new Conflict(false, false, true, true, localFile, "");
            }
            boolean clean = localSha != null && !localSha.isEmpty() && localSha.equalsIgnoreCase(e.sha256);
            if (clean) {
                return new Conflict(false, true, false, false, localFile, "");
            }
            return new Conflict(true, true, true, false, localFile,
                    "The local copy was modified. Replace it with the repository version?");
        }
        if (item.sha256 != null && item.sha256.equalsIgnoreCase(localSha)) {
            return new Conflict(false, false, false, true, localFile, "");
        }
        return new Conflict(true, false, false, false, localFile,
                "A different local file with the same name already exists.");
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

    public synchronized void markInstalled(ContentItem item, String localFile) {
        load();
        Entry e = new Entry();
        e.kind = item.kind.name();
        e.id = item.id;
        e.name = item.name;
        e.localFile = localFile;
        e.sha256 = item.sha256 == null ? "" : item.sha256;
        e.version = item.version;
        e.installedAt = System.currentTimeMillis();
        entries.put(item.key(), e);
        save();
    }

    // ============================================================
    // Хеши локальных файлов
    // ============================================================

    private String localSha(ContentItem.Kind kind, Path path) {
        if (kind == ContentItem.Kind.TEXTUREPACK) {
            return packDigest(path);
        }
        return fileShaCached(path);
    }

    private String fileShaCached(Path path) {
        try {
            long mtime = Files.getLastModifiedTime(path).toMillis();
            long size = Files.size(path);
            String key = path.toAbsolutePath().normalize() + "|" + mtime + "|" + size;
            String cached = shaCache.get(key);
            if (cached != null) return cached;
            String sha = sha256(path);
            if (shaCache.size() > 512) shaCache.clear();
            shaCache.put(key, sha);
            return sha;
        } catch (Exception e) {
            return "";
        }
    }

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
