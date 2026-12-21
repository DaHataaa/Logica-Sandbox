package com.app;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.SerializedName;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class Config {
    private static Config instance;

    private static Path baseDir;
    private static Path dataDir;

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    @SerializedName("window_width")
    private int windowWidth = 1600;

    @SerializedName("window_height")
    private int windowHeight = 900;

    @SerializedName("fullscreen")
    private boolean fullscreen = false;

    @SerializedName("simulation_speed")
    private int simulationSpeed = 60;

    @SerializedName("available_speeds")
    private int[] availableSpeeds = {0, 1, 2, 4, 8, 15, 30, 60, 120, 240, 480};

    @SerializedName("undo_depth")
    private int undoDepth = 50;

    @SerializedName("cell_size_min")
    private int cellSizeMin = 4;

    @SerializedName("cell_size_max")
    private int cellSizeMax = 128;

    @SerializedName("default_cell_size")
    private int defaultCellSize = 32;

    @SerializedName("script_run_delay")
    private int scriptRunDelay = 2;

    @SerializedName("world_size")
    private int worldSize = 256;

    @SerializedName("layers")
    private int layers = 5;

    @SerializedName("current_texturepack")
    private String currentTexturepack = "Classic";

    @SerializedName("master_volume")
    private int masterVolume = 100;

    @SerializedName("ui_click_volume")
    private int uiClickVolume = 100;

    @SerializedName("editor_volume")
    private int editorVolume = 100;

    @SerializedName("debug_overlay")
    private boolean debugOverlay = false;

    @SerializedName("debug_sample_every")
    private int debugSampleEvery = 10;

    @SerializedName("debug_avg_window")
    private int debugAvgWindow = 100;

    @SerializedName("circuit_preview_min_px")
    private int circuitPreviewMinPx = 384;

    @SerializedName("auto_check_updates")
    private boolean autoCheckUpdates = true;


    private Config() {}

    public static synchronized Config getInstance() {
        if (instance == null) {
            instance = new Config();
            instance.load();
        }
        return instance;
    }

    public static Path getBaseDir() {
        if (baseDir == null) {
            baseDir = resolveBaseDir();
        }
        return baseDir;
    }

    public static Path getDataDir() {
        if (dataDir == null) {
            dataDir = getBaseDir().resolve("data");
        }
        return dataDir;
    }

    private static Path resolveBaseDir() {
        try {
            Path loc = Paths.get(Config.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());

            Path start = Files.isRegularFile(loc) ? loc.getParent() : loc;
            if (start == null) return Paths.get(".").toAbsolutePath().normalize();

            // 1. Project root (Maven/Gradle with data/) always wins over build output folders.
            // Prevents stale target/data from shadowing the real project data when launched from
            // IntelliJ (target/classes) or from a jar located in target/.
            Path p = start;
            while (p != null) {
                boolean projectFile = Files.exists(p.resolve("pom.xml"))
                        || Files.exists(p.resolve("build.gradle"));
                if (projectFile && Files.exists(p.resolve("data"))) {
                    return p;
                }
                p = p.getParent();
            }

            // 2. Packaged app: nearest folder with data/ next to the jar or classes.
            p = start;
            while (p != null) {
                if (Files.exists(p.resolve("data"))) {
                    return p;
                }
                p = p.getParent();
            }

            // 3. Fallback: folder containing the jar/classes, or current directory.
            if (Files.isRegularFile(loc)) {
                return start;
            }
            return start;
        } catch (Exception e) {
            System.err.println("Failed to resolve base dir: " + e.getMessage());
            return Paths.get(".").toAbsolutePath().normalize();
        }
    }

    public void load() {
        File file = getDataDir().resolve("config.json").toFile();
        if (file.exists()) {
            try (FileReader reader = new FileReader(file, StandardCharsets.UTF_8)) {
                Config loaded = GSON.fromJson(reader, Config.class);
                if (loaded != null) {
                    this.windowWidth = loaded.windowWidth;
                    this.windowHeight = loaded.windowHeight;
                    this.fullscreen = loaded.fullscreen;
                    this.simulationSpeed = loaded.simulationSpeed;
                    if (loaded.availableSpeeds != null && loaded.availableSpeeds.length > 0) {
                        this.availableSpeeds = loaded.availableSpeeds;
                    }
                    this.undoDepth = Math.max(1, loaded.undoDepth);
                    this.cellSizeMin = loaded.cellSizeMin;
                    this.cellSizeMax = loaded.cellSizeMax;
                    this.defaultCellSize = loaded.defaultCellSize;
                    this.scriptRunDelay = (loaded.scriptRunDelay < 0) ? 0 : loaded.scriptRunDelay;
                    this.worldSize = loaded.worldSize;
                    this.layers = Math.max(1, loaded.layers);
                    this.currentTexturepack = (loaded.currentTexturepack == null || loaded.currentTexturepack.isEmpty())
                            ? "Classic" : loaded.currentTexturepack;

                    this.masterVolume = loaded.masterVolume;
                    this.uiClickVolume = loaded.uiClickVolume;
                    this.editorVolume = (loaded.editorVolume <= 0) ? 100 : loaded.editorVolume;

                    this.debugOverlay = loaded.debugOverlay;
                    this.debugSampleEvery = (loaded.debugSampleEvery < 1) ? 10 : loaded.debugSampleEvery;
                    this.debugAvgWindow   = (loaded.debugAvgWindow   < 1) ? 100 : loaded.debugAvgWindow;

                    this.circuitPreviewMinPx = (loaded.circuitPreviewMinPx < 64) ? 384 : loaded.circuitPreviewMinPx;
                    this.autoCheckUpdates = loaded.autoCheckUpdates;
                }
            } catch (IOException e) {
                System.err.println("Failed to load config, using defaults: " + e.getMessage());
                save();
            }
        } else {
            save();
        }
    }

    public void save() {
        try {
            File file = getDataDir().resolve("config.json").toFile();
            file.getParentFile().mkdirs();
            try (FileWriter writer = new FileWriter(file, StandardCharsets.UTF_8)) {
                GSON.toJson(this, writer);
            }
        } catch (IOException e) {
            System.err.println("Failed to save config: " + e.getMessage());
        }
    }

    public int getWindowWidth() { return windowWidth; }
    public int getWindowHeight() { return windowHeight; }
    public boolean isFullscreen() { return fullscreen; }
    public int getSimulationSpeed() { return simulationSpeed; }
    public int[] getAvailableSpeeds() { return availableSpeeds; }
    public int getUndoDepth() { return undoDepth; }
    public int getCellSizeMin() { return cellSizeMin; }
    public int getCellSizeMax() { return cellSizeMax; }
    public int getDefaultCellSize() { return defaultCellSize; }
    public int getScriptRunDelay() { return scriptRunDelay; }
    public int getWorldSize() { return worldSize; }
    public int getLayers() { return layers; }
    public String getCurrentTexturepack() { return currentTexturepack; }

    public int getMasterVolume() { return masterVolume; }
    public int getUiClickVolume() { return uiClickVolume; }
    public int getEditorVolume() { return editorVolume; }

    public boolean isDebugOverlay() { return debugOverlay; }
    public int getDebugSampleEvery() { return debugSampleEvery; }
    public int getDebugAvgWindow() { return debugAvgWindow; }

    public int getCircuitPreviewMinPx() { return circuitPreviewMinPx; }

    public boolean isAutoCheckUpdates() { return autoCheckUpdates; }
    public void setAutoCheckUpdates(boolean v) { this.autoCheckUpdates = v; }

    public void setCircuitPreviewMinPx(int v) {
        if (v < 64) v = 64;
        this.circuitPreviewMinPx = v;
    }

    public void setCurrentTexturepack(String currentTexturepack) { this.currentTexturepack = currentTexturepack; }
    public void setSimulationSpeed(int simulationSpeed) { this.simulationSpeed = simulationSpeed; }
    public void setWindowWidth(int windowWidth) { this.windowWidth = windowWidth; }
    public void setWindowHeight(int windowHeight) { this.windowHeight = windowHeight; }
    public void setFullscreen(boolean fullscreen) { this.fullscreen = fullscreen; }

    public void setUndoDepth(int undoDepth) { this.undoDepth = undoDepth; }
    public void setCellSizeMin(int cellSizeMin) { this.cellSizeMin = cellSizeMin; }
    public void setCellSizeMax(int cellSizeMax) { this.cellSizeMax = cellSizeMax; }
    public void setLayers(int layers) { this.layers = layers; }

    public void setScriptRunDelay(int v) {
        if (v < 0) v = 0;
        if (v > 3600) v = 3600;
        this.scriptRunDelay = v;
    }

    public void setMasterVolume(int masterVolume) { this.masterVolume = masterVolume; }
    public void setUiClickVolume(int uiClickVolume) { this.uiClickVolume = uiClickVolume; }
    public void setEditorVolume(int editorVolume) { this.editorVolume = editorVolume; }

    public void setDebugOverlay(boolean debugOverlay) { this.debugOverlay = debugOverlay; }
    public void setDebugSampleEvery(int v) { if (v < 1) v = 1; this.debugSampleEvery = v; }
    public void setDebugAvgWindow(int v)   { if (v < 1) v = 1; this.debugAvgWindow = v; }
}