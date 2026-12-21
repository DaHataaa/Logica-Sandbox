package com.app.content;

import com.app.circuit.CircuitDefinition;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Скачивание и установка элементов каталога (карты, схемы, текстурпаки).
 * Все файлы проверяются по размеру и SHA-256, записываются атомарно.
 */
public final class ContentInstaller {
    public interface ProgressListener {
        void onProgress(double fraction, String message);
    }

    public enum ConflictPolicy { REPLACE, KEEP_BOTH }

    public static final class Result {
        public final String localFile;
        public final String message;

        Result(String localFile, String message) {
            this.localFile = localFile == null ? "" : localFile;
            this.message = message == null ? "" : message;
        }
    }

    public static final String[] REQUIRED_SPRITES = {
            "arrow", "getter", "bridge", "peg", "power", "not", "or", "and", "xor", "text"
    };

    private ContentInstaller() {
    }

    /** Скачать и подписаться: локальная копия привязывается к каталогу и получает обновления. */
    public static Result install(ContentItem item, ConflictPolicy policy, ProgressListener listener) throws Exception {
        return installInternal(item, policy, listener, true);
    }

    /** Скачать только локальную копию: файл сохраняется в data/, но не привязывается к каталогу. */
    public static Result installLocal(ContentItem item, ConflictPolicy policy, ProgressListener listener) throws Exception {
        return installInternal(item, policy, listener, false);
    }

    private static Result installInternal(ContentItem item, ConflictPolicy policy, ProgressListener listener,
                                          boolean subscribe) throws Exception {
        if (item == null) throw new IOException("No item selected.");
        ConflictPolicy pol = policy == null ? ConflictPolicy.REPLACE : policy;
        ContentState state = ContentState.get();
        ContentState.Conflict conflict = state.checkConflict(item);
        if (conflict.alreadyInstalled && !conflict.conflict) {
            String lf = conflict.existingLocalFile.isEmpty()
                    ? ContentState.defaultLocalFile(item) : conflict.existingLocalFile;
            if (subscribe) {
                if (!lf.equalsIgnoreCase(conflict.existingLocalFile) || state.entryFor(item) == null
                        || !item.sha256.equalsIgnoreCase(state.entryFor(item).sha256)) {
                    state.markInstalled(item, lf);
                }
                return new Result(lf, "Already subscribed.");
            }
            return new Result(lf, "Local copy already exists.");
        }
        String base = conflict.existingLocalFile.isEmpty()
                ? ContentState.defaultLocalFile(item) : conflict.existingLocalFile;
        String targetFile;
        if (pol == ConflictPolicy.KEEP_BOTH && (conflict.conflict || conflict.localModified)) {
            targetFile = state.uniqueLocalFile(item, ContentState.defaultLocalFile(item));
        } else {
            targetFile = base;
        }

        notify(listener, 0.0, "Starting...");
        installTarget(item, targetFile, listener);
        if (subscribe) state.markInstalled(item, targetFile);
        notify(listener, 1.0, "Installed");
        return new Result(targetFile, (subscribe ? "Subscribed to " : "Downloaded ") + item.displayTitle());
    }

    /** Принудительно заменяет локальную копию версией из каталога (сброс локальных изменений). */
    public static Result resetToRepository(ContentItem item, ProgressListener listener) throws Exception {
        if (item == null) throw new IOException("No item selected.");
        ContentState state = ContentState.get();
        ContentState.Conflict conflict = state.checkConflict(item);
        String targetFile = conflict.existingLocalFile.isEmpty()
                ? ContentState.defaultLocalFile(item) : conflict.existingLocalFile;
        notify(listener, 0.0, "Starting...");
        installTarget(item, targetFile, listener);
        state.markInstalled(item, targetFile);
        notify(listener, 1.0, "Installed");
        return new Result(targetFile, "Restored " + item.displayTitle());
    }

    private static void installTarget(ContentItem item, String targetFile, ProgressListener listener) throws Exception {
        if (item.kind == ContentItem.Kind.TEXTUREPACK) {
            installTexturePack(item, targetFile, listener);
        } else {
            installSingleFile(item, targetFile, listener);
        }
    }

    private static void installSingleFile(ContentItem item, String targetFile, ProgressListener listener) throws Exception {
        Path dir = ContentState.dirFor(item.kind);
        Files.createDirectories(dir);
        Path target = dir.resolve(targetFile);
        String url = ContentService.resourceUrl(item.file);
        Path temp = dir.resolve("." + targetFile + ".part-" + System.nanoTime());
        try {
            downloadTo(url, temp, item.size, item.sha256, (done, total) -> {
                if (total > 0) {
                    double frac = Math.min(0.86, 0.86 * done / total);
                    int pct = (int) Math.round(100.0 * done / total);
                    notify(listener, frac, "Downloading " + item.displayTitle() + "... " + pct + "%");
                }
            });
            if (item.kind == ContentItem.Kind.MAP) validateMap(temp);
            else if (item.kind == ContentItem.Kind.SCRIPT) validateScript(temp);
            else validateCircuit(temp);
            notify(listener, 0.94, "Installing...");
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try { Files.deleteIfExists(temp); } catch (Exception ignored) {}
        }
    }

    private static void validateMap(Path file) throws IOException {
        String head;
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = in.readNBytes(8192);
            head = new String(buf, StandardCharsets.UTF_8);
        }
        if (head.startsWith("\uFEFF")) head = head.substring(1);
        if (!head.startsWith("#LOGICMAP")) throw new IOException("Downloaded file is not a Logica map.");
        if (!head.contains("size=") || !head.contains("layers=") || !head.contains("---")) {
            throw new IOException("Downloaded map is corrupted.");
        }
    }

    private static void validateScript(Path file) throws IOException {
        if (Files.size(file) <= 0) throw new IOException("Downloaded script is empty.");
        byte[] bytes = Files.readAllBytes(file);
        for (byte b : bytes) {
            if (b == 0) throw new IOException("Downloaded script is not a text file.");
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.trim().isEmpty()) throw new IOException("Downloaded script is empty.");
    }

    private static void validateCircuit(Path file) throws IOException {
        CircuitDefinition def;
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            def = new Gson().fromJson(reader, CircuitDefinition.class);
        } catch (Exception e) {
            throw new IOException("Downloaded circuit is not valid JSON.");
        }
        if (def == null || def.blocks == null || def.blocks.length == 0 || def.width <= 0 || def.height <= 0) {
            throw new IOException("Downloaded circuit has no blocks.");
        }
        if (def.name == null || def.name.trim().isEmpty()) {
            throw new IOException("Downloaded circuit has no name.");
        }
    }

    private static void installTexturePack(ContentItem item, String targetFile, ProgressListener listener) throws Exception {
        Path packs = ContentState.packsDir();
        Files.createDirectories(packs);
        Path target = packs.resolve(targetFile);
        Path tempDir = packs.resolve(".tmp-" + targetFile + "-" + System.nanoTime());
        long totalBytes = 0;
        for (ContentItem.PackFile f : item.files) totalBytes += Math.max(0, f.size);
        if (totalBytes <= 0) totalBytes = Math.max(1, item.size);
        final long total = totalBytes;
        final long[] doneBytes = {0};
        boolean installed = false;
        Path oldDir = null;
        try {
            for (ContentItem.PackFile f : item.files) {
                String rel = f.path.replace('\\', '/');
                if (rel.isEmpty() || rel.startsWith("/") || rel.contains("..")) {
                    throw new IOException("Unsafe file path in texture pack.");
                }
                Path dest = tempDir.resolve(rel).normalize();
                if (!dest.startsWith(tempDir)) throw new IOException("Unsafe file path in texture pack.");
                Path parent = dest.getParent();
                if (parent != null) Files.createDirectories(parent);
                String url = ContentService.packFileUrl(item, rel);
                final long baseDone = doneBytes[0];
                downloadTo(url, dest, f.size, f.sha256, (done, fileTotal) -> {
                    doneBytes[0] = baseDone + Math.min(done, Math.max(0, f.size));
                    double frac = Math.min(0.86, 0.86 * Math.min(doneBytes[0], total) / total);
                    int pct = (int) Math.round(100.0 * Math.min(doneBytes[0], total) / total);
                    notify(listener, frac, "Downloading " + item.displayTitle() + "... " + pct + "%");
                });
                doneBytes[0] = baseDone + Math.max(0, f.size);
            }
            validateTexturePack(tempDir);
            notify(listener, 0.94, "Installing...");
            if (Files.exists(target)) {
                oldDir = packs.resolve(".old-" + targetFile + "-" + System.nanoTime());
                Files.move(target, oldDir);
            }
            try {
                Files.move(tempDir, target);
                installed = true;
            } catch (IOException ex) {
                if (oldDir != null && Files.exists(oldDir) && !Files.exists(target)) {
                    try { Files.move(oldDir, target); } catch (Exception ignored) {}
                    oldDir = null;
                }
                throw ex;
            }
        } finally {
            if (!installed) deleteTreeQuiet(tempDir);
            else if (oldDir != null) deleteTreeQuiet(oldDir);
        }
    }

    private static void validateTexturePack(Path dir) throws IOException {
        Path colors = dir.resolve("colors.json");
        if (!Files.isRegularFile(colors)) throw new IOException("Texture pack has no colors.json.");
        try {
            JsonElement el = JsonParser.parseString(Files.readString(colors, StandardCharsets.UTF_8));
            if (el == null || !el.isJsonObject()) throw new IOException("Texture pack colors.json is invalid.");
            JsonObject o = el.getAsJsonObject();
            for (String key : new String[]{"background", "grid", "signal_on", "arrow", "bridge", "not", "power"}) {
                if (!o.has(key) || !o.get(key).isJsonPrimitive()) {
                    throw new IOException("Texture pack colors.json is missing '" + key + "'.");
                }
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Texture pack colors.json is invalid.");
        }
        for (String s : REQUIRED_SPRITES) {
            Path sp = dir.resolve(s + ".png");
            if (!Files.isRegularFile(sp) || Files.size(sp) == 0) {
                throw new IOException("Texture pack is missing sprite " + s + ".png.");
            }
        }
    }

    private interface ProgressSink {
        void progress(long done, long total);
    }

    private static void downloadTo(String url, Path dest, long expectedSize, String expectedSha,
                                   ProgressSink sink) throws Exception {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (Exception e) {
            throw new IOException("Invalid download URL.");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean localTest = ContentService.indexUrl().startsWith("file:");
        if ("file".equals(scheme)) {
            if (!localTest) throw new IOException("Unexpected download URL.");
            Path src = Path.of(uri);
            if (!Files.isRegularFile(src)) throw new IOException("File not found: " + src.getFileName());
            try (InputStream in = Files.newInputStream(src);
                 OutputStream out = new BufferedOutputStream(Files.newOutputStream(dest))) {
                copy(in, out, expectedSize > 0 ? expectedSize : Files.size(src), sink);
            }
        } else if ("https".equals(scheme)) {
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!(host.equals("github.com") || host.endsWith(".githubusercontent.com"))) {
                throw new IOException("Unexpected download host.");
            }
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofMinutes(10))
                    .header("User-Agent", "Logica-Sandbox/" + com.app.AppVersion.current())
                    .GET()
                    .build();
            HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() != 200) throw new IOException("Download failed: HTTP " + resp.statusCode());
            long total = resp.headers().firstValueAsLong("Content-Length").orElse(expectedSize);
            if (total <= 0) total = expectedSize;
            try (InputStream in = resp.body(); OutputStream out = new BufferedOutputStream(Files.newOutputStream(dest))) {
                copy(in, out, total, sink);
            }
        } else {
            throw new IOException("Unsupported download URL.");
        }
        long size = Files.size(dest);
        if (expectedSize > 0 && size != expectedSize) {
            throw new IOException("Downloaded file has wrong size.");
        }
        if (expectedSha != null && !expectedSha.isEmpty()) {
            String sha = ContentState.sha256(dest);
            if (!sha.equalsIgnoreCase(expectedSha)) {
                throw new IOException("Downloaded file failed integrity check.");
            }
        }
    }

    private static void copy(InputStream in, OutputStream out, long total, ProgressSink sink) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long done = 0;
        int lastPct = -1;
        int r;
        while ((r = in.read(buf)) != -1) {
            out.write(buf, 0, r);
            done += r;
            if (sink != null) {
                int pct = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
                if (pct != lastPct || total <= 0) {
                    lastPct = pct;
                    sink.progress(done, total);
                }
            }
        }
        if (sink != null && lastPct != 100) sink.progress(done, total);
    }

    private static void notify(ProgressListener l, double fraction, String message) {
        if (l == null) return;
        try {
            l.onProgress(Math.max(0.0, Math.min(1.0, fraction)), message == null ? "" : message);
        } catch (Exception ignored) {
        }
    }

    private static void deleteTreeQuiet(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            List<Path> list = new ArrayList<>();
            s.sorted(Comparator.reverseOrder()).forEach(list::add);
            for (Path p : list) {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
        }
    }
}
