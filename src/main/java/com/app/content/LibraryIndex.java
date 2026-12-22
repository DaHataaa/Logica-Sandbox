package com.app.content;

import com.app.circuit.CircuitDefinition;
import com.app.circuit.CircuitLibrary;
import com.app.core.MapManager;
import com.app.graphics.DefaultTheme;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Единый снимок библиотеки: каталог (онлайн) + реестр установленного + файлы в data/.
 * Порядок: обновления -> установленные/локальные -> доступные онлайн, внутри групп по алфавиту.
 */
public final class LibraryIndex {
    /** Порядок карточек в ленте: мои (обновления, затем установленные/локальные), потом каталог. */
    public static final Comparator<LibraryEntry> ORDER = Comparator
            .comparingInt((LibraryEntry e) -> e.status.sortGroup())
            .thenComparing(e -> e.displayTitle().toLowerCase(Locale.ROOT))
            .thenComparingInt(e -> e.kind.ordinal())
            .thenComparing(e -> e.key);

    public final List<LibraryEntry> entries;
    public final boolean catalogPresent;
    public final boolean catalogLoading;
    public final String catalogError;
    public final boolean fromCache;
    public final long refreshedAt;

    private LibraryIndex(List<LibraryEntry> entries, boolean catalogPresent, boolean catalogLoading,
                         String catalogError, boolean fromCache, long refreshedAt) {
        this.entries = Collections.unmodifiableList(entries);
        this.catalogPresent = catalogPresent;
        this.catalogLoading = catalogLoading;
        this.catalogError = catalogError == null ? "" : catalogError;
        this.fromCache = fromCache;
        this.refreshedAt = refreshedAt;
    }

    public LibraryEntry findByKey(String key) {
        if (key == null) return null;
        for (LibraryEntry e : entries) if (key.equals(e.key)) return e;
        return null;
    }

    public int countLocal() {
        int n = 0;
        for (LibraryEntry e : entries) if (e.isLocal()) n++;
        return n;
    }

    public int countUpdates() {
        int n = 0;
        for (LibraryEntry e : entries) if (e.status == LibraryEntry.Status.UPDATE) n++;
        return n;
    }

    public int countKind(ContentItem.Kind kind) {
        int n = 0;
        for (LibraryEntry e : entries) if (e.kind == kind) n++;
        return n;
    }

    public static String localKey(ContentItem.Kind kind, String localFile) {
        return "LOCAL|" + kind.name() + "|" + (localFile == null ? "" : localFile.toLowerCase(Locale.ROOT));
    }

    public static LibraryIndex load() {
        ContentService service = ContentService.get();
        ContentCatalog catalog = service.getCatalog();
        ContentState state = ContentState.get();
        state.load();

        List<ContentItem> items = catalog == null ? Collections.emptyList() : catalog.items;

        // --- Локальные файлы на диске ---
        List<String> mapFiles = listFiles(ContentState.mapsDir(), ".logicmap");
        Map<String, MapManager.MapStats> mapStats = new LinkedHashMap<>();
        for (String f : mapFiles) {
            String stem = stemOf(f);
            MapManager.MapStats st = MapManager.getMapStats(stem);
            if (st != null) mapStats.put(f.toLowerCase(Locale.ROOT), st);
        }

        Map<String, CircuitDefinition> circuitsByFile = new LinkedHashMap<>();
        Map<String, Path> circuitPaths = new LinkedHashMap<>();
        for (CircuitDefinition def : CircuitLibrary.loadAll()) {
            Path file = CircuitLibrary.fileOf(def.id);
            if (file == null) continue;
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            circuitsByFile.put(name, def);
            circuitPaths.put(name, file);
        }

        List<Path> packDirs = listDirs(ContentState.packsDir());
        List<String> scriptFiles = listFiles(ContentState.scriptsDir(), ".logicscript");

        java.util.Set<String> claimedMaps = new java.util.HashSet<>();
        java.util.Set<String> claimedCircuits = new java.util.HashSet<>();
        java.util.Set<String> claimedScripts = new java.util.HashSet<>();
        java.util.Set<String> claimedPacks = new java.util.HashSet<>();

        List<LibraryEntry> out = new ArrayList<>();
        for (ContentItem item : items) {
            ContentState.Status st = state.status(item);
            Path localPath = state.localPathFor(item);
            String localFile = localPath == null ? "" : localPath.getFileName().toString();
            boolean localModified = false;
            LibraryEntry.Status status;
            switch (st) {
                case INSTALLED:
                    localModified = state.isLocallyModified(item);
                    status = localModified ? LibraryEntry.Status.INSTALLED_MODIFIED : LibraryEntry.Status.INSTALLED;
                    break;
                case UPDATE:
                    localModified = state.isLocallyModified(item);
                    status = LibraryEntry.Status.UPDATE;
                    break;
                case LOCAL:
                    status = LibraryEntry.Status.LOCAL;
                    break;
                default:
                    status = LibraryEntry.Status.AVAILABLE;
            }
            if (localPath == null) {
                localFile = "";
                status = LibraryEntry.Status.AVAILABLE;
                localModified = false;
            } else {
                String lf = localFile.toLowerCase(Locale.ROOT);
                switch (item.kind) {
                    case MAP: claimedMaps.add(lf); break;
                    case CIRCUIT: claimedCircuits.add(lf); break;
                    case SCRIPT: claimedScripts.add(lf); break;
                    default: claimedPacks.add(lf);
                }
            }

            MapManager.MapStats ms = null;
            CircuitDefinition cd = null;
            Map<String, String> colors = null;
            List<String> sprites = null;
            long size = item.size;
            if (localPath != null) {
                switch (item.kind) {
                    case MAP:
                        ms = mapStats.get(localFile.toLowerCase(Locale.ROOT));
                        size = fileSize(localPath, size);
                        break;
                    case CIRCUIT:
                        cd = circuitsByFile.get(localFile.toLowerCase(Locale.ROOT));
                        size = fileSize(localPath, size);
                        break;
                    case SCRIPT:
                        size = fileSize(localPath, size);
                        break;
                    default:
                        Map<String, String> localColors = readColors(localPath);
                        List<String> localSprites = scanSprites(localPath);
                        colors = localColors.isEmpty() ? item.colors : localColors;
                        sprites = localSprites.isEmpty() ? item.sprites : localSprites;
                        if (size <= 0) size = dirSize(localPath);
                }
            } else if (item.kind == ContentItem.Kind.TEXTUREPACK) {
                colors = item.colors;
                sprites = item.sprites;
            }

            out.add(new LibraryEntry(
                    item, item.kind, item.key(),
                    item.displayTitle(), item.name, item.description, item.author, item.tags,
                    status, localModified, localPath, localFile,
                    size, item.version, item.updated,
                    ms, cd, colors, sprites));
        }

        // --- Чисто локальные элементы, не привязанные к каталогу ---
        for (String f : mapFiles) {
            String lf = f.toLowerCase(Locale.ROOT);
            if (claimedMaps.contains(lf)) continue;
            Path p = ContentState.mapsDir().resolve(f);
            String stem = stemOf(f);
            out.add(new LibraryEntry(
                    null, ContentItem.Kind.MAP, localKey(ContentItem.Kind.MAP, f),
                    stem, stem, "", "", Collections.emptyList(),
                    LibraryEntry.Status.LOCAL, false, p, f,
                    fileSize(p, 0), 0, "",
                    mapStats.get(lf), null, null, null));
        }
        for (Map.Entry<String, CircuitDefinition> en : circuitsByFile.entrySet()) {
            if (claimedCircuits.contains(en.getKey())) continue;
            CircuitDefinition d = en.getValue();
            Path p = circuitPaths.get(en.getKey());
            String fileName = p == null ? en.getKey() : p.getFileName().toString();
            String stem = stemOf(fileName);
            String title = d.name == null || d.name.trim().isEmpty() ? stem : d.name.trim();
            out.add(new LibraryEntry(
                    null, ContentItem.Kind.CIRCUIT, localKey(ContentItem.Kind.CIRCUIT, fileName),
                    title, title, d.description == null ? "" : d.description, "", Collections.emptyList(),
                    LibraryEntry.Status.LOCAL, false, p, fileName,
                    fileSize(p, 0), 0, "",
                    null, d, null, null));
        }
        for (String f : scriptFiles) {
            String lf = f.toLowerCase(Locale.ROOT);
            if (claimedScripts.contains(lf)) continue;
            Path p = ContentState.scriptsDir().resolve(f);
            String stem = stemOf(f);
            String description = localScriptDescription(p);
            out.add(new LibraryEntry(
                    null, ContentItem.Kind.SCRIPT, localKey(ContentItem.Kind.SCRIPT, f),
                    stem, stem, description, "", Collections.emptyList(),
                    LibraryEntry.Status.LOCAL, false, p, f,
                    fileSize(p, 0), 0, "",
                    null, null, null, null));
        }
        for (Path dir : packDirs) {
            String name = dir.getFileName().toString();
            String lf = name.toLowerCase(Locale.ROOT);
            if (claimedPacks.contains(lf)) continue;
            // Пустая/битая папка без colors.json не считается локальным паком.
            if (!Files.isRegularFile(dir.resolve("colors.json"))) continue;
            claimedPacks.add(lf);
            Map<String, String> colors = readColors(dir);
            List<String> sprites = scanSprites(dir);
            String author = colors.getOrDefault("author", "");
            out.add(new LibraryEntry(
                    null, ContentItem.Kind.TEXTUREPACK, localKey(ContentItem.Kind.TEXTUREPACK, name),
                    name, name, "", author, Collections.emptyList(),
                    LibraryEntry.Status.LOCAL, false, dir, name,
                    dirSize(dir), 0, "",
                    null, null, colors, sprites));
        }

        // Встроенная тема Classic всегда доступна как локальный оригинальный текстурпак,
        // но не создаёт файлов в data/texturepacks. Если локальный Classic скачан/подписан,
        // его запись выше уже заняла это место.
        if (!claimedPacks.contains(DefaultTheme.PACK_NAME.toLowerCase(Locale.ROOT))) {
            Path builtInDir = ContentState.packsDir().resolve(DefaultTheme.PACK_NAME);
            out.add(new LibraryEntry(
                    null, ContentItem.Kind.TEXTUREPACK,
                    localKey(ContentItem.Kind.TEXTUREPACK, DefaultTheme.PACK_NAME),
                    DefaultTheme.PACK_NAME, DefaultTheme.PACK_NAME,
                    "Original Classic theme bundled with the app", "Danila Khatuncev", Collections.emptyList(),
                    LibraryEntry.Status.LOCAL, false, builtInDir, DefaultTheme.PACK_NAME,
                    0, 0, "",
                    null, null, DefaultTheme.colorsMap(),
                    java.util.Arrays.asList(DefaultTheme.spriteNames()), true));
        }

        out.sort(ORDER);
        return new LibraryIndex(out, catalog != null, service.isLoading(), service.getLastError(),
                service.isFromCache(), service.getLastRefreshAt());
    }

    // ============================================================
    // Сканирование диска
    // ============================================================

    private static List<String> listFiles(Path dir, String ext) {
        if (dir == null || !Files.isDirectory(dir)) return Collections.emptyList();
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.toLowerCase(Locale.ROOT).endsWith(ext))
                    .filter(n -> !n.startsWith("."))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .collect(Collectors.toList());
        } catch (IOException e) {
            return Collections.emptyList();
        }
    }

    private static List<Path> listDirs(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return Collections.emptyList();
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isDirectory)
                    .filter(p -> !p.getFileName().toString().startsWith("."))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        } catch (IOException e) {
            return Collections.emptyList();
        }
    }

    public static String stemOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    public static List<String> scanSprites(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            s.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.toLowerCase(Locale.ROOT).endsWith(".png"))
                    .filter(n -> !n.startsWith("."))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .forEach(n -> out.add(stemOf(n)));
        } catch (IOException ignored) {
        }
        return out;
    }

    /** Читает colors.json пака как есть (все ключи, включая author). */
    public static Map<String, String> readColors(Path dir) {
        Map<String, String> out = new LinkedHashMap<>();
        if (dir == null || !Files.isDirectory(dir)) return out;
        Path f = dir.resolve("colors.json");
        if (!Files.isRegularFile(f)) return out;
        try {
            JsonElement el = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8));
            if (el == null || !el.isJsonObject()) return out;
            JsonObject o = el.getAsJsonObject();
            for (Map.Entry<String, JsonElement> en : o.entrySet()) {
                try {
                    out.put(en.getKey(), en.getValue().getAsString());
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Упорядоченные подписи для сетки спрайтов пака. */
    public static List<String> orderedSprites(List<String> sprites) {
        List<String> out = new ArrayList<>();
        for (String s : ContentInstaller.REQUIRED_SPRITES) {
            if (sprites != null && sprites.contains(s)) out.add(s);
        }
        if (sprites != null) {
            List<String> rest = new ArrayList<>(sprites);
            rest.removeAll(out);
            Collections.sort(rest, String.CASE_INSENSITIVE_ORDER);
            out.addAll(rest);
        }
        return out;
    }

    /** Первая строка-комментарий скрипта как описание для карточки (если есть). */
    private static String localScriptDescription(Path p) {
        try (java.io.BufferedReader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            String line;
            int n = 0;
            while ((line = r.readLine()) != null && n++ < 5) {
                String s = line.trim();
                if (s.startsWith("//")) {
                    s = s.substring(2).trim();
                    if (!s.isEmpty()) return s.length() > 140 ? s.substring(0, 140) : s;
                } else if (!s.isEmpty()) {
                    break;
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static long fileSize(Path p, long fallback) {
        try {
            return Files.isRegularFile(p) ? Files.size(p) : fallback;
        } catch (IOException e) {
            return fallback;
        }
    }

    private static long dirSize(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return 0;
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).mapToLong(p -> {
                try { return Files.size(p); } catch (IOException e) { return 0; }
            }).sum();
        } catch (IOException e) {
            return 0;
        }
    }
}
