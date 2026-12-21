package com.app.content;

import com.google.gson.JsonObject;
import javafx.application.Platform;

/**
 * Сессия администратора для публикации контента в репозиторий каталога.
 *
 * «Код администратора» — это fine-grained GitHub token с доступом Contents: Read and write
 * только к репозиторию DaHataaa/Logica-Sandbox-Content. Проверку прав выполняет GitHub:
 * без действующего токена с правом записи опубликовать что-либо невозможно, поэтому
 * клиентская проверка кода не является границей безопасности.
 *
 * Токен хранится только в оперативной памяти до выхода из приложения, никуда не сохраняется
 * и не пишется в логи.
 */
public final class AdminSession {
    public interface Callback {
        /** Вызывается на FX-потоке. */
        void done(boolean ok, String message);
    }

    private static final Object LOCK = new Object();
    private static volatile String token = null;
    private static volatile String login = "";

    private AdminSession() {
    }

    public static boolean isSignedIn() {
        return token != null;
    }

    public static String login() {
        String l = login;
        return l == null ? "" : l;
    }

    static String token() {
        return token;
    }

    public static void signOut() {
        synchronized (LOCK) {
            token = null;
            login = "";
        }
    }

    /** Формат токена: только печатные ASCII-символы токена, без пробелов и переводов строк. */
    public static boolean isValidTokenFormat(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        if (t.length() < 20 || t.length() > 512) return false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.';
            if (!ok) return false;
        }
        return true;
    }

    /** Проверяет код на GitHub (в фоне) и при успехе открывает сессию публикации. */
    public static void signInAsync(String rawCode, Callback cb) {
        String code = rawCode == null ? "" : rawCode.trim();
        if (!isValidTokenFormat(code)) {
            runOnFx(() -> cb.done(false, "Invalid admin code format."));
            return;
        }
        Thread t = new Thread(() -> {
            boolean ok = false;
            String msg;
            try {
                GitHubApi api = new GitHubApi(code);
                JsonObject repo = api.getJson("/repos/" + ContentService.REPO);
                JsonObject perms = repo.has("permissions") && repo.get("permissions").isJsonObject()
                        ? repo.getAsJsonObject("permissions") : null;
                boolean push = perms != null && perms.has("push") && perms.get("push").isJsonPrimitive()
                        && perms.get("push").getAsBoolean();
                if (!push) {
                    msg = "This code has no write access to " + ContentService.REPO + ".";
                } else {
                    String lg = "admin";
                    try {
                        JsonObject user = api.getJson("/user");
                        if (user.has("login") && user.get("login").isJsonPrimitive()) {
                            lg = user.get("login").getAsString();
                        }
                    } catch (Exception ignored) {
                    }
                    synchronized (LOCK) {
                        token = code;
                        login = lg;
                    }
                    ok = true;
                    msg = lg;
                }
            } catch (GitHubApi.ApiException ex) {
                msg = ex.userMessage();
            } catch (Throwable ex) {
                msg = "Could not verify admin code: " + GitHubApi.safeMessage(ex);
            }
            final boolean fok = ok;
            final String fmsg = msg;
            runOnFx(() -> cb.done(fok, fmsg));
        }, "logica-admin-signin");
        t.setDaemon(true);
        t.start();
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
