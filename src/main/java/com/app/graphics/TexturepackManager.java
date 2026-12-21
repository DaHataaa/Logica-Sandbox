package com.app.graphics;

import com.app.Config;

import java.io.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;

public class TexturepackManager {
    private static final Path TEXTUREPACKS_DIR = Config.getDataDir().resolve("texturepacks");

    private String currentTexturepack;
    private ColorConfig colors;

    public TexturepackManager() {
        loadTexturepack(Config.getInstance().getCurrentTexturepack());
    }

    public void loadTexturepack(String name) {
        // Ничего не создаём в data/texturepacks: если локального пака нет,
        // используется встроенная тема Classic (её спрайты и палитра хранятся в коде).
        String requested = name == null ? "" : name.trim();
        String chosen = requested.isEmpty() ? DefaultTheme.PACK_NAME : requested;
        Path packDir = TEXTUREPACKS_DIR.resolve(chosen);
        boolean local = Files.isDirectory(packDir) && Files.isRegularFile(packDir.resolve("colors.json"));
        if (!local) chosen = DefaultTheme.PACK_NAME;

        this.currentTexturepack = chosen;
        this.colors = ColorConfig.load(chosen);
        Config.getInstance().setCurrentTexturepack(chosen);
        System.out.println("Loaded texturepack: " + chosen + (local ? "" : " (built-in)"));
    }

    public List<String> getAvailableTexturepacks() {
        List<String> texpacks = new ArrayList<>();
        if (!Files.isDirectory(TEXTUREPACKS_DIR)) return texpacks;
        try (java.util.stream.Stream<Path> stream = Files.list(TEXTUREPACKS_DIR)) {
            stream.filter(Files::isDirectory)
                    .filter(p -> Files.isRegularFile(p.resolve("colors.json")))
                    .forEach(p -> texpacks.add(p.getFileName().toString()));
        } catch (IOException e) {
            System.err.println("Failed to list texturepacks: " + e.getMessage());
        }
        return texpacks;
    }

    public String getCurrentTexturepack() {
        return currentTexturepack;
    }

    public ColorConfig getColors() {
        return colors;
    }

    public String getSpritePath(String spriteName) {
        return TEXTUREPACKS_DIR
                .resolve(currentTexturepack)
                .resolve(spriteName + ".png")
                .toString();
    }
}
