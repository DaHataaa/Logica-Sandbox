package com.app.update;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Скачивание и установка обновления.
 *
 * Поддерживаются только упакованные сборки:
 *  - Windows app-image (Logica-Sandbox.exe + runtime/ + app/);
 *  - Linux каталог из tar.gz (run.sh + jar + data/).
 *
 * Пользовательские данные (app/data на Windows, data/ на Linux) при обновлении сохраняются:
 * новый код кладётся рядом, данные переносятся в новую версию, старый каталог — в бэкап до запуска.
 */
public final class UpdateInstaller {
    public interface ProgressListener {
        void onProgress(double fraction, String message);
    }

    public enum Mode { WINDOWS_APP_IMAGE, LINUX_DIR, UNSUPPORTED }

    public static final class Target {
        public final Mode mode;
        public final Path appRoot;  // Logica-Sandbox/ (Windows) или каталог с run.sh (Linux)
        public final Path appDir;   // .../app (Windows) или appRoot (Linux)
        public final Path jarFile;
        public final String reason;

        Target(Mode mode, Path appRoot, Path appDir, Path jarFile, String reason) {
            this.mode = mode;
            this.appRoot = appRoot;
            this.appDir = appDir;
            this.jarFile = jarFile;
            this.reason = reason == null ? "" : reason;
        }
    }

    private UpdateInstaller() {
    }

    public static Target detect() {
        try {
            Path loc = Paths.get(UpdateInstaller.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (!Files.isRegularFile(loc)) {
                return unsupported("Self-update is available only in the packaged release build.");
            }
            String jarName = loc.getFileName().toString().toLowerCase(Locale.ROOT);
            if (!jarName.endsWith(".jar") || !jarName.startsWith("logica-sandbox-")) {
                return unsupported("Self-update is available only in the packaged release build.");
            }
            Path appDir = loc.getParent();
            if (appDir == null) return unsupported("Cannot resolve application folder.");
            String plat = UpdateChecker.platform();
            if ("windows".equals(plat)) {
                Path appRoot = appDir.getParent();
                if (appRoot == null || !appDir.getFileName().toString().equalsIgnoreCase("app")) {
                    return unsupported("Self-update is available only in the packaged Windows app.");
                }
                if (!Files.isRegularFile(appRoot.resolve("Logica-Sandbox.exe"))
                        || !Files.isDirectory(appRoot.resolve("runtime"))
                        || !Files.isDirectory(appDir.resolve("data"))) {
                    return unsupported("Self-update is available only in the packaged Windows app.");
                }
                return new Target(Mode.WINDOWS_APP_IMAGE, appRoot, appDir, loc, "");
            }
            if ("linux".equals(plat)) {
                if (Files.isRegularFile(appDir.resolve("run.sh")) && Files.isDirectory(appDir.resolve("data"))) {
                    return new Target(Mode.LINUX_DIR, appDir, appDir, loc, "");
                }
                return unsupported("Self-update is available only in the packaged Linux build.");
            }
            return unsupported("Self-update is not supported on this system.");
        } catch (Exception e) {
            return unsupported("Self-update is available only in the packaged release build.");
        }
    }

    private static Target unsupported(String reason) {
        return new Target(Mode.UNSUPPORTED, null, null, null, reason);
    }

    public static boolean assetMatchesTarget(UpdateInfo info, Target target) {
        if (info == null || target == null) return false;
        String name = info.assetName == null ? "" : info.assetName.toLowerCase(Locale.ROOT);
        if (target.mode == Mode.WINDOWS_APP_IMAGE) return name.endsWith(".zip");
        if (target.mode == Mode.LINUX_DIR) return name.endsWith(".tar.gz") && name.contains("linux");
        return false;
    }

    /** Причина, по которой нельзя установить обновление (null — можно). */
    public static String installBlockReason(UpdateInfo info, Target target) {
        if (target == null || target.mode == Mode.UNSUPPORTED) {
            return target != null && !target.reason.isEmpty()
                    ? target.reason : "Self-update is available only in the packaged release build.";
        }
        if (!assetMatchesTarget(info, target)) return "This release has no package for your system.";
        if (target.appRoot == null || !Files.isDirectory(target.appRoot)) return "Application folder not found.";
        Path parent = target.appRoot.getParent();
        if (parent == null) return "Cannot resolve application folder.";
        Path probe = null;
        try {
            probe = Files.createTempFile(parent, ".logica-write-", ".tmp");
        } catch (Exception e) {
            return "No write permission for the application folder.";
        } finally {
            if (probe != null) {
                try { Files.deleteIfExists(probe); } catch (Exception ignored) {}
            }
        }
        if (info.assetSize > 0) {
            try {
                FileStore store = Files.getFileStore(parent);
                long need = info.assetSize * 4L + 64L * 1024L * 1024L;
                if (store.getUsableSpace() < need) return "Not enough free disk space for the update.";
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public static void install(UpdateInfo info, ProgressListener listener) throws Exception {
        Target target = detect();
        String reason = installBlockReason(info, target);
        if (reason != null) throw new IOException(reason);
        Path stagingBase = Files.createTempDirectory(target.appRoot.getParent(), "Logica-Sandbox.update-");
        try {
            notify(listener, 0.0, "Preparing download...");
            Path archive = download(info, stagingBase, listener);
            prepareAndLaunch(target, info, archive, stagingBase, listener);
        } catch (Exception e) {
            deleteRecursivelyQuiet(stagingBase);
            throw e;
        }
    }

    /** Установка из уже скачанного архива (используется в тестах). */
    static void installFromArchive(UpdateInfo info, Path archive, ProgressListener listener) throws Exception {
        Target target = detect();
        String reason = installBlockReason(info, target);
        if (reason != null) throw new IOException(reason);
        if (archive == null || !Files.isRegularFile(archive)) throw new IOException("Update archive not found.");
        Path stagingBase = Files.createTempDirectory(target.appRoot.getParent(), "Logica-Sandbox.update-");
        try {
            prepareAndLaunch(target, info, archive, stagingBase, listener);
        } catch (Exception e) {
            deleteRecursivelyQuiet(stagingBase);
            throw e;
        }
    }

    private static void prepareAndLaunch(Target target, UpdateInfo info, Path archive,
                                         Path stagingBase, ProgressListener listener) throws Exception {
        notify(listener, 0.86, "Unpacking update...");
        boolean zip = target.mode == Mode.WINDOWS_APP_IMAGE;
        if (zip) extractZip(archive, stagingBase);
        else extractTarGz(archive, stagingBase);

        Path stageRoot = stagingBase.resolve("Logica-Sandbox");
        if (!Files.isDirectory(stageRoot)) throw new IOException("Unexpected archive layout.");
        validateStage(stageRoot, target.mode);

        notify(listener, 0.95, "Installing update...");
        long pid = ProcessHandle.current().pid();
        Path scriptDir = Files.createTempDirectory("logica-update-script-");
        Path script;
        if (target.mode == Mode.WINDOWS_APP_IMAGE) {
            script = writeWindowsScript(scriptDir, target, stagingBase, stageRoot, pid);
            ProcessBuilder pb = new ProcessBuilder(
                    "powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                    "-WindowStyle", "Hidden", "-File", script.toString());
            pb.directory(scriptDir.toFile());
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            pb.start();
        } else {
            script = writeLinuxScript(scriptDir, target, stagingBase, stageRoot, pid);
            ProcessBuilder pb = new ProcessBuilder("bash", script.toString());
            pb.directory(scriptDir.toFile());
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            pb.start();
        }
        notify(listener, 1.0, "Restarting...");
    }

    private static void validateStage(Path stageRoot, Mode mode) throws IOException {
        if (mode == Mode.WINDOWS_APP_IMAGE) {
            if (!Files.isRegularFile(stageRoot.resolve("Logica-Sandbox.exe"))
                    || !Files.isDirectory(stageRoot.resolve("app"))
                    || !Files.isDirectory(stageRoot.resolve("runtime"))) {
                throw new IOException("Update archive is missing application files.");
            }
            if (!hasAppJar(stageRoot.resolve("app"))) throw new IOException("Update archive has no application jar.");
        } else if (mode == Mode.LINUX_DIR) {
            if (!Files.isRegularFile(stageRoot.resolve("run.sh")) || !Files.isDirectory(stageRoot.resolve("data"))) {
                throw new IOException("Update archive is missing application files.");
            }
            if (!hasAppJar(stageRoot)) throw new IOException("Update archive has no application jar.");
        }
    }

    private static boolean hasAppJar(Path dir) throws IOException {
        try (var stream = Files.list(dir)) {
            return stream.anyMatch(p -> {
                String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                return n.startsWith("logica-sandbox-") && n.endsWith(".jar");
            });
        }
    }

    // ============================================================
    // Скачивание
    // ============================================================

    private static Path download(UpdateInfo info, Path destDir, ProgressListener listener) throws Exception {
        if (info == null || info.assetUrl == null || info.assetUrl.isEmpty()) {
            throw new IOException("No update package available.");
        }
        String url = info.assetUrl;
        if (!url.startsWith("https://github.com/" + UpdateChecker.OWNER + "/" + UpdateChecker.REPO + "/releases/download/")) {
            throw new IOException("Unexpected update URL.");
        }
        String name = safeName(info.assetName);
        Path archive = destDir.resolve(name);
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(10))
                .header("User-Agent", "Logica-Sandbox/" + com.app.AppVersion.current() + " (update-download)")
                .GET()
                .build();
        HttpResponse<InputStream> resp = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() != 200) {
            throw new IOException("Download failed: HTTP " + resp.statusCode());
        }
        long total = resp.headers().firstValueAsLong("Content-Length").orElse(info.assetSize);
        if (total <= 0) total = info.assetSize;
        long downloaded = 0;
        long lastReport = 0;
        try (InputStream in = resp.body(); OutputStream out = new BufferedOutputStream(Files.newOutputStream(archive))) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
                downloaded += r;
                long now = System.nanoTime();
                if (total > 0 && (now - lastReport > 120_000_000L || downloaded == total)) {
                    lastReport = now;
                    double frac = Math.min(0.85, 0.85 * downloaded / total);
                    int pct = (int) Math.round(100.0 * downloaded / total);
                    notify(listener, frac, "Downloading " + info.version + "... " + pct + "%");
                }
            }
        } catch (Exception e) {
            try { Files.deleteIfExists(archive); } catch (Exception ignored) {}
            throw e;
        }
        long size = Files.size(archive);
        if (info.assetSize > 0 && size != info.assetSize) {
            try { Files.deleteIfExists(archive); } catch (Exception ignored) {}
            throw new IOException("Downloaded file has wrong size.");
        }
        if (info.assetSha256 != null && !info.assetSha256.isEmpty()) {
            String actual = sha256(archive);
            if (!actual.equalsIgnoreCase(info.assetSha256)) {
                try { Files.deleteIfExists(archive); } catch (Exception ignored) {}
                throw new IOException("Downloaded file failed integrity check.");
            }
        }
        return archive;
    }

    private static String safeName(String name) {
        String n = name == null ? "Logica-Sandbox-update.zip" : name.replace('\\', '/');
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        n = n.replaceAll("[^A-Za-z0-9._-]", "_");
        if (n.isEmpty()) n = "Logica-Sandbox-update.zip";
        return n;
    }

    static String sha256(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) md.update(buf, 0, r);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    public static String formatSize(long bytes) {
        if (bytes <= 0) return "";
        if (bytes >= 1024L * 1024L) return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
        if (bytes >= 1024L) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        return bytes + " B";
    }

    // ============================================================
    // Распаковка
    // ============================================================

    static void extractZip(Path zip, Path dest) throws IOException {
        Path destAbs = dest.toAbsolutePath().normalize();
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(Files.newInputStream(zip)))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (name.isEmpty()) continue;
                Path out = destAbs.resolve(name).normalize();
                if (!out.startsWith(destAbs)) throw new IOException("Unsafe archive entry.");
                if (e.isDirectory()) {
                    Files.createDirectories(out);
                } else {
                    Path parent = out.getParent();
                    if (parent != null) Files.createDirectories(parent);
                    try (OutputStream os = new BufferedOutputStream(Files.newOutputStream(out))) {
                        copyStream(zin, os);
                    }
                }
                zin.closeEntry();
            }
        }
    }

    static void extractTarGz(Path tgz, Path dest) throws IOException {
        Path destAbs = dest.toAbsolutePath().normalize();
        try (InputStream raw = Files.newInputStream(tgz);
             GZIPInputStream gz = new GZIPInputStream(new BufferedInputStream(raw));
             BufferedInputStream in = new BufferedInputStream(gz)) {
            byte[] header = new byte[512];
            String pendingLongName = null;
            String pendingPaxPath = null;
            while (true) {
                int got = readFully(in, header, 512);
                if (got <= 0) break;
                if (got < 512) throw new IOException("Truncated tar archive.");
                boolean allZero = true;
                for (int i = 0; i < 512; i++) if (header[i] != 0) { allZero = false; break; }
                if (allZero) break;

                String name = cstr(header, 0, 100);
                String prefix = cstr(header, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
                long size = parseOctal(header, 124, 12);
                char type = (char) (header[156] & 0xFF);

                if (type == 'L') {
                    byte[] data = readTarData(in, size, 4 * 1024 * 1024);
                    pendingLongName = new String(data, StandardCharsets.UTF_8).replace("\0", "").trim();
                    continue;
                }
                if (type == 'x' || type == 'g') {
                    byte[] data = readTarData(in, size, 1024 * 1024);
                    if (type == 'x') {
                        String p = paxPath(new String(data, StandardCharsets.UTF_8));
                        if (p != null) pendingPaxPath = p;
                    }
                    continue;
                }

                if (pendingPaxPath != null) {
                    name = pendingPaxPath;
                    pendingPaxPath = null;
                } else if (pendingLongName != null) {
                    name = pendingLongName;
                    pendingLongName = null;
                }

                if (name.isEmpty()) {
                    skipTarData(in, size);
                    continue;
                }
                Path out = destAbs.resolve(name).normalize();
                if (!out.startsWith(destAbs)) throw new IOException("Unsafe archive entry.");
                if (type == '5') {
                    Files.createDirectories(out);
                    skipTarData(in, size);
                } else if (type == '0' || type == 0 || type == '7') {
                    Path parent = out.getParent();
                    if (parent != null) Files.createDirectories(parent);
                    try (OutputStream os = new BufferedOutputStream(Files.newOutputStream(out))) {
                        copyExact(in, os, size);
                    }
                    skipPad(in, size);
                } else {
                    // ссылки/устройства не нужны в наших архивах
                    skipTarData(in, size);
                }
            }
        }
    }

    private static int readFully(InputStream in, byte[] buf, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r < 0) break;
            off += r;
        }
        return off;
    }

    private static String cstr(byte[] b, int off, int len) {
        int end = off;
        int max = Math.min(b.length, off + len);
        while (end < max && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    private static long parseOctal(byte[] b, int off, int len) {
        long v = 0;
        int end = Math.min(b.length, off + len);
        for (int i = off; i < end; i++) {
            int c = b[i] & 0xFF;
            if (c == 0 || c == ' ') {
                if (v > 0) break;
                continue;
            }
            if (c < '0' || c > '7') break;
            v = (v << 3) + (c - '0');
        }
        return v;
    }

    private static String paxPath(String data) {
        int pos = 0;
        while (pos < data.length()) {
            int sp = data.indexOf(' ', pos);
            if (sp < 0) break;
            int len;
            try {
                len = Integer.parseInt(data.substring(pos, sp));
            } catch (NumberFormatException e) {
                break;
            }
            if (len <= 0 || pos + len > data.length()) break;
            String rec = data.substring(sp + 1, pos + len);
            if (rec.endsWith("\n")) rec = rec.substring(0, rec.length() - 1);
            int eq = rec.indexOf('=');
            if (eq > 0) {
                String key = rec.substring(0, eq);
                String val = rec.substring(eq + 1);
                if ("path".equals(key)) return val;
            }
            pos += len;
        }
        return null;
    }

    private static byte[] readTarData(InputStream in, long size, int max) throws IOException {
        if (size < 0 || size > max) throw new IOException("Tar header too large.");
        byte[] data = new byte[(int) size];
        readFully(in, data, data.length);
        skipPad(in, size);
        return data;
    }

    private static void skipTarData(InputStream in, long size) throws IOException {
        long left = size;
        byte[] skip = new byte[8192];
        while (left > 0) {
            int r = in.read(skip, 0, (int) Math.min(skip.length, left));
            if (r < 0) break;
            left -= r;
        }
        skipPad(in, size);
    }

    private static void skipPad(InputStream in, long size) throws IOException {
        long pad = (512 - (size % 512)) % 512;
        long left = pad;
        byte[] skip = new byte[64];
        while (left > 0) {
            int r = in.read(skip, 0, (int) Math.min(skip.length, left));
            if (r < 0) break;
            left -= r;
        }
    }

    private static void copyExact(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long left = size;
        while (left > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (r < 0) throw new IOException("Truncated tar entry.");
            out.write(buf, 0, r);
            left -= r;
        }
    }

    private static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int r;
        while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
    }

    // ============================================================
    // Скрипты обновления
    // ============================================================

    private static Path writeWindowsScript(Path scriptDir, Target target, Path stagingBase,
                                           Path stageRoot, long pid) throws IOException {
        Path script = scriptDir.resolve("logica-update.ps1");
        String appRoot = psQuote(target.appRoot.toAbsolutePath().toString());
        String stageBase = psQuote(stagingBase.toAbsolutePath().toString());
        String stageRootPath = psQuote(stageRoot.toAbsolutePath().toString());
        String oldRoot = psQuote(target.appRoot.toAbsolutePath() + ".old");
        String selfPath = psQuote(script.toAbsolutePath().toString());
        String text = ""
                + "$ErrorActionPreference = 'Stop'\r\n"
                + "$pidToWait = " + pid + "\r\n"
                + "$appRoot = " + appRoot + "\r\n"
                + "$stageBase = " + stageBase + "\r\n"
                + "$stageRoot = " + stageRootPath + "\r\n"
                + "$oldRoot = " + oldRoot + "\r\n"
                + "$log = Join-Path $env:TEMP 'Logica-Sandbox-update.log'\r\n"
                + "function Write-Log([string]$m) { try { Add-Content -LiteralPath $log -Value ((Get-Date -Format 'yyyy-MM-dd HH:mm:ss') + ' ' + $m) -Encoding UTF8 } catch {} }\r\n"
                + "Write-Log ('Updater started; waiting for pid ' + $pidToWait)\r\n"
                + "try {\r\n"
                + "  try { Wait-Process -Id $pidToWait -Timeout 60 -ErrorAction SilentlyContinue } catch {}\r\n"
                + "  Start-Sleep -Milliseconds 500\r\n"
                + "  if (Test-Path -LiteralPath $oldRoot) { Remove-Item -LiteralPath $oldRoot -Recurse -Force -ErrorAction SilentlyContinue }\r\n"
                + "  $renamed = $false\r\n"
                + "  for ($i = 0; $i -lt 60; $i++) {\r\n"
                + "    try { Rename-Item -LiteralPath $appRoot -NewName (Split-Path -Leaf $oldRoot) -ErrorAction Stop; $renamed = $true; break } catch { Start-Sleep -Milliseconds 300 }\r\n"
                + "  }\r\n"
                + "  if (-not $renamed) { throw 'Cannot rename application folder (still in use)' }\r\n"
                + "  $oldData = Join-Path (Join-Path $oldRoot 'app') 'data'\r\n"
                + "  $newData = Join-Path (Join-Path $stageRoot 'app') 'data'\r\n"
                + "  if (Test-Path -LiteralPath $oldData) {\r\n"
                + "    if (Test-Path -LiteralPath $newData) {\r\n"
                + "      & (Join-Path $env:SystemRoot 'System32\\robocopy.exe') $newData $oldData /E /XC /XN /XO /R:1 /W:1 /NFL /NDL /NJH /NJS /NP | Out-Null\r\n"
                + "      Remove-Item -LiteralPath $newData -Recurse -Force\r\n"
                + "    }\r\n"
                + "    Move-Item -LiteralPath $oldData -Destination $newData\r\n"
                + "  }\r\n"
                + "  Move-Item -LiteralPath $stageRoot -Destination $appRoot\r\n"
                + "  $exe = Join-Path $appRoot 'Logica-Sandbox.exe'\r\n"
                + "  if (-not (Test-Path -LiteralPath $exe)) { throw 'New executable is missing' }\r\n"
                + "  Write-Log ('Launching ' + $exe)\r\n"
                + "  Start-Process -FilePath $exe -WorkingDirectory $appRoot\r\n"
                + "  Start-Sleep -Milliseconds 800\r\n"
                + "  Remove-Item -LiteralPath $oldRoot -Recurse -Force -ErrorAction SilentlyContinue\r\n"
                + "  Remove-Item -LiteralPath $stageBase -Recurse -Force -ErrorAction SilentlyContinue\r\n"
                + "  Write-Log 'Update finished'\r\n"
                + "} catch {\r\n"
                + "  Write-Log ('Update failed: ' + $_.Exception.Message)\r\n"
                + "  try {\r\n"
                + "    if (-not (Test-Path -LiteralPath $appRoot) -and (Test-Path -LiteralPath $oldRoot)) {\r\n"
                + "      Rename-Item -LiteralPath $oldRoot -NewName (Split-Path -Leaf $appRoot)\r\n"
                + "    }\r\n"
                + "  } catch {}\r\n"
                + "  try {\r\n"
                + "    $exe = Join-Path $appRoot 'Logica-Sandbox.exe'\r\n"
                + "    if (Test-Path -LiteralPath $exe) { Start-Process -FilePath $exe -WorkingDirectory $appRoot }\r\n"
                + "  } catch {}\r\n"
                + "  Remove-Item -LiteralPath $stageBase -Recurse -Force -ErrorAction SilentlyContinue\r\n"
                + "}\r\n"
                + "try { Remove-Item -LiteralPath $selfPath -Force -ErrorAction SilentlyContinue } catch {}\r\n";
        // UTF-8 с BOM: Windows PowerShell 5.1 корректно читает кириллицу в путях.
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, all, 0, bom.length);
        System.arraycopy(body, 0, all, bom.length, body.length);
        Files.write(script, all);
        return script;
    }

    private static Path writeLinuxScript(Path scriptDir, Target target, Path stagingBase,
                                         Path stageRoot, long pid) throws IOException {
        Path script = scriptDir.resolve("logica-update.sh");
        String appRoot = shQuote(target.appRoot.toAbsolutePath().toString());
        String stageBase = shQuote(stagingBase.toAbsolutePath().toString());
        String stageRootPath = shQuote(stageRoot.toAbsolutePath().toString());
        String text = ""
                + "#!/usr/bin/env bash\n"
                + "PID=" + pid + "\n"
                + "APP_ROOT=" + appRoot + "\n"
                + "STAGE_BASE=" + stageBase + "\n"
                + "STAGE_ROOT=" + stageRootPath + "\n"
                + "OLD_ROOT=\"${APP_ROOT}.old\"\n"
                + "LOG=\"${TMPDIR:-/tmp}/logica-sandbox-update.log\"\n"
                + "log() { printf '%s %s\\n' \"$(date '+%Y-%m-%d %H:%M:%S')\" \"$*\" >> \"$LOG\" 2>/dev/null || true; }\n"
                + "(\n"
                + "  cd / 2>/dev/null || true\n"
                + "  log \"Updater started; waiting for pid $PID\"\n"
                + "  for i in $(seq 1 300); do\n"
                + "    if ! kill -0 \"$PID\" 2>/dev/null; then break; fi\n"
                + "    sleep 0.2\n"
                + "  done\n"
                + "  fail() {\n"
                + "    log \"Update failed: $1\"\n"
                + "    if [ ! -d \"$APP_ROOT\" ] && [ -d \"$OLD_ROOT\" ]; then mv \"$OLD_ROOT\" \"$APP_ROOT\" 2>/dev/null || true; fi\n"
                + "    if [ -x \"$APP_ROOT/run.sh\" ]; then (cd \"$APP_ROOT\" && nohup ./run.sh >/dev/null 2>&1 &); fi\n"
                + "    rm -rf \"$STAGE_BASE\" 2>/dev/null || true\n"
                + "    exit 1\n"
                + "  }\n"
                + "  rm -rf \"$OLD_ROOT\" 2>/dev/null || true\n"
                + "  moved=0\n"
                + "  for i in $(seq 1 60); do\n"
                + "    if mv \"$APP_ROOT\" \"$OLD_ROOT\" 2>/dev/null; then moved=1; break; fi\n"
                + "    sleep 0.3\n"
                + "  done\n"
                + "  [ \"$moved\" = \"1\" ] || fail 'cannot move application folder'\n"
                + "  if [ -d \"$OLD_ROOT/data\" ]; then\n"
                + "    if [ -d \"$STAGE_ROOT/data\" ]; then\n"
                + "      cp -an \"$STAGE_ROOT/data/.\" \"$OLD_ROOT/data/\" 2>/dev/null || true\n"
                + "      rm -rf \"$STAGE_ROOT/data\" || fail 'cannot replace data folder'\n"
                + "    fi\n"
                + "    mv \"$OLD_ROOT/data\" \"$STAGE_ROOT/data\" || fail 'cannot move user data'\n"
                + "  fi\n"
                + "  mv \"$STAGE_ROOT\" \"$APP_ROOT\" || fail 'cannot move new version'\n"
                + "  chmod +x \"$APP_ROOT/run.sh\" 2>/dev/null || true\n"
                + "  log \"Launching $APP_ROOT/run.sh\"\n"
                + "  (cd \"$APP_ROOT\" && nohup ./run.sh >/dev/null 2>&1 &)\n"
                + "  sleep 1\n"
                + "  rm -rf \"$OLD_ROOT\" \"$STAGE_BASE\" 2>/dev/null || true\n"
                + "  rm -f \"$0\" 2>/dev/null || true\n"
                + ") >/dev/null 2>&1 &\n"
                + "exit 0\n";
        Files.write(script, text.getBytes(StandardCharsets.UTF_8));
        return script;
    }

    private static String psQuote(String s) {
        return "'" + s.replace("'", "''") + "'";
    }

    private static String shQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static void notify(ProgressListener l, double fraction, String message) {
        if (l == null) return;
        try {
            l.onProgress(Math.max(0.0, Math.min(1.0, fraction)), message == null ? "" : message);
        } catch (Exception ignored) {
        }
    }

    private static void deleteRecursivelyQuiet(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (var stream = Files.walk(dir)) {
            List<Path> list = new ArrayList<>();
            stream.sorted(Comparator.reverseOrder()).forEach(list::add);
            for (Path p : list) {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
        }
    }
}
