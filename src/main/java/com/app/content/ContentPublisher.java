package com.app.content;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Публикация локальных карт, схем и текстурпаков в репозиторий каталога
 * (DaHataaa/Logica-Sandbox-Content) одним атомарным коммитом через GitHub Git Data API.
 *
 * Клиент формирует те же файлы, что описаны в tools/build_index.py:
 *  - сам файл(ы) контента;
 *  - sidecar <Имя>.meta.json с метаданными;
 *  - превью 640x260 PNG (previews/<kind>/<Имя>.png);
 *  - обновлённый index.json (с проверкой и той же сортировкой, что в build_index.py).
 *
 * Безопасность обеспечивается на стороне GitHub: без действующего токена с правом записи
 * в репозиторий коммит невозможен. Здесь дополнительно проверяются размеры, пути, формат
 * контента и метаданных, чтобы нельзя было испортить каталог.
 */
public final class ContentPublisher {
    public interface ProgressListener {
        void onProgress(double fraction, String message);
    }

    public static final class Meta {
        public String title = "";
        public String description = "";
        public String author = "";
        public List<String> tags = new ArrayList<>();
        public int version = 1;
    }

    public static final class Result {
        public final String itemKey;
        public final String id;
        public final String title;
        public final int version;
        public final String commitSha;
        public final String indexJson;

        Result(String itemKey, String id, String title, int version, String commitSha, String indexJson) {
            this.itemKey = itemKey;
            this.id = id;
            this.title = title;
            this.version = version;
            this.commitSha = commitSha;
            this.indexJson = indexJson;
        }
    }

    /** Конфликт версий: в каталоге уже лежит более новая версия, чем та, с которой работал админ. */
    public static final class CatalogMovedException extends java.io.IOException {
        public final int currentVersion;
        public final String currentTitle;
        public final boolean infoOnly;

        CatalogMovedException(int currentVersion, String currentTitle, boolean infoOnly) {
            super("Catalog already has v" + currentVersion);
            this.currentVersion = currentVersion;
            this.currentTitle = currentTitle == null ? "" : currentTitle;
            this.infoOnly = infoOnly;
        }
    }

    static final long MAX_SINGLE_FILE = 48L * 1024 * 1024;
    static final long MAX_PACK_TOTAL = 32L * 1024 * 1024;
    static final int MAX_PACK_FILES = 200;
    static final int MAX_PREVIEW_BYTES = 2 * 1024 * 1024;
    static final long MAX_INDEX_BYTES = 8L * 1024 * 1024;

    static final String[] REQUIRED_SPRITES = ContentInstaller.REQUIRED_SPRITES;
    static final String[] REQUIRED_COLORS = {
            "background", "grid", "signal_on", "arrow", "getter", "bridge", "peg",
            "power", "not", "or", "and", "xor", "text"
    };
    private static final Pattern HEX = Pattern.compile("^#[0-9A-Fa-f]{6}$");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private ContentPublisher() {
    }

    // ============================================================
    // Публичный API
    // ============================================================

    public static Result publish(ContentItem.Kind kind, LibraryEntry entry, Meta meta, byte[] previewPng,
                                 ProgressListener listener) throws Exception {
        return publish(kind, entry, meta, previewPng, false, listener);
    }

    public static Result publish(ContentItem.Kind kind, LibraryEntry entry, Meta meta, byte[] previewPng,
                                 boolean allowCatalogAhead, ProgressListener listener) throws Exception {
        String token = AdminSession.token();
        if (token == null) throw new IOException("Admin mode is not enabled. Enter the admin code first.");
        Prepared p = prepare(kind, entry, meta, previewPng);
        return runPublish(p, allowCatalogAhead, listener);
    }

    /**
     * Правка только метаданных элемента каталога (без изменения контент-файла).
     * previewPng может быть null — тогда превью в репозитории остаётся прежним.
     */
    public static Result publishInfo(ContentItem item, Meta meta, byte[] previewPng,
                                     boolean allowCatalogAhead, ProgressListener listener) throws Exception {
        String token = AdminSession.token();
        if (token == null) throw new IOException("Admin mode is not enabled. Enter the admin code first.");
        Prepared p = prepareInfoOnly(item, meta, previewPng);
        return runPublish(p, allowCatalogAhead, listener);
    }

    /**
     * Удаляет элемент из каталога (файл(ы), meta, превью, запись в index.json) одним коммитом.
     * Локальные файлы пользователя не затрагиваются.
     */
    public static Result unpublish(ContentItem.Kind kind, String id, ProgressListener listener) throws Exception {
        String token = AdminSession.token();
        if (token == null) throw new IOException("Admin mode is not enabled. Enter the admin code first.");
        if (kind == null || id == null || id.isEmpty()) throw new IOException("No catalog item selected.");
        GitHubApi api = new GitHubApi(token);
        String repo = "/repos/" + ContentService.REPO;
        progress(listener, 0.05, "Connecting to GitHub...");

        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                JsonObject ref = api.getJson(repo + "/git/ref/heads/main");
                String headSha = ref.getAsJsonObject("object").get("sha").getAsString();
                JsonObject commit = api.getJson(repo + "/git/commits/" + headSha);
                String treeSha = commit.getAsJsonObject("tree").get("sha").getAsString();
                JsonObject treeResp = api.getJson(repo + "/git/trees/" + treeSha + "?recursive=1");
                Map<String, String> existing = new HashMap<>();
                JsonArray treeArr = treeResp.getAsJsonArray("tree");
                if (treeArr != null) {
                    for (JsonElement el : treeArr) {
                        if (el == null || !el.isJsonObject()) continue;
                        JsonObject o = el.getAsJsonObject();
                        if (optString(o, "type").equals("blob")) existing.put(optString(o, "path"), optString(o, "sha"));
                    }
                }
                if (!existing.containsKey("index.json")) throw new IOException("Catalog index.json not found.");
                JsonObject blob = api.getJson(repo + "/git/blobs/" + existing.get("index.json"));
                String indexText = decodeBlobText(blob);
                JsonObject rootObj;
                try {
                    JsonElement el = JsonParser.parseString(indexText);
                    if (el == null || !el.isJsonObject()) throw new IOException("bad index");
                    rootObj = el.getAsJsonObject();
                } catch (IOException ex) {
                    throw ex;
                } catch (Exception ex) {
                    throw new IOException("Catalog index.json is invalid.");
                }
                String key = kind == ContentItem.Kind.MAP ? "maps"
                        : kind == ContentItem.Kind.CIRCUIT ? "circuits"
                        : kind == ContentItem.Kind.SCRIPT ? "scripts" : "texturepacks";
                JsonArray arr = rootObj.has(key) && rootObj.get(key).isJsonArray() ? rootObj.getAsJsonArray(key) : new JsonArray();
                List<JsonObject> list = new ArrayList<>();
                JsonObject prev = null;
                for (JsonElement el : arr) {
                    if (el == null || !el.isJsonObject()) continue;
                    JsonObject o = el.getAsJsonObject();
                    if (id.equals(optString(o, "id"))) prev = o;
                    else list.add(o);
                }
                if (prev == null) {
                    throw new IOException("Catalog item \"" + id + "\" is no longer in the repository.");
                }
                String title = optString(prev, "title");
                if (title.isEmpty()) title = optString(prev, "name");
                List<String> deletePaths = new ArrayList<>();
                if (kind == ContentItem.Kind.TEXTUREPACK) {
                    String dirRaw = rawFromIndexPath(optString(prev, "dir"));
                    requireRepoPath(dirRaw, "texturepacks/", null);
                    String dirName = baseName(dirRaw);
                    String prefix = dirRaw + "/";
                    for (String path : existing.keySet()) if (path.startsWith(prefix)) deletePaths.add(path);
                    deletePaths.add("texturepacks/" + dirName + ".meta.json");
                    String prevPreview = optString(prev, "preview");
                    deletePaths.add(prevPreview.isEmpty() ? "previews/texturepacks/" + dirName + ".png" : rawFromIndexPath(prevPreview));
                } else {
                    String prefix = kind == ContentItem.Kind.MAP ? "maps/"
                            : kind == ContentItem.Kind.CIRCUIT ? "circuits/" : "scripts/";
                    String suffix = kind == ContentItem.Kind.MAP ? ".logicmap"
                            : kind == ContentItem.Kind.CIRCUIT ? ".logiccircuit" : ".logicscript";
                    String pvDir = kind == ContentItem.Kind.MAP ? "maps"
                            : kind == ContentItem.Kind.CIRCUIT ? "circuits" : "scripts";
                    String oldRaw = rawFromIndexPath(optString(prev, "file"));
                    requireRepoPath(oldRaw, prefix, suffix);
                    String stem = stemOf(baseName(oldRaw));
                    deletePaths.add(oldRaw);
                    deletePaths.add(prefix + stem + ".meta.json");
                    String prevPreview = optString(prev, "preview");
                    deletePaths.add(prevPreview.isEmpty()
                            ? "previews/" + pvDir + "/" + stem + ".png"
                            : rawFromIndexPath(prevPreview));
                }
                JsonArray sorted = new JsonArray();
                String sortField = kind == ContentItem.Kind.TEXTUREPACK ? "dir" : "file";
                list.sort(Comparator
                        .comparing((JsonObject o) -> sortKey(o, sortField))
                        .thenComparing(o -> optString(o, "name").toLowerCase(Locale.ROOT))
                        .thenComparing(o -> optString(o, "id")));
                for (JsonObject o : list) sorted.add(o);
                rootObj.add(key, sorted);
                String newIndexText = GSON.toJson(rootObj) + "\n";
                byte[] indexBytes = newIndexText.getBytes(StandardCharsets.UTF_8);

                progress(listener, 0.3, "Uploading index...");
                JsonObject body = new JsonObject();
                body.addProperty("content", Base64.getEncoder().encodeToString(indexBytes));
                body.addProperty("encoding", "base64");
                JsonObject br = api.postJson(repo + "/git/blobs", body);
                String idxSha = optString(br, "sha");
                if (idxSha.isEmpty()) throw new IOException("GitHub did not return a blob id.");

                JsonArray treeEntries = new JsonArray();
                JsonObject teIdx = new JsonObject();
                teIdx.addProperty("path", "index.json");
                teIdx.addProperty("mode", "100644");
                teIdx.addProperty("type", "blob");
                teIdx.addProperty("sha", idxSha);
                treeEntries.add(teIdx);
                for (String path : deletePaths) {
                    if (!existing.containsKey(path) || path.equals("index.json")) continue;
                    JsonObject te = new JsonObject();
                    te.addProperty("path", path);
                    te.addProperty("mode", "100644");
                    te.addProperty("type", "blob");
                    te.add("sha", JsonNull.INSTANCE);
                    treeEntries.add(te);
                }

                progress(listener, 0.65, "Creating commit...");
                JsonObject treeBody = new JsonObject();
                treeBody.addProperty("base_tree", treeSha);
                treeBody.add("tree", treeEntries);
                JsonObject newTree = api.postJson(repo + "/git/trees", treeBody);
                String newTreeSha = optString(newTree, "sha");
                JsonObject commitBody = new JsonObject();
                String kindLabel = kind == ContentItem.Kind.MAP ? "map"
                        : kind == ContentItem.Kind.CIRCUIT ? "circuit"
                        : kind == ContentItem.Kind.SCRIPT ? "script" : "texture pack";
                commitBody.addProperty("message", "Remove " + kindLabel + " \"" + title + "\"");
                commitBody.addProperty("tree", newTreeSha);
                JsonArray parents = new JsonArray();
                parents.add(headSha);
                commitBody.add("parents", parents);
                JsonObject newCommit = api.postJson(repo + "/git/commits", commitBody);
                String newCommitSha = optString(newCommit, "sha");

                try {
                    JsonObject patch = new JsonObject();
                    patch.addProperty("sha", newCommitSha);
                    patch.addProperty("force", false);
                    api.patchJson(repo + "/git/refs/heads/main", patch);
                } catch (GitHubApi.ApiException ex) {
                    if (ex.status == 422 || ex.status == 409) {
                        if (attempt < 3) {
                            Thread.sleep(400L * attempt);
                            continue;
                        }
                        throw new IOException("Repository changed concurrently. Please try again.");
                    }
                    throw ex;
                }
                progress(listener, 1.0, "Removed");
                return new Result(kind.name() + "|" + id, id, title, 0, newCommitSha, newIndexText);
            } catch (GitHubApi.ApiException ex) {
                throw new IOException(ex.userMessage());
            }
        }
        throw new IOException("Could not remove item from catalog.");
    }

    private static Result runPublish(Prepared p, boolean allowCatalogAhead, ProgressListener listener) throws Exception {
        String token = AdminSession.token();
        GitHubApi api = new GitHubApi(token);
        String repo = "/repos/" + ContentService.REPO;
        progress(listener, 0.03, "Connecting to GitHub...");

        IOException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                JsonObject ref = api.getJson(repo + "/git/ref/heads/main");
                String headSha = ref.getAsJsonObject("object").get("sha").getAsString();
                JsonObject commit = api.getJson(repo + "/git/commits/" + headSha);
                String treeSha = commit.getAsJsonObject("tree").get("sha").getAsString();
                JsonObject treeResp = api.getJson(repo + "/git/trees/" + treeSha + "?recursive=1");
                Map<String, String> existing = new HashMap<>();
                JsonArray treeArr = treeResp.getAsJsonArray("tree");
                if (treeArr != null) {
                    for (JsonElement el : treeArr) {
                        if (el == null || !el.isJsonObject()) continue;
                        JsonObject o = el.getAsJsonObject();
                        if (optString(o, "type").equals("blob")) {
                            existing.put(optString(o, "path"), optString(o, "sha"));
                        }
                    }
                }

                String indexText = "{\"schema\":1,\"maps\":[],\"circuits\":[],\"scripts\":[],\"texturepacks\":[]}";
                if (existing.containsKey("index.json")) {
                    JsonObject blob = api.getJson(repo + "/git/blobs/" + existing.get("index.json"));
                    indexText = decodeBlobText(blob);
                    if (indexText.getBytes(StandardCharsets.UTF_8).length > MAX_INDEX_BYTES) {
                        throw new IOException("Catalog index.json is too large.");
                    }
                }
                String newIndexText = mergeIndex(indexText, p, existing, allowCatalogAhead);
                byte[] indexBytes = newIndexText.getBytes(StandardCharsets.UTF_8);

                progress(listener, 0.12, "Uploading files...");
                List<FileBlob> toUpload = new ArrayList<>(p.blobs);
                toUpload.add(new FileBlob("index.json", indexBytes));
                JsonArray treeEntries = new JsonArray();
                int done = 0;
                for (FileBlob fb : toUpload) {
                    final double frac = 0.12 + 0.62 * done / Math.max(1, toUpload.size());
                    progress(listener, frac, "Uploading " + baseName(fb.path) + " (" + (done + 1) + "/" + toUpload.size() + ")");
                    JsonObject body = new JsonObject();
                    body.addProperty("content", Base64.getEncoder().encodeToString(fb.data));
                    body.addProperty("encoding", "base64");
                    JsonObject br = api.postJson(repo + "/git/blobs", body);
                    String sha = br.has("sha") ? optString(br, "sha") : "";
                    if (sha.isEmpty()) throw new IOException("GitHub did not return a blob id.");
                    JsonObject te = new JsonObject();
                    te.addProperty("path", fb.path);
                    te.addProperty("mode", "100644");
                    te.addProperty("type", "blob");
                    te.addProperty("sha", sha);
                    treeEntries.add(te);
                    done++;
                }

                Set<String> newPaths = new HashSet<>(p.newPaths);
                newPaths.add("index.json");
                for (String old : p.managedOldPaths) {
                    if (!newPaths.contains(old) && existing.containsKey(old)) {
                        JsonObject te = new JsonObject();
                        te.addProperty("path", old);
                        te.addProperty("mode", "100644");
                        te.addProperty("type", "blob");
                        te.add("sha", JsonNull.INSTANCE);
                        treeEntries.add(te);
                    }
                }

                progress(listener, 0.82, "Creating commit...");
                JsonObject treeBody = new JsonObject();
                treeBody.addProperty("base_tree", treeSha);
                treeBody.add("tree", treeEntries);
                JsonObject newTree = api.postJson(repo + "/git/trees", treeBody);
                String newTreeSha = optString(newTree, "sha");
                if (newTreeSha.isEmpty()) throw new IOException("GitHub did not return a tree id.");

                JsonObject commitBody = new JsonObject();
                commitBody.addProperty("message", commitMessage(p));
                commitBody.addProperty("tree", newTreeSha);
                JsonArray parents = new JsonArray();
                parents.add(headSha);
                commitBody.add("parents", parents);
                JsonObject newCommit = api.postJson(repo + "/git/commits", commitBody);
                String newCommitSha = optString(newCommit, "sha");
                if (newCommitSha.isEmpty()) throw new IOException("GitHub did not return a commit id.");

                progress(listener, 0.93, "Updating branch...");
                JsonObject patch = new JsonObject();
                patch.addProperty("sha", newCommitSha);
                patch.addProperty("force", false);
                try {
                    api.patchJson(repo + "/git/refs/heads/main", patch);
                } catch (GitHubApi.ApiException ex) {
                    if (ex.status == 422 || ex.status == 409) {
                        last = new IOException("Repository changed while publishing, retrying...");
                        if (attempt < 3) {
                            Thread.sleep(400L * attempt);
                            continue;
                        }
                        throw new IOException("Repository changed concurrently. Please try again.");
                    }
                    throw ex;
                }
                progress(listener, 1.0, "Published");
                return new Result(p.itemKey(), p.id, p.title, p.version, newCommitSha, newIndexText);
            } catch (GitHubApi.ApiException ex) {
                throw new IOException(ex.userMessage());
            }
        }
        throw last != null ? last : new IOException("Publish failed.");
    }

    /** Текст кнопки/описания: какие файлы уйдут в репозиторий. */
    public static String describeTarget(LibraryEntry e) {
        if (e == null) return "";
        switch (e.kind) {
            case MAP:
                return (e.item != null ? e.item.file : "maps/" + pyQuote(e.localFile)) + " + .meta.json + preview";
            case CIRCUIT:
                return (e.circuit != null && e.circuit.name != null && !e.circuit.name.trim().isEmpty()
                        ? "circuits/" + pyQuote(sanitizeFilename(e.circuit.name.trim()) + ".logiccircuit")
                        : "circuits/" + pyQuote(e.localFile)) + " + .meta.json + preview";
            case SCRIPT:
                return (e.item != null ? e.item.file : "scripts/" + pyQuote(e.localFile)) + " + .meta.json + preview";
            default:
                int n = 0;
                if (e.localPath != null && Files.isDirectory(e.localPath)) {
                    try (Stream<Path> s = Files.walk(e.localPath)) {
                        n = (int) s.filter(Files::isRegularFile).count();
                    } catch (Exception ignored) {
                    }
                }
                return (e.item != null ? e.item.dir : "texturepacks/" + pyQuote(e.localFile)) + "/ (" + n + " files) + .meta.json + preview";
        }
    }

    // ============================================================
    // Подготовка и проверка
    // ============================================================

    static final class FileBlob {
        final String path;
        final byte[] data;

        FileBlob(String path, byte[] data) {
            this.path = path;
            this.data = data;
        }
    }

    static final class Prepared {
        ContentItem.Kind kind;
        boolean update;
        String existingId;
        String id = "";
        String name = "";
        String title = "";
        String author = "";
        List<String> tags = new ArrayList<>();
        int version = 1;
        String updated = "";
        boolean infoOnly = false;
        int expectedVersion = 0;
        String expectedSha = "";
        String metaPath = "";
        String metaDescription = "";
        boolean hasPreview = true;
        List<FileBlob> blobs = new ArrayList<>();
        Set<String> newPaths = new HashSet<>();
        List<String> managedOldPaths = new ArrayList<>();
        JsonObject indexEntry = new JsonObject();

        String itemKey() {
            return kind.name() + "|" + id;
        }
    }

    static Prepared prepare(ContentItem.Kind kind, LibraryEntry entry, Meta meta, byte[] previewPng) throws IOException {
        if (kind == null || entry == null) throw new IOException("No item selected.");
        if (entry.kind != kind) throw new IOException("Item type mismatch.");
        if (entry.localPath == null || !Files.exists(entry.localPath)) throw new IOException("Local file not found.");
        if (meta == null) meta = new Meta();

        String title = cleanLine(meta.title, 80);
        if (title.isEmpty()) title = cleanLine(entry.displayTitle(), 80);
        if (title.isEmpty()) throw new IOException("Title is required.");
        String description = cleanLine(meta.description == null ? "" : meta.description, 500);
        String author = cleanLine(meta.author == null ? "" : meta.author, 60);
        if (author.isEmpty()) author = "Community";
        List<String> tags = cleanTags(meta.tags);
        if (meta.version < 1 || meta.version > 9999) throw new IOException("Version must be between 1 and 9999.");
        validatePreview(previewPng);

        Prepared p = new Prepared();
        p.kind = kind;
        p.title = title;
        p.author = author;
        p.tags = tags;
        p.version = meta.version;
        p.updated = LocalDate.now().toString();

        ContentItem item = entry.item;
        p.update = item != null;
        p.existingId = item != null ? item.id : null;
        if (item != null) {
            p.expectedVersion = item.version;
            p.expectedSha = item.sha256 == null ? "" : item.sha256;
        }

        switch (kind) {
            case MAP:
                prepareMap(p, entry, item, description, previewPng);
                break;
            case CIRCUIT:
                prepareCircuit(p, entry, item, description, previewPng);
                break;
            case SCRIPT:
                prepareScript(p, entry, item, description, previewPng);
                break;
            default:
                preparePack(p, entry, item, description, previewPng);
        }
        return p;
    }

    /**
     * Подготовка правки только метаданных существующего элемента каталога (без контент-файла).
     */
    static Prepared prepareInfoOnly(ContentItem item, Meta meta, byte[] previewPngOrNull) throws IOException {
        if (item == null) throw new IOException("No catalog item selected.");
        if (meta == null) meta = new Meta();
        String title = cleanLine(meta.title, 80);
        if (title.isEmpty()) title = cleanLine(item.displayTitle(), 80);
        if (title.isEmpty()) throw new IOException("Title is required.");
        String description = cleanLine(meta.description == null ? "" : meta.description, 500);
        String author = cleanLine(meta.author == null ? "" : meta.author, 60);
        if (author.isEmpty()) author = "Community";
        List<String> tags = cleanTags(meta.tags);
        if (meta.version < 1 || meta.version > 9999) throw new IOException("Version must be between 1 and 9999.");
        if (previewPngOrNull != null) validatePreview(previewPngOrNull);

        Prepared p = new Prepared();
        p.kind = item.kind;
        p.infoOnly = true;
        p.update = true;
        p.existingId = item.id;
        p.expectedVersion = item.version;
        p.expectedSha = item.sha256 == null ? "" : item.sha256;
        p.id = item.id;
        p.name = item.name == null ? "" : item.name;
        p.title = title;
        p.author = author;
        p.tags = tags;
        p.version = meta.version;
        p.updated = LocalDate.now().toString();
        p.metaDescription = description;
        p.hasPreview = previewPngOrNull != null;

        String metaRaw;
        String previewRaw;
        String previewField;
        if (item.kind == ContentItem.Kind.TEXTUREPACK) {
            String dirRaw = rawFromIndexPath(item.dir);
            requireRepoPath(dirRaw, "texturepacks/", null);
            String dirName = baseName(dirRaw);
            metaRaw = "texturepacks/" + dirName + ".meta.json";
            previewRaw = item.preview == null || item.preview.isEmpty()
                    ? "previews/texturepacks/" + dirName + ".png" : rawFromIndexPath(item.preview);
            previewField = item.preview == null || item.preview.isEmpty()
                    ? "previews/texturepacks/" + pyQuote(dirName + ".png") : item.preview;
        } else {
            String prefix = item.kind == ContentItem.Kind.MAP ? "maps/"
                    : item.kind == ContentItem.Kind.CIRCUIT ? "circuits/" : "scripts/";
            String suffix = item.kind == ContentItem.Kind.MAP ? ".logicmap"
                    : item.kind == ContentItem.Kind.CIRCUIT ? ".logiccircuit" : ".logicscript";
            String pvDir = item.kind == ContentItem.Kind.MAP ? "maps"
                    : item.kind == ContentItem.Kind.CIRCUIT ? "circuits" : "scripts";
            String oldRaw = rawFromIndexPath(item.file);
            requireRepoPath(oldRaw, prefix, suffix);
            String stem = stemOf(baseName(oldRaw));
            metaRaw = prefix + stem + ".meta.json";
            previewRaw = item.preview == null || item.preview.isEmpty()
                    ? "previews/" + pvDir + "/" + stem + ".png" : rawFromIndexPath(item.preview);
            previewField = item.preview == null || item.preview.isEmpty()
                    ? "previews/" + pvDir + "/" + pyQuote(stem + ".png") : item.preview;
        }
        if (!previewRaw.startsWith("previews/")) throw new IOException("Unexpected preview path in catalog item.");
        p.metaPath = metaRaw;
        p.blobs.add(new FileBlob(metaRaw, metaJson(title, p.name, description, author, tags, p.version, p.updated)));
        if (previewPngOrNull != null) {
            p.blobs.add(new FileBlob(previewRaw, previewPngOrNull));
        }
        for (FileBlob fb : p.blobs) p.newPaths.add(fb.path);

        // indexEntry для info-only собирается в mergeIndex из текущей записи каталога (контент-поля сохраняются).
        JsonObject e = new JsonObject();
        e.addProperty("title", title);
        e.addProperty("description", description);
        e.addProperty("author", author);
        e.add("tags", strArray(tags));
        e.addProperty("version", p.version);
        e.addProperty("updated", p.updated);
        e.addProperty("preview", previewField);
        p.indexEntry = e;
        return p;
    }

    private static void prepareMap(Prepared p, LibraryEntry entry, ContentItem item,
                                   String description, byte[] previewPng) throws IOException {
        Path file = entry.localPath;
        long size = Files.size(file);
        if (size <= 0) throw new IOException("Map file is empty.");
        if (size > MAX_SINGLE_FILE) throw new IOException("Map file is too large (max 48 MB).");
        byte[] bytes = Files.readAllBytes(file);
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
        JsonObject stats = parseMapStats(text);
        String localName = file.getFileName().toString();
        if (!localName.toLowerCase(Locale.ROOT).endsWith(".logicmap")) throw new IOException("Map file must have .logicmap extension.");
        checkSafeFileName(stemOf(localName), "Map name");

        String repoFileRaw;
        String stem;
        String fileName;
        String id;
        String name;
        if (p.update) {
            String oldRaw = rawFromIndexPath(item.file);
            requireRepoPath(oldRaw, "maps/", ".logicmap");
            repoFileRaw = oldRaw;
            fileName = baseName(oldRaw);
            stem = stemOf(fileName);
            id = item.id == null || item.id.isEmpty() ? stem : item.id;
            name = item.name == null || item.name.isEmpty() ? stem : item.name;
        } else {
            fileName = localName;
            stem = stemOf(fileName);
            id = stem;
            name = stem;
            repoFileRaw = "maps/" + fileName;
        }
        p.id = id;
        p.name = name;

        String fileField = "maps/" + pyQuote(fileName);
        String metaRaw = "maps/" + stem + ".meta.json";
        String previewRaw = "previews/maps/" + stem + ".png";
        String previewField = "previews/maps/" + pyQuote(stem + ".png");
        p.metaPath = metaRaw;
        p.metaDescription = description;

        p.blobs.add(new FileBlob(repoFileRaw, bytes));
        p.blobs.add(new FileBlob(metaRaw, metaJson(p.title, name, description, p.author, p.tags, p.version, p.updated)));
        p.blobs.add(new FileBlob(previewRaw, previewPng));
        for (FileBlob fb : p.blobs) p.newPaths.add(fb.path);

        if (p.update) {
            String oldStem = stemOf(baseName(rawFromIndexPath(item.file)));
            p.managedOldPaths.add(rawFromIndexPath(item.file));
            p.managedOldPaths.add("maps/" + oldStem + ".meta.json");
            if (item.preview != null && !item.preview.isEmpty()) p.managedOldPaths.add(rawFromIndexPath(item.preview));
            else p.managedOldPaths.add("previews/maps/" + oldStem + ".png");
        }

        JsonObject entryJ = new JsonObject();
        entryJ.addProperty("id", id);
        entryJ.addProperty("name", name);
        entryJ.addProperty("title", p.title);
        entryJ.addProperty("description", description);
        entryJ.addProperty("author", p.author);
        entryJ.add("tags", strArray(p.tags));
        entryJ.addProperty("file", fileField);
        entryJ.addProperty("size", size);
        entryJ.addProperty("sha256", sha256(bytes));
        entryJ.addProperty("version", p.version);
        entryJ.addProperty("updated", p.updated);
        entryJ.addProperty("preview", previewField);
        entryJ.add("stats", stats);
        p.indexEntry = entryJ;
    }

    private static void prepareCircuit(Prepared p, LibraryEntry entry, ContentItem item,
                                       String description, byte[] previewPng) throws IOException {
        Path file = entry.localPath;
        long size = Files.size(file);
        if (size <= 0) throw new IOException("Circuit file is empty.");
        if (size > MAX_SINGLE_FILE) throw new IOException("Circuit file is too large.");
        byte[] bytes = Files.readAllBytes(file);
        JsonObject d;
        try {
            JsonElement el = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (el == null || !el.isJsonObject()) throw new IOException("not an object");
            d = el.getAsJsonObject();
        } catch (Exception ex) {
            throw new IOException("Circuit file is not valid JSON.");
        }
        String name = optString(d, "name").trim();
        if (name.isEmpty()) throw new IOException("Circuit has an empty name.");
        JsonArray blocks = d.has("blocks") && d.get("blocks").isJsonArray() ? d.getAsJsonArray("blocks") : null;
        if (blocks == null || blocks.size() == 0) throw new IOException("Circuit has no blocks.");
        int width = optIntStrict(d, "width");
        int height = optIntStrict(d, "height");
        if (width <= 0 || height <= 0) throw new IOException("Circuit has invalid width/height.");
        for (JsonElement row : blocks) {
            if (row == null || !row.isJsonArray() || row.getAsJsonArray().size() != width) {
                throw new IOException("Circuit block row has wrong width.");
            }
        }
        JsonArray ports = d.has("ports") && d.get("ports").isJsonArray() ? d.getAsJsonArray("ports") : new JsonArray();
        int inputs = 0, outputs = 0;
        for (JsonElement pe : ports) {
            if (pe != null && pe.isJsonObject() && "IN".equals(optString(pe.getAsJsonObject(), "kind"))) inputs++;
            if (pe != null && pe.isJsonObject() && "OUT".equals(optString(pe.getAsJsonObject(), "kind"))) outputs++;
        }
        int layers = 1;
        if (d.has("extraLayers") && d.get("extraLayers").isJsonArray()) layers = 1 + d.getAsJsonArray("extraLayers").size();
        String label = optString(d, "label").trim();
        String descFromJson = optString(d, "description").trim();
        String finalDescription = description.isEmpty() ? cleanLine(descFromJson, 500) : description;

        String localName = file.getFileName().toString();
        String expectedFile = sanitizeFilename(name) + ".logiccircuit";
        if (!localName.equals(expectedFile)) {
            throw new IOException("Circuit file must be named \"" + expectedFile + "\" (circuit name is \"" + name + "\").");
        }
        checkSafeFileName(stemOf(localName), "Circuit name");

        String cid = optString(d, "id").trim();
        String stem = stemOf(localName);
        String id;
        if (p.update) {
            String oldRaw = rawFromIndexPath(item.file);
            requireRepoPath(oldRaw, "circuits/", ".logiccircuit");
            if (!item.id.isEmpty() && !cid.isEmpty() && !item.id.equals(cid)) {
                throw new IOException("Circuit id \"" + cid + "\" does not match the catalog item \"" + item.id + "\".");
            }
            id = item.id.isEmpty() ? (cid.isEmpty() ? stem : cid) : item.id;
        } else {
            id = cid.isEmpty() ? stem : cid;
        }
        if (id.length() > 80 || id.indexOf('/') >= 0 || id.indexOf('\\') >= 0) throw new IOException("Circuit id is invalid.");
        p.id = id;
        p.name = name;

        String repoFileRaw = "circuits/" + localName;
        String metaRaw = "circuits/" + stem + ".meta.json";
        String previewRaw = "previews/circuits/" + stem + ".png";
        String previewField = "previews/circuits/" + pyQuote(stem + ".png");
        String fileField = "circuits/" + pyQuote(localName);
        p.metaPath = metaRaw;
        p.metaDescription = finalDescription;

        p.blobs.add(new FileBlob(repoFileRaw, bytes));
        p.blobs.add(new FileBlob(metaRaw, metaJson(p.title, name, finalDescription, p.author, p.tags, p.version, p.updated)));
        p.blobs.add(new FileBlob(previewRaw, previewPng));
        for (FileBlob fb : p.blobs) p.newPaths.add(fb.path);

        if (p.update) {
            String oldRaw = rawFromIndexPath(item.file);
            String oldStem = stemOf(baseName(oldRaw));
            p.managedOldPaths.add(oldRaw);
            p.managedOldPaths.add("circuits/" + oldStem + ".meta.json");
            if (item.preview != null && !item.preview.isEmpty()) p.managedOldPaths.add(rawFromIndexPath(item.preview));
            else p.managedOldPaths.add("previews/circuits/" + oldStem + ".png");
        }

        JsonObject stats = new JsonObject();
        stats.addProperty("width", width);
        stats.addProperty("height", height);
        stats.addProperty("layers", layers);
        stats.addProperty("ports", ports.size());
        stats.addProperty("inputs", inputs);
        stats.addProperty("outputs", outputs);
        stats.addProperty("label", label);

        JsonObject entryJ = new JsonObject();
        entryJ.addProperty("id", id);
        entryJ.addProperty("name", name);
        entryJ.addProperty("title", p.title);
        entryJ.addProperty("description", finalDescription);
        entryJ.addProperty("author", p.author);
        entryJ.add("tags", strArray(p.tags));
        entryJ.addProperty("file", fileField);
        entryJ.addProperty("size", size);
        entryJ.addProperty("sha256", sha256(bytes));
        entryJ.addProperty("version", p.version);
        entryJ.addProperty("updated", p.updated);
        entryJ.addProperty("preview", previewField);
        entryJ.add("stats", stats);
        p.indexEntry = entryJ;
    }

    private static void prepareScript(Prepared p, LibraryEntry entry, ContentItem item,
                                      String description, byte[] previewPng) throws IOException {
        Path file = entry.localPath;
        long size = Files.size(file);
        if (size <= 0) throw new IOException("Script file is empty.");
        if (size > MAX_SINGLE_FILE) throw new IOException("Script file is too large.");
        byte[] bytes = Files.readAllBytes(file);
        for (byte b : bytes) if (b == 0) throw new IOException("Script file must be plain text.");
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
        int lines = countScriptLines(text);
        if (lines <= 0) throw new IOException("Script file is empty.");
        String localName = file.getFileName().toString();
        if (!localName.toLowerCase(Locale.ROOT).endsWith(".logicscript")) {
            throw new IOException("Script file must have .logicscript extension.");
        }
        checkSafeFileName(stemOf(localName), "Script name");

        String repoFileRaw;
        String stem;
        String fileName;
        String id;
        String name;
        if (p.update) {
            String oldRaw = rawFromIndexPath(item.file);
            requireRepoPath(oldRaw, "scripts/", ".logicscript");
            repoFileRaw = oldRaw;
            fileName = baseName(oldRaw);
            stem = stemOf(fileName);
            id = item.id == null || item.id.isEmpty() ? stem : item.id;
            name = item.name == null || item.name.isEmpty() ? stem : item.name;
        } else {
            fileName = localName;
            stem = stemOf(fileName);
            id = stem;
            name = stem;
            repoFileRaw = "scripts/" + fileName;
        }
        p.id = id;
        p.name = name;

        String fileField = "scripts/" + pyQuote(fileName);
        String metaRaw = "scripts/" + stem + ".meta.json";
        String previewRaw = "previews/scripts/" + stem + ".png";
        String previewField = "previews/scripts/" + pyQuote(stem + ".png");
        p.metaPath = metaRaw;
        p.metaDescription = description;

        p.blobs.add(new FileBlob(repoFileRaw, bytes));
        p.blobs.add(new FileBlob(metaRaw, metaJson(p.title, name, description, p.author, p.tags, p.version, p.updated)));
        p.blobs.add(new FileBlob(previewRaw, previewPng));
        for (FileBlob fb : p.blobs) p.newPaths.add(fb.path);

        if (p.update) {
            String oldRaw = rawFromIndexPath(item.file);
            String oldStem = stemOf(baseName(oldRaw));
            p.managedOldPaths.add(oldRaw);
            p.managedOldPaths.add("scripts/" + oldStem + ".meta.json");
            if (item.preview != null && !item.preview.isEmpty()) p.managedOldPaths.add(rawFromIndexPath(item.preview));
            else p.managedOldPaths.add("previews/scripts/" + oldStem + ".png");
        }

        JsonObject stats = new JsonObject();
        stats.addProperty("lines", lines);

        JsonObject entryJ = new JsonObject();
        entryJ.addProperty("id", id);
        entryJ.addProperty("name", name);
        entryJ.addProperty("title", p.title);
        entryJ.addProperty("description", description);
        entryJ.addProperty("author", p.author);
        entryJ.add("tags", strArray(p.tags));
        entryJ.addProperty("file", fileField);
        entryJ.addProperty("size", size);
        entryJ.addProperty("sha256", sha256(bytes));
        entryJ.addProperty("version", p.version);
        entryJ.addProperty("updated", p.updated);
        entryJ.addProperty("preview", previewField);
        entryJ.add("stats", stats);
        p.indexEntry = entryJ;
    }

    private static int countScriptLines(String text) {
        if (text == null || text.isEmpty()) return 0;
        int count = 0, n = text.length();
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                count++;
                if (i + 1 < n && text.charAt(i + 1) == '\n') i++;
            } else if (c == '\n') {
                count++;
            }
        }
        char last = text.charAt(n - 1);
        if (last != '\n' && last != '\r') count++;
        return count;
    }

    private static void preparePack(Prepared p, LibraryEntry entry, ContentItem item,
                                    String description, byte[] previewPng) throws IOException {
        Path dir = entry.localPath;
        if (!Files.isDirectory(dir)) throw new IOException("Texture pack folder not found.");
        String localDirName = dir.getFileName().toString();
        String repoDirRaw;
        String dirName;
        String id;
        String name;
        String oldDirRaw = null;
        if (p.update) {
            oldDirRaw = rawFromIndexPath(item.dir);
            requireRepoPath(oldDirRaw, "texturepacks/", null);
            repoDirRaw = oldDirRaw;
            dirName = baseName(oldDirRaw);
            id = item.id == null || item.id.isEmpty() ? dirName : item.id;
            name = item.name == null || item.name.isEmpty() ? dirName : item.name;
        } else {
            checkSafeFileName(localDirName, "Texture pack name");
            dirName = localDirName;
            repoDirRaw = "texturepacks/" + dirName;
            id = dirName;
            name = dirName;
        }
        p.id = id;
        p.name = name;

        Path colorsPath = dir.resolve("colors.json");
        if (!Files.isRegularFile(colorsPath)) throw new IOException("colors.json is required.");
        JsonObject colors;
        try {
            JsonElement el = JsonParser.parseString(Files.readString(colorsPath, StandardCharsets.UTF_8));
            if (el == null || !el.isJsonObject()) throw new IOException("not an object");
            colors = el.getAsJsonObject();
        } catch (IOException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IOException("colors.json is invalid JSON.");
        }
        for (String key : REQUIRED_COLORS) {
            String val = colors.has(key) && colors.get(key).isJsonPrimitive() ? optString(colors, key) : null;
            if (val == null || !HEX.matcher(val).matches()) {
                throw new IOException("colors.json: color '" + key + "' must be #RRGGBB.");
            }
        }
        for (String s : REQUIRED_SPRITES) {
            Path sp = dir.resolve(s + ".png");
            if (!Files.isRegularFile(sp) || Files.size(sp) == 0) throw new IOException("Texture pack is missing sprite " + s + ".png.");
        }

        List<FileBlob> packFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> all = new ArrayList<>();
            walk.forEach(all::add);
            for (Path f : all) {
                if (f.equals(dir)) continue;
                if (Files.isSymbolicLink(f)) throw new IOException("Texture pack must not contain symbolic links.");
                if (!Files.isRegularFile(f)) continue;
                String rel = dir.relativize(f).toString().replace('\\', '/');
                if (isHiddenOrTemp(rel)) continue;
                boolean allowed = rel.equals("colors.json")
                        || (rel.toLowerCase(Locale.ROOT).endsWith(".png") && isSafeRelPath(rel));
                if (!allowed) throw new IOException("Texture pack contains unsupported file: " + rel);
                long sz = Files.size(f);
                if (sz > MAX_SINGLE_FILE) throw new IOException("File is too large: " + rel);
                packFiles.add(new FileBlob(rel, Files.readAllBytes(f)));
                if (packFiles.size() > MAX_PACK_FILES) throw new IOException("Texture pack has too many files (max " + MAX_PACK_FILES + ").");
            }
        }
        packFiles.sort(Comparator.comparing(b -> b.path));

        long total = 0;
        StringBuilder digestSrc = new StringBuilder();
        JsonArray filesArr = new JsonArray();
        List<FileBlob> blobs = new ArrayList<>();
        for (FileBlob fb : packFiles) {
            total += fb.data.length;
            if (total > MAX_PACK_TOTAL) throw new IOException("Texture pack is too large (max 32 MB).");
            String fsha = sha256(fb.data);
            digestSrc.append(fb.path).append(':').append(fsha).append('\n');
            JsonObject fo = new JsonObject();
            fo.addProperty("path", fb.path);
            fo.addProperty("size", fb.data.length);
            fo.addProperty("sha256", fsha);
            filesArr.add(fo);
            blobs.add(new FileBlob(repoDirRaw + "/" + fb.path, fb.data));
        }
        String packSha = sha256(digestSrc.toString().getBytes(StandardCharsets.UTF_8));

        String colorsAuthor = optString(colors, "author").trim();
        String author = cleanLine(p.author, 60);
        // Если автор не задан явно (или остался значением по умолчанию), берём автора из colors.json.
        if ((author.isEmpty() || author.equals("Community")) && !colorsAuthor.isEmpty() && !"Unknown".equals(colorsAuthor)) {
            author = cleanLine(colorsAuthor, 60);
        }
        if (author.isEmpty() || "Unknown".equals(author)) author = "Community";
        p.author = author;

        String metaRaw = "texturepacks/" + dirName + ".meta.json";
        String previewRaw = "previews/texturepacks/" + dirName + ".png";
        String previewField = "previews/texturepacks/" + pyQuote(dirName + ".png");
        String dirField = "texturepacks/" + pyQuote(dirName);
        p.metaPath = metaRaw;
        p.metaDescription = description;

        p.blobs.addAll(blobs);
        p.blobs.add(new FileBlob(metaRaw, metaJson(p.title, name, description, p.author, p.tags, p.version, p.updated)));
        p.blobs.add(new FileBlob(previewRaw, previewPng));
        for (FileBlob fb : p.blobs) p.newPaths.add(fb.path);

        if (p.update) {
            String oldStore = oldDirRaw;
            p.managedOldPaths.add(oldStore);
            p.managedOldPaths.add("texturepacks/" + baseName(oldStore) + ".meta.json");
            if (item.preview != null && !item.preview.isEmpty()) p.managedOldPaths.add(rawFromIndexPath(item.preview));
            else p.managedOldPaths.add("previews/texturepacks/" + baseName(oldStore) + ".png");
            // файлы внутри старой папки, которых нет в новой версии, будут удалены в mergeIndex/publish по префиксу
        }

        JsonObject colorsOut = new JsonObject();
        for (String k : REQUIRED_COLORS) colorsOut.addProperty(k, optString(colors, k));
        JsonArray spritesOut = new JsonArray();
        for (String s : REQUIRED_SPRITES) spritesOut.add(s);

        JsonObject entryJ = new JsonObject();
        entryJ.addProperty("id", id);
        entryJ.addProperty("name", name);
        entryJ.addProperty("title", p.title);
        entryJ.addProperty("description", description);
        entryJ.addProperty("author", p.author);
        entryJ.add("tags", strArray(p.tags));
        entryJ.addProperty("dir", dirField);
        entryJ.addProperty("size", total);
        entryJ.addProperty("sha256", packSha);
        entryJ.addProperty("version", p.version);
        entryJ.addProperty("updated", p.updated);
        entryJ.addProperty("preview", previewField);
        entryJ.add("colors", colorsOut);
        entryJ.add("sprites", spritesOut);
        entryJ.add("files", filesArr);
        p.indexEntry = entryJ;
    }

    // ============================================================
    // index.json: слияние и сортировка (как в tools/build_index.py)
    // ============================================================

    private static String mergeIndex(String indexText, Prepared p, Map<String, String> existingTree,
                                     boolean allowCatalogAhead) throws IOException {
        JsonObject rootObj;
        try {
            JsonElement el = JsonParser.parseString(indexText);
            if (el == null || !el.isJsonObject()) throw new IOException("bad index");
            rootObj = el.getAsJsonObject();
        } catch (IOException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IOException("Catalog index.json is invalid.");
        }
        if (optInt(rootObj, "schema", 0) != 1) throw new IOException("Unsupported catalog schema.");
        String key = p.kind == ContentItem.Kind.MAP ? "maps"
                : p.kind == ContentItem.Kind.CIRCUIT ? "circuits"
                : p.kind == ContentItem.Kind.SCRIPT ? "scripts" : "texturepacks";
        JsonArray arr = rootObj.has(key) && rootObj.get(key).isJsonArray() ? rootObj.getAsJsonArray(key) : new JsonArray();
        List<JsonObject> list = new ArrayList<>();
        for (JsonElement el : arr) if (el != null && el.isJsonObject()) list.add(el.getAsJsonObject());

        if (p.update) {
            int found = -1;
            for (int i = 0; i < list.size(); i++) {
                if (p.existingId != null && p.existingId.equals(optString(list.get(i), "id"))) {
                    found = i;
                    break;
                }
            }
            if (found < 0) {
                throw new IOException("Catalog item \"" + p.existingId + "\" no longer exists in the repository. Refresh the library and try again.");
            }
            JsonObject prev = list.get(found);
            int curVersion = optInt(prev, "version", 0);
            String curSha = optString(prev, "sha256");
            boolean moved = p.expectedVersion > 0
                    ? (curVersion != p.expectedVersion
                        || (!p.expectedSha.isEmpty() && !curSha.isEmpty() && !p.expectedSha.equalsIgnoreCase(curSha)))
                    : (!p.expectedSha.isEmpty() && !curSha.isEmpty() && !p.expectedSha.equalsIgnoreCase(curSha));
            if (moved && !allowCatalogAhead) {
                throw new CatalogMovedException(curVersion, optString(prev, "title"), p.infoOnly);
            }
            if (p.infoOnly) {
                if (p.version < curVersion) {
                    p.version = curVersion;
                    rebuildMetaBlob(p, false);
                }
                JsonObject merged = prev.deepCopy();
                merged.addProperty("title", p.title);
                merged.addProperty("description", p.metaDescription);
                merged.addProperty("author", p.author);
                merged.add("tags", strArray(p.tags));
                merged.addProperty("version", p.version);
                merged.addProperty("updated", p.updated);
                if (p.hasPreview) {
                    merged.addProperty("preview", optString(p.indexEntry, "preview"));
                }
                p.indexEntry = merged;
            } else if (moved) {
                // Публикация «поверх» ушедшего вперёд каталога: новая версия = текущая в каталоге + 1.
                if (p.version <= curVersion) {
                    p.version = curVersion + 1;
                    rebuildMetaBlob(p, true);
                }
            }
            // для обновления контента текстурпака удаляем старые файлы папки, которых нет в новой версии
            // (при правке только информации файлы пака не трогаем)
            if (!p.infoOnly && p.kind == ContentItem.Kind.TEXTUREPACK) {
                String oldDir = "texturepacks/" + baseName(rawFromIndexPath(optString(prev, "dir"))) + "/";
                for (String path : existingTree.keySet()) {
                    if (path.startsWith(oldDir)) p.managedOldPaths.add(path);
                }
            }
            list.set(found, p.indexEntry);
        } else {
            for (JsonObject o : list) {
                if (p.id.equals(optString(o, "id"))) {
                    throw new IOException("An item with id \"" + p.id + "\" already exists in the catalog. Publish it as an update or rename it.");
                }
            }
            for (String path : p.newPaths) {
                if (!isMetaOrPreview(path) && existingTree.containsKey(path)) {
                    throw new IOException("Repository already contains file " + path + ". Rename the item or publish as an update.");
                }
            }
            list.add(p.indexEntry);
        }

        final String sortField = p.kind == ContentItem.Kind.TEXTUREPACK ? "dir" : "file";
        list.sort(Comparator
                .comparing((JsonObject o) -> sortKey(o, sortField))
                .thenComparing(o -> optString(o, "name").toLowerCase(Locale.ROOT))
                .thenComparing(o -> optString(o, "id")));
        JsonArray sorted = new JsonArray();
        for (JsonObject o : list) sorted.add(o);
        rootObj.add(key, sorted);
        if (!rootObj.has("schema")) rootObj.addProperty("schema", 1);
        return GSON.toJson(rootObj) + "\n";
    }

    private static void rebuildMetaBlob(Prepared p, boolean refreshUpdated) {
        if (refreshUpdated) p.updated = LocalDate.now().toString();
        byte[] meta = metaJson(p.title, p.name, p.metaDescription, p.author, p.tags, p.version, p.updated);
        for (int i = 0; i < p.blobs.size(); i++) {
            if (p.blobs.get(i).path.equals(p.metaPath)) {
                p.blobs.set(i, new FileBlob(p.metaPath, meta));
                break;
            }
        }
        if (p.indexEntry != null) {
            p.indexEntry.addProperty("version", p.version);
            p.indexEntry.addProperty("updated", p.updated);
        }
    }

    /** Краткое описание того, что изменится при правке только информации. */
    public static String describeInfoTarget(LibraryEntry e) {
        if (e == null || e.item == null) return "";
        ContentItem it = e.item;
        try {
            if (it.kind == ContentItem.Kind.TEXTUREPACK) {
                String dirName = baseName(rawFromIndexPath(it.dir));
                return "texturepacks/" + dirName + ".meta.json + index.json";
            }
            String stem = stemOf(baseName(rawFromIndexPath(it.file)));
            String dir = it.kind == ContentItem.Kind.MAP ? "maps"
                    : it.kind == ContentItem.Kind.CIRCUIT ? "circuits" : "scripts";
            return dir + "/" + stem + ".meta.json + index.json";
        } catch (Exception ex) {
            return ".meta.json + index.json";
        }
    }

    private static String sortKey(JsonObject o, String field) {
        String raw = optString(o, field);
        try {
            return baseName(rawFromIndexPath(raw)).toLowerCase(Locale.ROOT);
        } catch (Exception ex) {
            return optString(o, "name").toLowerCase(Locale.ROOT);
        }
    }

    private static boolean isMetaOrPreview(String path) {
        return path.startsWith("previews/") || path.endsWith(".meta.json");
    }

    private static String decodeBlobText(JsonObject blob) throws IOException {
        String content = optString(blob, "content");
        String enc = optString(blob, "encoding");
        try {
            byte[] bytes;
            if ("base64".equals(enc)) {
                content = content.replaceAll("\\s+", "");
                bytes = Base64.getDecoder().decode(content);
            } else {
                bytes = content.getBytes(StandardCharsets.UTF_8);
            }
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IOException("Could not decode index.json from repository.");
        }
    }

    // ============================================================
    // Метаданные и валидация
    // ============================================================

    private static byte[] metaJson(String title, String name, String description, String author,
                                   List<String> tags, int version, String updated) {
        JsonObject m = new JsonObject();
        if (title != null && !title.equals(name)) m.addProperty("title", title);
        m.addProperty("description", description == null ? "" : description);
        m.addProperty("author", author == null || author.isEmpty() ? "Community" : author);
        m.add("tags", strArray(tags));
        m.addProperty("version", version);
        m.addProperty("updated", updated);
        return (GSON.toJson(m) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static JsonArray strArray(List<String> list) {
        JsonArray a = new JsonArray();
        if (list != null) for (String s : list) a.add(s);
        return a;
    }

    public static String cleanLine(String s, int max) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        boolean lastSpace = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                if (c == '\n' || c == '\r' || c == '\t') c = ' ';
                else continue;
            }
            if (c == ' ') {
                if (lastSpace) continue;
                lastSpace = true;
            } else {
                lastSpace = false;
            }
            sb.append(c);
        }
        String out = sb.toString().trim();
        if (out.length() > max) out = out.substring(0, max).trim();
        return out;
    }

    public static List<String> cleanTags(List<String> raw) throws IOException {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        Set<String> seen = new HashSet<>();
        for (String t : raw) {
            String c = cleanLine(t, 100);
            if (c.isEmpty()) continue;
            if (c.length() > 24) throw new IOException("Tag is too long (max 24 characters): " + c);
            String k = c.toLowerCase(Locale.ROOT);
            if (seen.add(k)) out.add(c);
        }
        if (out.size() > 8) throw new IOException("Too many tags (max 8).");
        return out;
    }

    public static List<String> splitTags(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String part : raw.split(",")) {
            String c = cleanLine(part, 100);
            if (!c.isEmpty()) out.add(c);
        }
        return out;
    }

    private static void validatePreview(byte[] png) throws IOException {
        if (png == null || png.length < 100) throw new IOException("Preview image is missing.");
        if (png.length > MAX_PREVIEW_BYTES) throw new IOException("Preview image is too large.");
        if ((png[0] & 0xFF) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G'
                || (png[4] & 0xFF) != 0x0D || (png[5] & 0xFF) != 0x0A || (png[6] & 0xFF) != 0x1A || (png[7] & 0xFF) != 0x0A) {
            throw new IOException("Preview is not a PNG image.");
        }
    }

    private static JsonObject parseMapStats(String text) throws IOException {
        String[] lines = text.split("\\r?\\n", -1);
        if (lines.length == 0 || !lines[0].trim().startsWith("#LOGICMAP")) {
            throw new IOException("Map must start with #LOGICMAP.");
        }
        int size = -1, layers = -1;
        for (int i = 0; i < Math.min(10, lines.length); i++) {
            String s = lines[i].trim();
            if (s.startsWith("size=")) {
                try {
                    size = Integer.parseInt(s.substring(5).trim());
                } catch (NumberFormatException ex) {
                    throw new IOException("Map has invalid size= header.");
                }
            } else if (s.startsWith("layers=")) {
                try {
                    layers = Integer.parseInt(s.substring(7).trim());
                } catch (NumberFormatException ex) {
                    throw new IOException("Map has invalid layers= header.");
                }
            }
        }
        if (size <= 0 || layers <= 0) throw new IOException("Map size/layers missing or invalid.");
        int notC = 0, andC = 0, orC = 0, xorC = 0, arrows = 0, pegs = 0, powers = 0, texts = 0, total = 0;
        boolean reading = false;
        int rows = 0;
        for (int i = 1; i < lines.length; i++) {
            String s = lines[i].trim();
            if (s.isEmpty()) continue;
            if (s.startsWith("#layer")) {
                reading = true;
                continue;
            }
            if (s.equals("---")) {
                reading = !reading;
                continue;
            }
            if (!reading) continue;
            rows++;
            for (String block : s.split(" ")) {
                if (block.isEmpty() || block.equals("0")) continue;
                total++;
                if (block.startsWith("text_")) {
                    texts++;
                    continue;
                }
                if (block.equals("power")) {
                    powers++;
                    continue;
                }
                int us = block.indexOf('_');
                if (us <= 0) continue;
                String name = block.substring(0, us);
                switch (name) {
                    case "not": notC++; break;
                    case "and": andC++; break;
                    case "or": orC++; break;
                    case "xor": xorC++; break;
                    case "arrow": case "bridge": case "getter": arrows++; break;
                    case "peg": pegs++; break;
                    default: break;
                }
            }
        }
        if (rows == 0) throw new IOException("Map has no data rows.");
        int logic = notC + andC + orC + xorC;
        int tr = notC * 2 + andC * 6 + orC * 6 + xorC * 12;
        JsonObject st = new JsonObject();
        st.addProperty("width", size);
        st.addProperty("height", size);
        st.addProperty("layers", layers);
        st.addProperty("logicGates", logic);
        st.addProperty("approxTransistors", tr);
        st.addProperty("arrows", arrows);
        st.addProperty("pegs", pegs);
        st.addProperty("powers", powers);
        st.addProperty("texts", texts);
        st.addProperty("totalBlocks", total);
        return st;
    }

    // ============================================================
    // Пути, имена, хеши
    // ============================================================

    /** Кодирование компонента пути как Python urllib.parse.quote (unreserved: A-Z a-z 0-9 - _ . ~). */
    static String pyQuote(String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append((char) c);
            } else {
                sb.append('%').append(String.format("%02X", c));
            }
        }
        return sb.toString();
    }

    /** Обратное преобразование относительного пути из index.json (file/dir/preview) в сырой путь. */
    static String rawFromIndexPath(String encoded) throws IOException {
        if (encoded == null || encoded.isEmpty()) throw new IOException("Catalog item has no file path.");
        try {
            String raw = URLDecoder.decode(encoded.replace("+", "%2B"), StandardCharsets.UTF_8);
            if (raw.startsWith("/") || raw.endsWith("/") || raw.contains("\\") || raw.contains("..") || raw.toLowerCase(Locale.ROOT).contains("%2e")) {
                throw new IOException("Unsafe path in catalog item.");
            }
            for (String seg : raw.split("/")) {
                if (seg.isEmpty() || seg.equals(".") || seg.equals("..") || seg.startsWith(".")) {
                    throw new IOException("Unsafe path in catalog item.");
                }
            }
            return raw;
        } catch (IOException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IOException("Invalid path in catalog item.");
        }
    }

    private static void requireRepoPath(String raw, String prefix, String suffix) throws IOException {
        if (!raw.startsWith(prefix)) throw new IOException("Unexpected catalog path: " + raw);
        String rest = raw.substring(prefix.length());
        if (rest.isEmpty() || rest.contains("/")) throw new IOException("Unexpected catalog path: " + raw);
        if (suffix != null && !rest.toLowerCase(Locale.ROOT).endsWith(suffix)) throw new IOException("Unexpected catalog file type: " + raw);
    }

    static String sanitizeFilename(String name) {
        String s = name == null ? "" : name.trim();
        s = s.replaceAll("[<>:\"/\\\\|?*]", "_");
        s = s.replaceAll("[. ]+$", "");
        if (s.isEmpty()) s = "item";
        return s;
    }

    private static void checkSafeFileName(String name, String what) throws IOException {
        if (name == null || name.isEmpty() || name.length() > 100) throw new IOException(what + " has invalid length.");
        if (name.startsWith(".") || name.endsWith(".") || name.endsWith(" ")) throw new IOException(what + " is not allowed.");
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7F || "<>:\"/\\|?*".indexOf(c) >= 0) throw new IOException(what + " contains invalid characters.");
        }
    }

    private static boolean isSafeRelPath(String rel) {
        if (rel == null || rel.isEmpty() || rel.startsWith("/") || rel.contains("\\")) return false;
        for (String seg : rel.split("/")) {
            if (seg.isEmpty() || seg.equals(".") || seg.equals("..") || seg.startsWith(".")) return false;
        }
        return true;
    }

    private static boolean isHiddenOrTemp(String rel) {
        for (String seg : rel.split("/")) {
            if (seg.startsWith(".") || seg.endsWith(".tmp")) return true;
        }
        return false;
    }

    private static String baseName(String path) {
        int i = path.lastIndexOf('/');
        return i >= 0 ? path.substring(i + 1) : path;
    }

    static String stemOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    static String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String commitMessage(Prepared p) {
        String kind = p.kind == ContentItem.Kind.MAP ? "map"
                : p.kind == ContentItem.Kind.CIRCUIT ? "circuit"
                : p.kind == ContentItem.Kind.SCRIPT ? "script" : "texture pack";
        return (p.update ? "Update " : "Add ") + kind + " \"" + p.title + "\" (v" + p.version + ")";
    }

    private static void progress(ProgressListener l, double f, String msg) {
        if (l == null) return;
        try {
            l.onProgress(Math.max(0.0, Math.min(1.0, f)), msg == null ? "" : msg);
        } catch (Exception ignored) {
        }
    }

    private static String optString(JsonObject o, String key) {
        if (o == null || !o.has(key)) return "";
        try {
            JsonElement e = o.get(key);
            if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return "";
            return e.getAsString();
        } catch (Exception ex) {
            return "";
        }
    }

    private static int optInt(JsonObject o, String key, int def) {
        if (o == null || !o.has(key)) return def;
        try {
            return o.get(key).getAsInt();
        } catch (Exception ex) {
            return def;
        }
    }

    private static int optIntStrict(JsonObject o, String key) {
        if (o == null || !o.has(key)) return Integer.MIN_VALUE;
        try {
            JsonElement e = o.get(key);
            if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) return Integer.MIN_VALUE;
            return e.getAsInt();
        } catch (Exception ex) {
            return Integer.MIN_VALUE;
        }
    }
}
