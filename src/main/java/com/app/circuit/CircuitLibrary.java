package com.app.circuit;

import com.app.Config;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Глобальная библиотека шаблонов схем: data/circuits/*.logiccircuit (JSON).
 */
public final class CircuitLibrary {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static long idCounter = 0;

    private CircuitLibrary() {
    }

    public static Path getDir() {
        return Config.getDataDir().resolve("circuits");
    }

    public static String newId() {
        long now = System.currentTimeMillis();
        long n = ++idCounter;
        return "c" + Long.toString(now, 36) + Long.toString(n, 36);
    }

    private static Path fileFor(String id) {
        return getDir().resolve(sanitize(id) + ".logiccircuit");
    }

    public static List<CircuitDefinition> loadAll() {
        List<CircuitDefinition> out = new ArrayList<>();
        Path dir = getDir();
        try {
            Files.createDirectories(dir);
            try (Stream<Path> stream = Files.list(dir)) {
                stream.filter(p -> p.getFileName().toString().endsWith(".logiccircuit")).forEach(p -> {
                    try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                        CircuitDefinition d = GSON.fromJson(r, CircuitDefinition.class);
                        if (d != null && d.blocks != null && d.width > 0 && d.height > 0) {
                            if (d.id == null || d.id.isEmpty()) d.id = p.getFileName().toString().replace(".logiccircuit", "");
                            if (d.ports == null) d.ports = new ArrayList<>();
                            if (d.name == null) d.name = "";
                            if (d.description == null) d.description = "";
                            if (d.label == null) d.label = "";
                            if (d.extraLayers == null) d.extraLayers = new String[0][][];
                            d.layerCount = Math.max(1, Math.min(d.getLayerCount(),
                                    Math.max(1, d.extraLayers.length + 1)));
                            d.invalidateGeometry();
                            d.normalizeBuses();
                            out.add(d);
                        }
                    } catch (Exception e) {
                        System.err.println("Failed to load circuit " + p.getFileName() + ": " + e.getMessage());
                    }
                });
            }
        } catch (IOException e) {
            System.err.println("Failed to list circuits: " + e.getMessage());
        }
        out.sort(Comparator.comparing(d -> d.name == null ? "" : d.name.toLowerCase()));
        return out;
    }

    public static CircuitDefinition findById(String id) {
        if (id == null || id.isEmpty()) return null;
        for (CircuitDefinition d : loadAll()) {
            if (id.equals(d.id)) return d;
        }
        return null;
    }

    public static boolean save(CircuitDefinition def) {
        if (def == null) return false;
        if (def.id == null || def.id.isEmpty()) def.id = newId();
        try {
            Files.createDirectories(getDir());
            try (Writer w = Files.newBufferedWriter(fileFor(def.id), StandardCharsets.UTF_8)) {
                GSON.toJson(def, w);
            }
            System.out.println("Circuit saved: " + def.name + " [" + def.id + "]");
            return true;
        } catch (IOException e) {
            System.err.println("Failed to save circuit: " + e.getMessage());
            return false;
        }
    }

    public static boolean delete(String id) {
        if (id == null || id.isEmpty()) return false;
        try {
            return Files.deleteIfExists(fileFor(id));
        } catch (IOException e) {
            System.err.println("Failed to delete circuit: " + e.getMessage());
            return false;
        }
    }

    private static String sanitize(String s) {
        return s.replaceAll("[<>:\"/\\\\|?*]", "_");
    }
}
