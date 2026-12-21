package com.app.content;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Разобранный index.json каталога контента. */
public final class ContentCatalog {
    public final List<ContentItem> items;

    private ContentCatalog(List<ContentItem> items) {
        this.items = items;
    }

    public List<ContentItem> byKind(ContentItem.Kind kind) {
        List<ContentItem> out = new ArrayList<>();
        for (ContentItem it : items) if (it.kind == kind) out.add(it);
        return out;
    }

    public int count(ContentItem.Kind kind) {
        int n = 0;
        for (ContentItem it : items) if (it.kind == kind) n++;
        return n;
    }

    public static ContentCatalog parse(String json) throws IOException {
        JsonObject root;
        try {
            JsonElement el = JsonParser.parseString(json);
            if (el == null || !el.isJsonObject()) throw new IOException("Catalog is not a JSON object");
            root = el.getAsJsonObject();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Invalid catalog JSON");
        }
        int schema = optInt(root, "schema", 0);
        if (schema != 1) throw new IOException("Unsupported catalog schema: " + schema);
        List<ContentItem> items = new ArrayList<>();
        parseMaps(root.getAsJsonArray("maps"), items);
        parseCircuits(root.getAsJsonArray("circuits"), items);
        parseScripts(root.getAsJsonArray("scripts"), items);
        parsePacks(root.getAsJsonArray("texturepacks"), items);
        return new ContentCatalog(items);
    }

    private static void parseMaps(JsonArray arr, List<ContentItem> out) {
        if (arr == null) return;
        for (JsonElement e : arr) {
            if (e == null || !e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            String name = optString(o, "name", "");
            String id = optString(o, "id", name);
            String file = optString(o, "file", "");
            String sha = optString(o, "sha256", "");
            if (name.isEmpty() || file.isEmpty() || sha.isEmpty()) continue;
            JsonObject st = obj(o, "stats");
            ContentItem.Builder b = base(ContentItem.Kind.MAP, o, id, name, file, sha);
            b.mapStats(
                    optInt(st, "width", 0), optInt(st, "height", 0), optInt(st, "layers", 0),
                    optInt(st, "logicGates", 0), optInt(st, "approxTransistors", 0),
                    optInt(st, "arrows", 0), optInt(st, "pegs", 0), optInt(st, "powers", 0),
                    optInt(st, "texts", 0), optInt(st, "totalBlocks", 0));
            out.add(b.build());
        }
    }

    private static void parseCircuits(JsonArray arr, List<ContentItem> out) {
        if (arr == null) return;
        for (JsonElement e : arr) {
            if (e == null || !e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            String name = optString(o, "name", "");
            String id = optString(o, "id", name);
            String file = optString(o, "file", "");
            String sha = optString(o, "sha256", "");
            if (name.isEmpty() || file.isEmpty() || sha.isEmpty()) continue;
            JsonObject st = obj(o, "stats");
            ContentItem.Builder b = base(ContentItem.Kind.CIRCUIT, o, id, name, file, sha);
            b.circuitStats(
                    optInt(st, "width", 0), optInt(st, "height", 0), optInt(st, "layers", 1),
                    optInt(st, "ports", 0), optInt(st, "inputs", 0), optInt(st, "outputs", 0),
                    optString(st, "label", ""));
            out.add(b.build());
        }
    }

    private static void parseScripts(JsonArray arr, List<ContentItem> out) {
        if (arr == null) return;
        for (JsonElement e : arr) {
            if (e == null || !e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            String name = optString(o, "name", "");
            String id = optString(o, "id", name);
            String file = optString(o, "file", "");
            String sha = optString(o, "sha256", "");
            if (name.isEmpty() || file.isEmpty() || sha.isEmpty()) continue;
            JsonObject st = obj(o, "stats");
            ContentItem.Builder b = base(ContentItem.Kind.SCRIPT, o, id, name, file, sha);
            b.scriptStats(optInt(st, "lines", 0));
            out.add(b.build());
        }
    }

    private static void parsePacks(JsonArray arr, List<ContentItem> out) {
        if (arr == null) return;
        for (JsonElement e : arr) {
            if (e == null || !e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            String name = optString(o, "name", "");
            String id = optString(o, "id", name);
            String dir = optString(o, "dir", "");
            String sha = optString(o, "sha256", "");
            if (name.isEmpty() || dir.isEmpty() || sha.isEmpty()) continue;
            List<ContentItem.PackFile> files = new ArrayList<>();
            JsonArray fa = jsonArray(o, "files");
            if (fa != null) {
                for (JsonElement fe : fa) {
                    if (fe == null || !fe.isJsonObject()) continue;
                    JsonObject fo = fe.getAsJsonObject();
                    String path = optString(fo, "path", "");
                    String fsha = optString(fo, "sha256", "");
                    if (path.isEmpty() || fsha.isEmpty()) continue;
                    files.add(new ContentItem.PackFile(path, optLong(fo, "size", 0), fsha));
                }
            }
            if (files.isEmpty()) continue;
            Map<String, String> colors = new LinkedHashMap<>();
            JsonObject co = obj(o, "colors");
            if (co != null) {
                for (Map.Entry<String, JsonElement> en : co.entrySet()) {
                    try {
                        colors.put(en.getKey(), en.getValue().getAsString());
                    } catch (Exception ignored) {
                    }
                }
            }
            List<String> sprites = new ArrayList<>();
            JsonArray sa = jsonArray(o, "sprites");
            if (sa != null) {
                for (JsonElement se : sa) {
                    try {
                        sprites.add(se.getAsString());
                    } catch (Exception ignored) {
                    }
                }
            }
            ContentItem.Builder b = new ContentItem.Builder()
                    .kind(ContentItem.Kind.TEXTUREPACK)
                    .id(id).name(name)
                    .title(optString(o, "title", name))
                    .description(optString(o, "description", ""))
                    .author(optString(o, "author", "Community"))
                    .tags(strList(o, "tags"))
                    .dir(dir).preview(optString(o, "preview", ""))
                    .size(optLong(o, "size", 0)).sha256(sha)
                    .version(optInt(o, "version", 1)).updated(optString(o, "updated", ""))
                    .files(files).colors(colors).sprites(sprites);
            out.add(b.build());
        }
    }

    private static ContentItem.Builder base(ContentItem.Kind kind, JsonObject o, String id, String name, String file, String sha) {
        return new ContentItem.Builder()
                .kind(kind).id(id).name(name)
                .title(optString(o, "title", name))
                .description(optString(o, "description", ""))
                .author(optString(o, "author", "Community"))
                .tags(strList(o, "tags"))
                .file(file).preview(optString(o, "preview", ""))
                .size(optLong(o, "size", 0)).sha256(sha)
                .version(optInt(o, "version", 1)).updated(optString(o, "updated", ""));
    }

    private static List<String> strList(JsonObject o, String key) {
        List<String> out = new ArrayList<>();
        JsonArray a = jsonArray(o, key);
        if (a == null) return out;
        for (JsonElement e : a) {
            try {
                String s = e.getAsString();
                if (s != null && !s.isEmpty()) out.add(s);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static JsonObject obj(JsonObject o, String key) {
        if (o == null || !o.has(key)) return null;
        JsonElement e = o.get(key);
        return (e != null && e.isJsonObject()) ? e.getAsJsonObject() : null;
    }

    private static JsonArray jsonArray(JsonObject o, String key) {
        if (o == null || !o.has(key)) return null;
        JsonElement e = o.get(key);
        return (e != null && e.isJsonArray()) ? e.getAsJsonArray() : null;
    }

    private static String optString(JsonObject o, String key, String def) {
        if (o == null || !o.has(key)) return def;
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) return def;
        try {
            String s = e.getAsString();
            return s == null ? def : s;
        } catch (Exception ex) {
            return def;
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

    private static long optLong(JsonObject o, String key, long def) {
        if (o == null || !o.has(key)) return def;
        try {
            return o.get(key).getAsLong();
        } catch (Exception ex) {
            return def;
        }
    }
}
