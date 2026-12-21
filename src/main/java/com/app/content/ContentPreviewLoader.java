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

/**
 * Загрузка PNG-превью карт/схем/паков и спрайтов текстурпаков с кэшированием в
 * data/content-cache/previews. Колбэки вызываются на FX-потоке.
 */
public final class ContentPreviewLoader {
    public interface Callback {
        void onLoaded(Image image);
    }

    private static final Object LOCK = new Object();
    private static final Map<String, Image> IMAGES = new HashMap<>();
    private static final Map<String, List<Callback>> PENDING = new HashMap<>();
    private static final Set<String> FAILED = new HashSet<>();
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
        return "p|" + item.key() + "|" + item.preview;
    }

    private static String spriteKey(ContentItem pack, String sprite) {
        return "s|" + pack.key() + "|" + pack.sha256 + "|" + sprite;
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
        String cacheName = "p_" + safe(item.kind.name() + "_" + item.id) + "_" + Integer.toHexString(url.hashCode()) + ".png";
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
        }
    }
}
