package com.app.content;

import com.app.AppVersion;
import com.app.Config;
import javafx.application.Platform;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Загрузка каталога community-контента с GitHub и кэширование index.json в data/content-cache.
 */
public final class ContentService {
    public static final String REPO = "DaHataaa/Logica-Sandbox-Content";
    public static final String DEFAULT_INDEX_URL =
            "https://raw.githubusercontent.com/DaHataaa/Logica-Sandbox-Content/main/index.json";
    public static final String REPO_URL = "https://github.com/DaHataaa/Logica-Sandbox-Content";

    public static final class Result {
        public final ContentCatalog catalog;
        public final String error;
        public final boolean fromCache;

        Result(ContentCatalog catalog, String error, boolean fromCache) {
            this.catalog = catalog;
            this.error = error == null ? "" : error;
            this.fromCache = fromCache;
        }

        public boolean ok() {
            return catalog != null && error.isEmpty();
        }
    }

    private static final ContentService INSTANCE = new ContentService();

    private final Object lock = new Object();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<Result>> callbacks = new ArrayList<>();

    private volatile ContentCatalog catalog;
    private volatile boolean loading = false;
    private volatile boolean fromCache = false;
    private volatile String lastError = "";
    private volatile long lastRefreshAt = 0L;
    private boolean cacheChecked = false;

    private ContentService() {
    }

    public static ContentService get() {
        return INSTANCE;
    }

    public static String indexUrl() {
        return System.getProperty("logica.content.indexUrl", DEFAULT_INDEX_URL);
    }

    public ContentCatalog getCatalog() {
        ensureCacheLoaded();
        return catalog;
    }

    public boolean isLoading() {
        return loading;
    }

    public boolean isFromCache() {
        return fromCache;
    }

    public String getLastError() {
        return lastError;
    }

    public long getLastRefreshAt() {
        return lastRefreshAt;
    }

    public void addListener(Runnable r) {
        if (r != null && !listeners.contains(r)) listeners.add(r);
    }

    public void removeListener(Runnable r) {
        listeners.remove(r);
    }

    private Path cacheFile() {
        return Config.getDataDir().resolve("content-cache").resolve("index.json");
    }

    private synchronized void ensureCacheLoaded() {
        if (cacheChecked) return;
        cacheChecked = true;
        if (catalog != null) return;
        ContentCatalog cached = readCache();
        if (cached != null) {
            catalog = cached;
            fromCache = true;
        }
    }

    private ContentCatalog readCache() {
        try {
            Path p = cacheFile();
            if (Files.isRegularFile(p)) {
                return ContentCatalog.parse(Files.readString(p, StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void writeCache(String text) {
        try {
            Path p = cacheFile();
            Files.createDirectories(p.getParent());
            Path tmp = p.resolveSibling("index.json.tmp");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception ignored) {
        }
    }

    /** Фоновая загрузка свежего каталога. При ошибке остаётся кэш (если был). */
    public void refresh(Consumer<Result> callback) {
        synchronized (lock) {
            if (callback != null) callbacks.add(callback);
            if (loading) return;
            loading = true;
        }
        notifyListeners();
        Thread t = new Thread(this::runRefresh, "logica-content-refresh");
        t.setDaemon(true);
        t.start();
    }

    private void runRefresh() {
        ContentCatalog fresh = null;
        String error = "";
        String text = null;
        try {
            text = fetchText(indexUrl());
            fresh = ContentCatalog.parse(text);
        } catch (Throwable ex) {
            String msg = ex.getMessage();
            error = (msg == null || msg.trim().isEmpty()) ? ex.getClass().getSimpleName() : msg.trim();
            if (error.length() > 160) error = error.substring(0, 157) + "...";
        }

        List<Consumer<Result>> cbs;
        synchronized (lock) {
            loading = false;
            lastRefreshAt = System.currentTimeMillis();
            if (fresh != null) {
                catalog = fresh;
                fromCache = false;
                lastError = "";
                if (text != null) writeCache(text);
            } else {
                lastError = error;
                if (catalog == null) {
                    ContentCatalog cached = readCache();
                    if (cached != null) {
                        catalog = cached;
                        fromCache = true;
                    }
                }
            }
            cbs = new ArrayList<>(callbacks);
            callbacks.clear();
        }
        Result result = new Result(catalog, error, fromCache);
        notifyListeners();
        if (!cbs.isEmpty()) {
            runOnFx(() -> {
                for (Consumer<Result> cb : cbs) {
                    try {
                        cb.accept(result);
                    } catch (Exception ignored) {
                    }
                }
            });
        }
    }

    private String fetchText(String url) throws Exception {
        if (url.startsWith("file:")) {
            Path p = Path.of(URI.create(url));
            return Files.readString(p, StandardCharsets.UTF_8);
        }
        // Cache-buster: raw.githubusercontent.com может отдавать закэшированный index.json
        // несколько минут после коммита; уникальный query-параметр сбрасывает кэш CDN.
        String fetchUrl = url;
        if (fetchUrl.startsWith("https://") || fetchUrl.startsWith("http://")) {
            fetchUrl += (fetchUrl.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis();
        }
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(6))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        HttpRequest req = HttpRequest.newBuilder(URI.create(fetchUrl))
                .timeout(Duration.ofSeconds(12))
                .header("Accept", "application/json")
                .header("User-Agent", "Logica-Sandbox/" + AppVersion.current())
                .GET()
                .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) throw new IOException("HTTP " + resp.statusCode());
        return resp.body();
    }

    /**
     * Применяет свежий index.json локально (например, сразу после публикации из приложения),
     * не дожидаясь обновления кэша raw.githubusercontent.com.
     */
    public boolean applyCatalogText(String json) {
        try {
            ContentCatalog fresh = ContentCatalog.parse(json);
            synchronized (lock) {
                catalog = fresh;
                fromCache = false;
                lastError = "";
                lastRefreshAt = System.currentTimeMillis();
            }
            writeCache(json);
            notifyListeners();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Полный URL ресурса относительно index.json; relativeEncoded — путь как в index.json (уже encoded). */
    public static String resourceUrl(String relativeEncoded) {
        URI base = URI.create(indexUrl());
        String s = relativeEncoded;
        while (s.startsWith("/")) s = s.substring(1);
        return base.resolve(s).toString();
    }

    public static String encodePath(String rawPath) {
        String[] parts = rawPath.replace('\\', '/').split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('/');
            String p = parts[i];
            if (p.isEmpty()) continue;
            sb.append(URLEncoder.encode(p, StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return sb.toString();
    }

    /** URL файла внутри текстурпака (raw path относительно папки пака). */
    public static String packFileUrl(ContentItem pack, String relativePath) {
        String dir = pack.dir == null ? "" : pack.dir;
        if (dir.endsWith("/")) dir = dir.substring(0, dir.length() - 1);
        return resourceUrl(dir + "/" + encodePath(relativePath));
    }

    private void notifyListeners() {
        runOnFx(() -> {
            for (Runnable l : listeners) {
                try {
                    l.run();
                } catch (Exception ignored) {
                }
            }
        });
    }

    private static void runOnFx(Runnable r) {
        try {
            if (Platform.isFxApplicationThread()) r.run();
            else Platform.runLater(r);
        } catch (IllegalStateException e) {
            r.run();
        }
    }
}
