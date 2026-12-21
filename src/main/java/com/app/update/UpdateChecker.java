package com.app.update;

import com.app.AppVersion;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;

/**
 * Проверка последнего стабильного релиза на GitHub.
 * Сетевые запросы синхронные; вызывать из фонового потока.
 */
public final class UpdateChecker {
    public static final String OWNER = "DaHataaa";
    public static final String REPO = "Logica-Sandbox";
    public static final String DEFAULT_API_URL =
            "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases/latest";
    public static final String RELEASES_PAGE =
            "https://github.com/" + OWNER + "/" + REPO + "/releases";

    private UpdateChecker() {
    }

    public static String platform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return "windows";
        if (os.contains("linux")) return "linux";
        if (os.contains("mac")) return "macos";
        return "other";
    }

    public static UpdateInfo fetchLatest() throws IOException {
        String apiUrl = System.getProperty("logica.update.apiUrl", DEFAULT_API_URL);
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(apiUrl))
                .timeout(Duration.ofSeconds(8))
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Logica-Sandbox/" + AppVersion.current() + " (update-check)")
                .GET()
                .build();
        try {
            HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                throw new IOException("GitHub returned HTTP " + resp.statusCode());
            }
            return parseRelease(resp.body(), platform());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), e);
        }
    }

    /** Разбор JSON ответа GitHub /releases/latest. Вынесено отдельно для тестов. */
    public static UpdateInfo parseRelease(String json, String platform) throws IOException {
        JsonObject root;
        try {
            JsonElement el = JsonParser.parseString(json);
            if (el == null || !el.isJsonObject()) throw new IOException("Bad release response");
            root = el.getAsJsonObject();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Bad release response");
        }
        if (root.has("draft") && root.get("draft").getAsBoolean()) throw new IOException("Release is draft");
        if (root.has("prerelease") && root.get("prerelease").getAsBoolean()) throw new IOException("Release is prerelease");

        String tag = optString(root, "tag_name");
        String version = AppVersion.normalize(tag);
        if (version.isEmpty() || AppVersion.parse(version) == null) {
            throw new IOException("Release has no valid version tag");
        }
        String htmlUrl = optString(root, "html_url");
        if (htmlUrl.isEmpty()) {
            htmlUrl = RELEASES_PAGE + "/tag/" + URLEncoder.encode(tag, StandardCharsets.UTF_8).replace("+", "%20");
        }
        String notes = optString(root, "body");

        String assetName = "";
        String assetSize = "";
        String assetDigest = "";
        if (root.has("assets") && root.get("assets").isJsonArray()) {
            JsonArray assets = root.getAsJsonArray("assets");
            JsonObject best = null;
            for (JsonElement e : assets) {
                if (e == null || !e.isJsonObject()) continue;
                JsonObject a = e.getAsJsonObject();
                String name = optString(a, "name");
                if (!isAssetForPlatform(name, platform)) continue;
                if (best == null || preferredAsset(name, platform) > preferredAsset(optString(best, "name"), platform)) {
                    best = a;
                }
            }
            if (best != null) {
                assetName = optString(best, "name");
                assetSize = optString(best, "size");
                assetDigest = optString(best, "digest");
            }
        }

        long size = 0;
        try {
            if (!assetSize.isEmpty()) size = Long.parseLong(assetSize);
        } catch (NumberFormatException ignored) {
        }
        String sha = "";
        String dl = assetDigest.toLowerCase(Locale.ROOT);
        if (dl.startsWith("sha256:")) {
            sha = dl.substring("sha256:".length()).trim();
            if (!sha.matches("[0-9a-f]{64}")) sha = "";
        }
        String assetUrl = "";
        if (!assetName.isEmpty()) {
            // Строим URL сами по нашему репозиторию и тегу, не доверяя произвольным ссылкам из ответа.
            assetUrl = "https://github.com/" + OWNER + "/" + REPO + "/releases/download/"
                    + URLEncoder.encode(tag, StandardCharsets.UTF_8).replace("+", "%20")
                    + "/" + URLEncoder.encode(assetName, StandardCharsets.UTF_8).replace("+", "%20");
        }
        return new UpdateInfo(version, tag, htmlUrl, notes, assetName, assetUrl, size, sha, platform);
    }

    private static boolean isAssetForPlatform(String name, String platform) {
        if (name == null || name.isEmpty()) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("logica-sandbox-")) return false;
        if ("windows".equals(platform)) return lower.endsWith(".zip");
        if ("linux".equals(platform)) return lower.endsWith(".tar.gz") && lower.contains("linux");
        return false;
    }

    private static int preferredAsset(String name, String platform) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        int score = 0;
        if ("linux".equals(platform) && lower.contains("linux")) score += 2;
        if ("windows".equals(platform) && lower.endsWith(".zip")) score += 2;
        return score;
    }

    private static String optString(JsonObject o, String key) {
        if (o == null || !o.has(key)) return "";
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) return "";
        try {
            return e.getAsString();
        } catch (Exception ex) {
            return "";
        }
    }
}
