package com.app.content;

import com.app.AppVersion;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Минимальный клиент GitHub REST API для публикации контента.
 *
 * Безопасность:
 *  - в обычном режиме запросы уходят ТОЛЬКО на https://api.github.com (жёстко зашитый хост);
 *  - редиректы не выполняются, чтобы токен не мог уйти на другой хост;
 *  - переопределить базу API можно только в тестовом режиме (indexUrl = file:) и только на loopback;
 *  - токен не пишется в логи и вырезается из текстов ошибок.
 */
final class GitHubApi {
    static final String PROD_BASE = "https://api.github.com";

    static final class ApiException extends Exception {
        final int status;

        ApiException(int status, String message) {
            super(message);
            this.status = status;
        }

        String userMessage() {
            switch (status) {
                case 401:
                    return "Invalid admin code (GitHub rejected it).";
                case 403:
                    return "Access denied: the admin code has no write permission for the repository.";
                case 404:
                    return "Repository or resource not found (the admin code has no access to it).";
                default:
                    String m = getMessage();
                    return "GitHub API error (" + status + ")" + (m == null || m.isEmpty() ? "" : ": " + m);
            }
        }
    }

    private final String token;
    private final String base;
    private final HttpClient client;

    GitHubApi(String token) {
        this.token = token;
        this.base = resolveBase();
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * База API. В продакшене — только https://api.github.com.
     * В тестовом режиме (indexUrl указывает на file:) допускается локальный mock-сервер на loopback.
     */
    static String resolveBase() {
        String indexUrl = ContentService.indexUrl();
        if (indexUrl != null && indexUrl.startsWith("file:")) {
            String override = System.getProperty("logica.content.apiBase", "");
            if (override.startsWith("http://127.0.0.1:") || override.startsWith("http://localhost:")
                    || override.equals("http://127.0.0.1") || override.equals("http://localhost")) {
                URI u = URI.create(override);
                String host = u.getHost() == null ? "" : u.getHost().toLowerCase(java.util.Locale.ROOT);
                if (host.equals("127.0.0.1") || host.equals("localhost")) {
                    String b = override;
                    while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
                    return b;
                }
            }
        }
        return PROD_BASE;
    }

    String base() {
        return base;
    }

    HttpRequest.Builder builder(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "Logica-Sandbox/" + AppVersion.current());
    }

    JsonObject getJson(String path) throws Exception {
        return send("GET", path, null, 30);
    }

    JsonObject postJson(String path, JsonElement body) throws Exception {
        return send("POST", path, body, 120);
    }

    JsonObject patchJson(String path, JsonElement body) throws Exception {
        return send("PATCH", path, body, 60);
    }

    private JsonObject send(String method, String path, JsonElement body, int timeoutSec) throws Exception {
        String url = base + path;
        HttpRequest.Builder b = builder(url).timeout(Duration.ofSeconds(timeoutSec));
        HttpRequest.BodyPublisher pub = HttpRequest.BodyPublishers.noBody();
        if (body != null) {
            String json = body.toString();
            pub = HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8);
            b.header("Content-Type", "application/json; charset=utf-8");
        }
        if ("POST".equals(method)) b.POST(pub);
        else if ("PATCH".equals(method)) b.method("PATCH", pub);
        else b.GET();

        HttpResponse<String> resp;
        try {
            resp = client.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IOException("Network error: " + safeMessage(ex), ex);
        }
        int status = resp.statusCode();
        String text = resp.body() == null ? "" : resp.body();
        if (status >= 300 && status < 400) {
            throw new ApiException(status, "Unexpected redirect from GitHub API");
        }
        JsonObject obj = null;
        if (!text.isEmpty()) {
            try {
                JsonElement el = JsonParser.parseString(text);
                if (el != null && el.isJsonObject()) obj = el.getAsJsonObject();
            } catch (Exception ignored) {
            }
        }
        if (status < 200 || status >= 300) {
            String msg = "";
            if (obj != null && obj.has("message") && obj.get("message").isJsonPrimitive()) {
                try {
                    msg = obj.get("message").getAsString();
                } catch (Exception ignored) {
                }
            }
            msg = redact(msg);
            if (msg.length() > 240) msg = msg.substring(0, 237) + "...";
            throw new ApiException(status, msg);
        }
        return obj == null ? new JsonObject() : obj;
    }

    private String redact(String s) {
        if (s == null) return "";
        String out = s.replace(token == null ? "" : token, "***");
        return out.replaceAll("[\\r\\n\\t]+", " ").trim();
    }

    static String safeMessage(Throwable ex) {
        String msg = ex == null ? "" : ex.getMessage();
        if (msg == null) msg = "";
        msg = msg.replaceAll("[\\r\\n\\t]+", " ").trim();
        if (msg.length() > 200) msg = msg.substring(0, 197) + "...";
        return msg.isEmpty() ? (ex == null ? "Unknown error" : ex.getClass().getSimpleName()) : msg;
    }
}
