package com.app.content;

import com.app.Config;
import javafx.application.Platform;
import javafx.scene.image.Image;

import java.io.ByteArrayInputStream;
import java.io.IOException;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Загрузка PNG-превью карт/схем/паков и спрайтов текстурпаков с кэшированием в
 * data/content-cache/previews. Колбэки вызываются на FX-потоке.
 */
public final class ContentPreviewLoader {
    public interface Callback {
        void onLoaded(Image image);
    }

    /** Колбэк загрузки исходника карты/схемы для тематического превью (вызывается на FX-потоке). */
    public interface SourceCallback {
        void onLoaded(Path file, Object parsed);
    }

    private static final Object LOCK = new Object();
    private static final Map<String, Image> IMAGES = new HashMap<>();
    private static final Map<String, List<Callback>> PENDING = new HashMap<>();
    private static final Set<String> FAILED = new HashSet<>();
    private static final Map<String, Object> SOURCE_PARSED = new HashMap<>();
    private static final Map<String, List<SourceCallback>> PENDING_SOURCES = new HashMap<>();
    private static final Set<String> SOURCE_FAILED = new HashSet<>();
    private static final ExecutorService SOURCE_POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "logica-preview-source");
        t.setDaemon(true);
        return t;
    });
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private ContentPreviewLoader() {
    }

    private static Path cacheDir() {
        return Config.getDataDir().resolve("content-cache").resolve("previews");
    }

    private static String safe(String s) {
        String r = s == null ? "x" : s.replaceAll("[^A-Za-z0-9._-]", "_");
        if (r.length() > 70) r = r.substring(0, 70);
        return r;
    }

    private static String previewKey(ContentItem item) {
        return "p|" + item.key() + "|" + item.preview + "|" + item.version + "|" + item.sha256;
    }

    private static String spriteKey(ContentItem pack, String sprite) {
        return "s|" + pack.key() + "|" + pack.sha256 + "|" + sprite;
    }

    private static String sourceKey(ContentItem item) {
        return "src|" + item.key() + "|" + item.version + "|" + item.sha256 + "|" + item.size;
    }

    private static Path sourcesDir() {
        return Config.getDataDir().resolve("content-cache").resolve("sources");
    }

    public static Image getPreview(ContentItem item) {
        if (item == null || item.preview == null || item.preview.isEmpty()) return null;
        synchronized (LOCK) {
            return IMAGES.get(previewKey(item));
        }
    }

    public static Image getSprite(ContentItem pack, String sprite) {
        synchronized (LOCK) {
            return IMAGES.get(spriteKey(pack, sprite));
        }
    }

    public static void requestPreview(ContentItem item, Callback cb) {
        if (item == null || item.preview == null || item.preview.isEmpty()) return;
        String url = ContentService.resourceUrl(item.preview);
        String key = previewKey(item);
        String cacheName = "p_" + safe(item.kind.name() + "_" + item.id) + "_"
                + Integer.toHexString((url + "|" + item.version + "|" + item.sha256).hashCode()) + ".png";
        request(key, null, url, cacheName, cb);
    }

    public static void requestSprite(ContentItem pack, String sprite, Callback cb) {
        if (pack == null || sprite == null || sprite.isEmpty()) return;
        String key = spriteKey(pack, sprite);
        Path localDir = ContentState.get().localPathFor(pack);
        Path local = null;
        if (localDir != null && Files.isDirectory(localDir)) {
            Path f = localDir.resolve(sprite + ".png");
            if (Files.isRegularFile(f)) local = f;
        }
        String url = ContentService.packFileUrl(pack, sprite + ".png");
        String cacheName = "s_" + safe(pack.id) + "_" + sprite + "_" + Integer.toHexString(url.hashCode()) + ".png";
        request(key, local, url, cacheName, cb);
    }

    /** Загрузка спрайта из произвольного локального файла (для чисто локальных паков). */
    public static void requestSpriteFile(Path file, String key, Callback cb) {
        if (file == null || !Files.isRegularFile(file)) return;
        String k = "f|" + file.toAbsolutePath().normalize() + "|" + key;
        request(k, file, "", "unused", cb);
    }

    // ==================== Исходники карт/схем для тематических превью ====================

    /** Уже разобранный исходник элемента каталога (или null, если ещё не загружен). */
    public static Object getSource(ContentItem item) {
        if (item == null) return null;
        synchronized (LOCK) {
            return SOURCE_PARSED.get(sourceKey(item));
        }
    }

    /**
     * Загружает (и кеширует на диске) исходник карты/схемы из каталога, проверяя размер и SHA-256,
     * затем разбирает его для отрисовки превью текущей палитрой. Колбэк — на FX-потоке.
     */
    public static void requestSource(ContentItem item, SourceCallback cb) {
        if (item == null || item.file == null || item.file.isEmpty()) return;
        if (item.kind != ContentItem.Kind.MAP && item.kind != ContentItem.Kind.CIRCUIT
                && item.kind != ContentItem.Kind.SCRIPT) return;
        String key = sourceKey(item);
        Object parsed;
        boolean callNow = false, fail = false, pending = false;
        synchronized (LOCK) {
            parsed = SOURCE_PARSED.get(key);
            if (parsed != null) {
                callNow = true;
            } else if (SOURCE_FAILED.contains(key)) {
                fail = true;
            } else if (PENDING_SOURCES.containsKey(key)) {
                if (cb != null) PENDING_SOURCES.get(key).add(cb);
                pending = true;
            } else {
                List<SourceCallback> list = new ArrayList<>();
                if (cb != null) list.add(cb);
                PENDING_SOURCES.put(key, list);
            }
        }
        if (callNow) {
            fireSource(cb, parsed);
            return;
        }
        if (fail || pending) return;
        try {
            SOURCE_POOL.submit(() -> loadSource(item, key));
        } catch (Exception ex) {
            failSource(key);
        }
    }

    private static void loadSource(ContentItem item, String key) {
        Path cacheFile = null;
        try {
            String ext = item.kind == ContentItem.Kind.MAP ? ".logicmap"
                    : item.kind == ContentItem.Kind.SCRIPT ? ".logicscript" : ".logiccircuit";
            String shaPart = item.sha256 == null ? "" : item.sha256;
            if (shaPart.length() > 12) shaPart = shaPart.substring(0, 12);
            String cacheName = "src_" + safe(item.kind.name() + "_" + item.id) + "_" + safe(shaPart) + ext;
            Path dir = sourcesDir();
            cacheFile = dir.resolve(cacheName);
            byte[] bytes = null;
            if (Files.isRegularFile(cacheFile)) {
                try {
                    byte[] cached = Files.readAllBytes(cacheFile);
                    if (validSourceBytes(item, cached)) bytes = cached;
                } catch (Exception ignored) {
                }
            }
            if (bytes == null) {
                bytes = fetchSource(item);
                if (!validSourceBytes(item, bytes)) throw new IOException("Source size or checksum mismatch");
                try {
                    Files.createDirectories(dir);
                    Path tmp = cacheFile.resolveSibling(cacheFile.getFileName().toString() + ".tmp-" + System.nanoTime());
                    Files.write(tmp, bytes);
                    try {
                        Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (IOException ex) {
                        Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (Exception ignored) {
                }
            }
            Object parsed = LibraryPreviewRenderer.parseSource(item.kind, cacheFile);
            if (parsed == null) throw new IOException("Could not parse preview source");
            final Object p = parsed;
            Platform.runLater(() -> finishSource(key, p));
        } catch (Throwable ex) {
            Platform.runLater(() -> failSource(key));
        }
    }

    private static boolean validSourceBytes(ContentItem item, byte[] bytes) {
        if (bytes == null || bytes.length == 0) return false;
        if (item.size > 0 && bytes.length != item.size) return false;
        if (item.sha256 != null && !item.sha256.isEmpty()) {
            String sha = ContentState.sha256Bytes(bytes);
            if (!sha.equalsIgnoreCase(item.sha256)) return false;
        }
        return true;
    }

    private static byte[] fetchSource(ContentItem item) throws Exception {
        String url = ContentService.resourceUrl(item.file);
        URI uri = URI.create(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("file".equals(scheme)) {
            if (!ContentService.indexUrl().startsWith("file:")) throw new IOException("Unexpected download URL");
            return Files.readAllBytes(Path.of(uri));
        }
        if (!"https".equals(scheme)) throw new IOException("Unsupported download URL");
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!(host.equals("github.com") || host.endsWith(".githubusercontent.com"))) {
            throw new IOException("Unexpected download host");
        }
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(40))
                .header("User-Agent", "Logica-Sandbox/" + com.app.AppVersion.current())
                .GET()
                .build();
        HttpResponse<byte[]> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofByteArray());
        if (resp.statusCode() != 200) throw new IOException("HTTP " + resp.statusCode());
        return resp.body();
    }

    private static void finishSource(String key, Object parsed) {
        List<SourceCallback> cbs;
        synchronized (LOCK) {
            cbs = PENDING_SOURCES.remove(key);
            SOURCE_PARSED.put(key, parsed);
        }
        if (cbs != null) {
            for (SourceCallback cb : cbs) fireSource(cb, parsed);
        }
    }

    private static void failSource(String key) {
        synchronized (LOCK) {
            PENDING_SOURCES.remove(key);
            SOURCE_FAILED.add(key);
        }
    }

    private static void fireSource(SourceCallback cb, Object parsed) {
        if (cb == null || parsed == null) return;
        try {
            cb.onLoaded(null, parsed);
        } catch (Exception ignored) {
        }
    }

    private static void request(String key, Path localFile, String url, String cacheName, Callback cb) {
        boolean callNow = false;
        Image existing;
        synchronized (LOCK) {
            existing = IMAGES.get(key);
            if (existing != null) {
                callNow = true;
            } else if (FAILED.contains(key)) {
                return;
            } else if (PENDING.containsKey(key)) {
                if (cb != null) PENDING.get(key).add(cb);
                return;
            } else {
                List<Callback> list = new ArrayList<>();
                if (cb != null) list.add(cb);
                PENDING.put(key, list);
            }
        }
        if (callNow) {
            fire(cb, existing);
            return;
        }
        final Image cachedImg = existing;
        if (cachedImg != null) return;
        Thread t = new Thread(() -> load(key, localFile, url, cacheName), "logica-preview-load");
        t.setDaemon(true);
        t.start();
    }

    private static void load(String key, Path localFile, String url, String cacheName) {
        try {
            byte[] bytes = null;
            Path cache = cacheDir().resolve(cacheName);
            if (localFile == null && Files.isRegularFile(cache)) {
                bytes = Files.readAllBytes(cache);
                if (!looksLikeImage(bytes)) bytes = null;
            }
            if (bytes == null) {
                if (localFile != null && Files.isRegularFile(localFile)) {
                    bytes = Files.readAllBytes(localFile);
                } else if (url.startsWith("file:")) {
                    bytes = Files.readAllBytes(Path.of(URI.create(url)));
                } else {
                    HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(20))
                            .header("User-Agent", "Logica-Sandbox/" + com.app.AppVersion.current())
                            .GET()
                            .build();
                    HttpResponse<byte[]> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofByteArray());
                    if (resp.statusCode() != 200) throw new IOException("HTTP " + resp.statusCode());
                    bytes = resp.body();
                }
                if (!looksLikeImage(bytes)) throw new IOException("Unsupported image format");
                if (localFile == null) {
                    try {
                        Files.createDirectories(cache.getParent());
                        Path tmp = cache.resolveSibling(cache.getFileName().toString() + ".tmp");
                        Files.write(tmp, bytes);
                        try {
                            Files.move(tmp, cache, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                        } catch (IOException ex) {
                            Files.move(tmp, cache, StandardCopyOption.REPLACE_EXISTING);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            final byte[] data = bytes;
            Platform.runLater(() -> finish(key, data));
        } catch (Throwable ex) {
            Platform.runLater(() -> fail(key));
        }
    }

    /** Спрайты в паках лежат с расширением .png, но исторически могут быть BMP — JavaFX декодирует по содержимому. */
    private static boolean looksLikeImage(byte[] b) {
        if (b == null || b.length < 8) return false;
        boolean png = (b[0] & 0xFF) == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47;
        boolean bmp = b[0] == 'B' && b[1] == 'M';
        return png || bmp;
    }

    private static void finish(String key, byte[] bytes) {
        Image img = null;
        try {
            img = new Image(new ByteArrayInputStream(bytes));
            if (img.isError() || img.getWidth() <= 0 || img.getHeight() <= 0) img = null;
        } catch (Exception ignored) {
        }
        List<Callback> cbs;
        synchronized (LOCK) {
            cbs = PENDING.remove(key);
            if (img != null) IMAGES.put(key, img);
            else FAILED.add(key);
        }
        if (img != null && cbs != null) {
            for (Callback cb : cbs) {
                try {
                    cb.onLoaded(img);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static void fail(String key) {
        synchronized (LOCK) {
            PENDING.remove(key);
            FAILED.add(key);
        }
    }

    private static void fire(Callback cb, Image img) {
        if (cb == null || img == null) return;
        try {
            cb.onLoaded(img);
        } catch (Exception ignored) {
        }
    }

    public static void clearFailures() {
        synchronized (LOCK) {
            FAILED.clear();
            SOURCE_FAILED.clear();
        }
    }
}
