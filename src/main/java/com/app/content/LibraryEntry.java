package com.app.content;

import com.app.circuit.CircuitDefinition;
import com.app.core.MapManager;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Единая запись библиотеки: либо элемент каталога (доступен онлайн / установлен / есть обновление),
 * либо локальный файл/папка из data/, либо и то и другое вместе.
 */
public final class LibraryEntry {
    public enum Status {
        UPDATE, INSTALLED, INSTALLED_MODIFIED, LOCAL, AVAILABLE;

        public boolean isLocal() {
            return this != AVAILABLE;
        }

        public int sortGroup() {
            if (this == UPDATE) return 0;
            if (this == AVAILABLE) return 2;
            return 1;
        }
    }

    public final ContentItem item;          // элемент каталога или null для чисто локального контента
    public final ContentItem.Kind kind;
    public final String key;                // стабильный ключ выбора: item.key() или LOCAL|KIND|localFile
    public final String title;
    public final String name;
    public final String description;
    public final String author;
    public final List<String> tags;
    public final Status status;
    public final boolean localModified;     // локальный файл отличается от установленной версии из каталога
    /** Встроенная тема Classic: есть в библиотеке всегда, но не занимает файлов в data/texturepacks. */
    public final boolean builtIn;

    public final Path localPath;            // файл (карта/схема) или папка (текстурпак), либо null
    public final String localFile;          // имя файла или папки, либо ""
    public final long size;
    public final int version;
    public final String updated;

    public final MapManager.MapStats mapStats;
    public final CircuitDefinition circuit;
    public final Map<String, String> packColors;
    public final List<String> packSprites;

    public LibraryEntry(ContentItem item,
                        ContentItem.Kind kind,
                        String key,
                        String title,
                        String name,
                        String description,
                        String author,
                        List<String> tags,
                        Status status,
                        boolean localModified,
                        Path localPath,
                        String localFile,
                        long size,
                        int version,
                        String updated,
                        MapManager.MapStats mapStats,
                        CircuitDefinition circuit,
                        Map<String, String> packColors,
                        List<String> packSprites) {
        this(item, kind, key, title, name, description, author, tags, status, localModified,
                localPath, localFile, size, version, updated, mapStats, circuit, packColors, packSprites, false);
    }

    public LibraryEntry(ContentItem item,
                        ContentItem.Kind kind,
                        String key,
                        String title,
                        String name,
                        String description,
                        String author,
                        List<String> tags,
                        Status status,
                        boolean localModified,
                        Path localPath,
                        String localFile,
                        long size,
                        int version,
                        String updated,
                        MapManager.MapStats mapStats,
                        CircuitDefinition circuit,
                        Map<String, String> packColors,
                        List<String> packSprites,
                        boolean builtIn) {
        this.builtIn = builtIn;
        this.item = item;
        this.kind = kind;
        this.key = key;
        this.title = safe(title);
        this.name = safe(name);
        this.description = safe(description);
        this.author = safe(author);
        this.tags = tags == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(tags));
        this.status = status == null ? Status.LOCAL : status;
        this.localModified = localModified;
        this.localPath = localPath;
        this.localFile = safe(localFile);
        this.size = size;
        this.version = version;
        this.updated = safe(updated);
        this.mapStats = mapStats;
        this.circuit = circuit;
        this.packColors = packColors == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(packColors));
        this.packSprites = packSprites == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(packSprites));
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    public String displayTitle() {
        return title.isEmpty() ? name : title;
    }

    public String kindLabel() {
        switch (kind) {
            case MAP: return "MAP";
            case CIRCUIT: return "CIRCUIT";
            case SCRIPT: return "SCRIPT";
            default: return "TEXTURE PACK";
        }
    }

    public boolean isLocal() {
        return status.isLocal() && localPath != null;
    }

    public boolean isAvailableOnly() {
        return status == Status.AVAILABLE;
    }

    public boolean isActiveTexturepack(String currentPack) {
        return kind == ContentItem.Kind.TEXTUREPACK && currentPack != null
                && localFile.equalsIgnoreCase(currentPack);
    }

    public String localStem() {
        String f = localFile;
        if (kind != ContentItem.Kind.TEXTUREPACK) {
            int dot = f.lastIndexOf('.');
            if (dot > 0) return f.substring(0, dot);
        }
        return f;
    }

    public String searchHaystack() {
        StringBuilder sb = new StringBuilder();
        sb.append(displayTitle()).append(' ').append(name).append(' ').append(description).append(' ')
                .append(author).append(' ').append(kindLabel()).append(' ').append(localFile);
        for (String t : tags) sb.append(' ').append(t);
        if (circuit != null && circuit.id != null) sb.append(' ').append(circuit.id);
        return sb.toString().toLowerCase(Locale.ROOT);
    }
}
