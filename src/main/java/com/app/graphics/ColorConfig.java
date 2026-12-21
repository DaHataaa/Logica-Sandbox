package com.app.graphics;

import com.app.Config;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.SerializedName;

import java.io.*;
import java.nio.file.*;

public class ColorConfig {
    @SerializedName("author")
    private String author = "Danila Khatuncev";

    @SerializedName("background")
    private String background = "#FFFFFF";

    @SerializedName("grid")
    private String grid = "#303030";

    @SerializedName("signal_on")
    private String signalOn = "#FFAA55";

    @SerializedName("arrow")
    private String arrow = "#000000";

    @SerializedName("getter")
    private String getter = "#000000";

    @SerializedName("bridge")
    private String bridge = "#5522FF";

    @SerializedName("peg")
    private String peg = "#55CC22";

    @SerializedName("not")
    private String not = "#BB22FF";

    @SerializedName("or")
    private String or = "#BB22FF";

    @SerializedName("and")
    private String and = "#BB22FF";

    @SerializedName("xor")
    private String xor = "#BB22FF";

    @SerializedName("power")
    private String power = "#FF2200";

    @SerializedName("text")
    private String text = "#000000";

    public static ColorConfig load(String texpackName) {
        Path path = Config.getDataDir()
                .resolve("texturepacks")
                .resolve(texpackName)
                .resolve("colors.json");

        Gson gson = new GsonBuilder().setPrettyPrinting().create();

        try {
            if (!Files.exists(path)) {
                return new ColorConfig();
            }
            try (FileReader reader = new FileReader(path.toFile())) {
                ColorConfig config = gson.fromJson(reader, ColorConfig.class);
                if (config == null) {
                    return new ColorConfig();
                }
                if (config.getAuthor() == null || config.getAuthor().isEmpty()) {
                    config.author = "Unknown";
                }
                if (config.text == null || config.text.isEmpty()) {
                    config.text = "#000000";
                }
                return config;
            }
        } catch (IOException e) {
            return new ColorConfig();
        }
    }

    public void save(String texpackName) {
        Path path = Config.getDataDir()
                .resolve("texturepacks")
                .resolve(texpackName)
                .resolve("colors.json");

        Gson gson = new GsonBuilder().setPrettyPrinting().create();

        try {
            Path parent = path.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            try (FileWriter writer = new FileWriter(path.toFile())) {
                gson.toJson(this, writer);
            }
        } catch (IOException e) {
            System.err.println("Failed to save color config: " + e.getMessage());
        }
    }

    // Getters
    public String getAuthor() { return author; }
    public String getBackground() { return background; }
    public String getGrid() { return grid; }
    public String getSignalOn() { return signalOn; }
    public String getArrow() { return arrow; }
    public String getGetter() { return getter; }
    public String getBridge() { return bridge; }
    public String getPeg() { return peg; }
    public String getNot() { return not; }
    public String getOr() { return or; }
    public String getAnd() { return and; }
    public String getXor() { return xor; }
    public String getPower() { return power; }
    public String getText() { return text; }

    /** Копия палитры с другим цветом сетки (для UI-текста, не меняя исходную палитру/редактор). */
    public ColorConfig withGrid(String gridHex) {
        ColorConfig c = new ColorConfig();
        c.author = author;
        c.background = background;
        c.grid = gridHex;
        c.signalOn = signalOn;
        c.arrow = arrow;
        c.getter = getter;
        c.bridge = bridge;
        c.peg = peg;
        c.not = not;
        c.or = or;
        c.and = and;
        c.xor = xor;
        c.power = power;
        c.text = text;
        return c;
    }

    public String getColorForBlock(String blockName) {
        switch (blockName) {
            case "arrow": return arrow;
            case "getter": return getter;
            case "bridge": return bridge;
            case "peg": return peg;
            case "not": return not;
            case "or": return or;
            case "and": return and;
            case "xor": return xor;
            case "power": return power;
            case "text": return text;
            default: return not;
        }
    }
}