package com.app.content;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Элемент каталога контента: карта, интегральная схема или текстурпак. */
public final class ContentItem {
    public enum Kind { MAP, CIRCUIT, SCRIPT, TEXTUREPACK }

    public static final class PackFile {
        public final String path;
        public final long size;
        public final String sha256;

        public PackFile(String path, long size, String sha256) {
            this.path = path == null ? "" : path;
            this.size = size;
            this.sha256 = sha256 == null ? "" : sha256;
        }
    }

    public final Kind kind;
    public final String id;
    public final String name;
    public final String title;
    public final String description;
    public final String author;
    public final List<String> tags;
    public final String file;          // для MAP/CIRCUIT: относительный путь (уже URL-encoded из index.json)
    public final String dir;           // для TEXTUREPACK: относительный путь папки
    public final String preview;       // относительный путь PNG-превью (уже URL-encoded) или ""
    public final long size;
    public final String sha256;
    public final int version;
    public final String updated;

    // stats map/circuit
    public final int width, height, layers, ports, inputs, outputs;
    public final int logicGates, approxTransistors, arrows, pegs, powers, texts, totalBlocks;
    public final String label;
    public final int lines;

    // texturepack
    public final List<PackFile> files;
    public final Map<String, String> colors;
    public final List<String> sprites;

    private ContentItem(Builder b) {
        this.kind = b.kind;
        this.id = b.id;
        this.name = b.name;
        this.title = b.title;
        this.description = b.description;
        this.author = b.author;
        this.tags = b.tags;
        this.file = b.file;
        this.dir = b.dir;
        this.preview = b.preview;
        this.size = b.size;
        this.sha256 = b.sha256;
        this.version = b.version;
        this.updated = b.updated;
        this.width = b.width;
        this.height = b.height;
        this.layers = b.layers;
        this.ports = b.ports;
        this.inputs = b.inputs;
        this.outputs = b.outputs;
        this.logicGates = b.logicGates;
        this.approxTransistors = b.approxTransistors;
        this.arrows = b.arrows;
        this.pegs = b.pegs;
        this.powers = b.powers;
        this.texts = b.texts;
        this.totalBlocks = b.totalBlocks;
        this.label = b.label;
        this.lines = b.lines;
        this.files = b.files;
        this.colors = b.colors;
        this.sprites = b.sprites;
    }

    public String displayTitle() {
        return title == null || title.trim().isEmpty() ? name : title;
    }

    public String kindLabel() {
        switch (kind) {
            case MAP: return "MAP";
            case CIRCUIT: return "CIRCUIT";
            case SCRIPT: return "SCRIPT";
            default: return "TEXTURE PACK";
        }
    }

    public String typeCode() {
        switch (kind) {
            case MAP: return "M";
            case CIRCUIT: return "C";
            case SCRIPT: return "S";
            default: return "T";
        }
    }

    public String key() {
        return kind.name() + "|" + id;
    }

    public static final class Builder {
        Kind kind;
        String id = "", name = "", title = "", description = "", author = "", file = "", dir = "", preview = "", sha256 = "", updated = "", label = "";
        List<String> tags = new ArrayList<>();
        long size;
        int version = 1;
        int width, height, layers, ports, inputs, outputs;
        int logicGates, approxTransistors, arrows, pegs, powers, texts, totalBlocks;
        int lines;
        List<PackFile> files = new ArrayList<>();
        Map<String, String> colors = new LinkedHashMap<>();
        List<String> sprites = new ArrayList<>();

        public Builder kind(Kind k) { this.kind = k; return this; }
        public Builder id(String v) { this.id = v; return this; }
        public Builder name(String v) { this.name = v; return this; }
        public Builder title(String v) { this.title = v; return this; }
        public Builder description(String v) { this.description = v; return this; }
        public Builder author(String v) { this.author = v; return this; }
        public Builder tags(List<String> v) { this.tags = v; return this; }
        public Builder file(String v) { this.file = v; return this; }
        public Builder dir(String v) { this.dir = v; return this; }
        public Builder preview(String v) { this.preview = v == null ? "" : v; return this; }
        public Builder size(long v) { this.size = v; return this; }
        public Builder sha256(String v) { this.sha256 = v; return this; }
        public Builder version(int v) { this.version = v; return this; }
        public Builder updated(String v) { this.updated = v; return this; }
        public Builder mapStats(int w, int h, int layers, int gates, int tr, int arrows, int pegs, int powers, int texts, int total) {
            this.width = w; this.height = h; this.layers = layers; this.logicGates = gates;
            this.approxTransistors = tr; this.arrows = arrows; this.pegs = pegs;
            this.powers = powers; this.texts = texts; this.totalBlocks = total; return this;
        }
        public Builder circuitStats(int w, int h, int layers, int ports, int in, int out, String label) {
            this.width = w; this.height = h; this.layers = layers; this.ports = ports;
            this.inputs = in; this.outputs = out; this.label = label == null ? "" : label; return this;
        }
        public Builder scriptStats(int lines) {
            this.lines = lines; return this;
        }
        public Builder files(List<PackFile> v) { this.files = v; return this; }
        public Builder colors(Map<String, String> v) { this.colors = v; return this; }
        public Builder sprites(List<String> v) { this.sprites = v; return this; }
        public ContentItem build() { return new ContentItem(this); }
    }
}
