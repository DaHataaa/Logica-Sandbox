package com.app;

import com.app.graphics.SpriteManager;
import com.app.graphics.ColorConfig;
import javafx.scene.Scene;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

public class StyleManager {
    private static final Path CSS_PATH = Config.getDataDir().resolve("styles.css");
    private static final String STYLE_URI_KEY = "logica.styleUri";
    private static String lastCss;

    private static final String CSS_TEMPLATE =
            ".button {\n" +
                    "    -fx-background-color: %s;\n" +
                    "    -fx-text-fill: %s;\n" +
                    "    -fx-font-size: 24px;\n" +
                    "    -fx-font-weight: bold;\n" +
                    "    -fx-padding: 3 15;\n" +
                    "    -fx-background-radius: 5;\n" +
                    "    -fx-cursor: hand;\n" +
                    "    -fx-min-width: 250;\n" +
                    "    -fx-min-height: 42;\n" +
                    "    -fx-pref-height: 42;\n" +
                    "}\n" +
                    "\n" +
                    ".button:hover {\n" +
                    "    -fx-background-color: %s;\n" +
                    "    -fx-text-fill: %s;\n" +
                    "}\n" +
                    "\n" +
                    ".button:pressed {\n" +
                    "    -fx-background-color: %s;\n" +
                    "    -fx-text-fill: %s;\n" +
                    "}\n" +
                    "\n" +
                    ".map-row {\n" +
                    "    -fx-background-color: %s;\n" +
                    "    -fx-background-radius: 5;\n" +
                    "    -fx-padding: 8 15;\n" +
                    "    -fx-min-height: 50;\n" +
                    "    -fx-pref-height: 50;\n" +
                    "}\n" +
                    "\n" +
                    ".map-row .map-name {\n" +
                    "    -fx-font-size: 24px;\n" +
                    "    -fx-fill: %s;\n" +
                    "}\n" +
                    "\n" +
                    ".map-row-hover {\n" +
                    "    -fx-background-color: %s;\n" +
                    "}\n" +
                    "\n" +
                    ".empty-text {\n" +
                    "    -fx-fill: %s;\n" +
                    "    -fx-font-size: 24px;\n" +
                    "    -fx-font-style: italic;\n" +
                    "}\n" +
                    "\n" +
                    ".menu-title {\n" +
                    "    -fx-fill: %s;\n" +
                    "    -fx-font-size: 32px;\n" +
                    "    -fx-font-weight: bold;\n" +
                    "}\n" +
                    "\n" +
                    ".icon-button {\n" +
                    "    -fx-text-fill: %s;\n" +
                    "    -fx-font-size: 24px;\n" +
                    "    -fx-font-weight: bold;\n" +
                    "    -fx-padding: 5 10;\n" +
                    "    -fx-background-radius: 3;\n" +
                    "    -fx-cursor: hand;\n" +
                    "    -fx-min-width: 50;\n" +
                    "    -fx-min-height: 42;\n" +
                    "    -fx-pref-height: 42;\n" +
                    "}\n" +
                    "\n" +
                    ".icon-button:hover {\n" +
                    "    -fx-background-color: %s;\n" +
                    "    -fx-text-fill: %s;\n" +
                    "}\n" +
                    "\n" +
                    ".icon-button:pressed {\n" +
                    "    -fx-background-color: %s;\n" +
                    "    -fx-text-fill: %s;\n" +
                    "}\n" +
                    "\n" +
                    ".map-scroll-pane {\n" +
                    "    -fx-background: transparent;\n" +
                    "    -fx-background-color: transparent;\n" +
                    "    -fx-border-color: transparent;\n" +
                    "    -fx-padding: 0;\n" +
                    "}\n" +
                    "\n" +
                    ".map-scroll-pane .viewport {\n" +
                    "    -fx-background-color: transparent;\n" +
                    "}\n" +
                    "\n" +
                    ".dialog-pane {\n" +
                    "    -fx-background-color: %s;\n" +
                    "}\n" +
                    "\n" +
                    ".dialog-pane .header-panel {\n" +
                    "    -fx-background-color: %s;\n" +
                    "}\n" +
                    "\n" +
                    ".scroll-bar:vertical, .scroll-bar:horizontal {\n" +
                    "    -fx-background-color: %s;\n" +
                    "}\n" +
                    "\n" +
                    ".scroll-bar .track, .scroll-bar .track-background {\n" +
                    "    -fx-background-color: %s;\n" +
                    "    -fx-border-color: transparent;\n" +
                    "}\n" +
                    "\n" +
                    ".scroll-bar .thumb {\n" +
                    "    -fx-background-color: %s;\n" +
                    "    -fx-background-radius: 4;\n" +
                    "}\n" +
                    "\n" +
                    ".scroll-bar .increment-button, .scroll-bar .decrement-button {\n" +
                    "    -fx-background-color: transparent;\n" +
                    "    -fx-padding: 2;\n" +
                    "}\n" +
                    "\n" +
                    ".scroll-bar .increment-arrow, .scroll-bar .decrement-arrow {\n" +
                    "    -fx-shape: \" \";\n" +
                    "    -fx-padding: 0;\n" +
                    "}\n" +
                    "\n" +
                    ".corner {\n" +
                    "    -fx-background-color: %s;\n" +
                    "}\n" +
                    "\n" +
                    ".tooltip {\n" +
                    "    -fx-background-color: %s;\n" +
                    "    -fx-text-fill: %s;\n" +
                    "    -fx-font-family: 'Monospaced';\n" +
                    "    -fx-font-size: 12px;\n" +
                    "    -fx-background-radius: 5;\n" +
                    "    -fx-border-color: %s;\n" +
                    "    -fx-border-width: 1;\n" +
                    "    -fx-border-radius: 5;\n" +
                    "    -fx-padding: 5 8;\n" +
                    "}\n";

    public static String generateCSS() {
        String css = buildCss();
        lastCss = css;
        try {
            Files.createDirectories(Config.getDataDir());
            Files.write(CSS_PATH, css.getBytes(StandardCharsets.UTF_8));
            System.out.println("CSS generated successfully at: " + CSS_PATH.toAbsolutePath());
        } catch (IOException e) {
            System.err.println("Failed to write CSS file: " + e.getMessage());
        }
        return css;
    }

    /**
     * Applies the latest generated CSS to a scene directly from memory.
     * Keeps UI styles working even when data/styles.css is missing or read-only,
     * and allows live restyling after switching a texturepack.
     */
    public static void applyTo(Scene scene) {
        if (scene == null) return;
        String css = lastCss != null ? lastCss : generateCSS();
        String uri = "data:text/css;base64,"
                + Base64.getEncoder().encodeToString(css.getBytes(StandardCharsets.UTF_8));
        Object old = scene.getProperties().get(STYLE_URI_KEY);
        if (old instanceof String) {
            scene.getStylesheets().remove(old);
        }
        scene.getStylesheets().add(uri);
        scene.getProperties().put(STYLE_URI_KEY, uri);
    }

    /** Regenerates CSS (and data/styles.css) and applies it to the scene immediately. */
    public static void refresh(Scene scene) {
        generateCSS();
        applyTo(scene);
    }

    private static String buildCss() {
        try {
            ColorConfig colors = SpriteManager.getInstance().getColors();

            String buttonBgNormal = colors.getBridge();
            String buttonTextNormal = colors.getBackground();
            String buttonBgHover = colors.getSignalOn();
            String buttonTextHover = colors.getBackground();
            String buttonBgPressed = colors.getPower();
            String buttonTextPressed = colors.getBackground();

            String mapRowBgNormal = colors.getNot();
            String mapRowTextNormal = colors.getBackground();
            String mapRowBgHover = colors.getBridge();

            String emptyTextColor = colors.getGrid();
            String titleColor = colors.getGrid();

            String iconTextNormal = colors.getBackground();
            String iconBgHover = colors.getPower();
            String iconTextHover = colors.getBackground();
            String iconBgPressed = colors.getPower();
            String iconTextPressed = colors.getBackground();

            String dialogBg = colors.getBackground();
            String dialogHeader = colors.getSignalOn();

            javafx.scene.paint.Color gridC = javafx.scene.paint.Color.web(colors.getGrid());
            String scrollThumb = String.format(java.util.Locale.ROOT, "rgba(%d,%d,%d,0.42)",
                    (int) Math.round(gridC.getRed() * 255), (int) Math.round(gridC.getGreen() * 255),
                    (int) Math.round(gridC.getBlue() * 255));

            return String.format(CSS_TEMPLATE,
                    buttonBgNormal, buttonTextNormal,
                    buttonBgHover, buttonTextHover,
                    buttonBgPressed, buttonTextPressed,
                    mapRowBgNormal, mapRowTextNormal,
                    mapRowBgHover,
                    emptyTextColor, titleColor,
                    iconTextNormal, iconBgHover, iconTextHover, iconBgPressed, iconTextPressed,
                    dialogBg, dialogHeader,
                    dialogBg, dialogBg, scrollThumb, dialogBg,
                    colors.getGrid(), colors.getBackground(), colors.getSignalOn()
            );
        } catch (RuntimeException e) {
            System.err.println("Failed to build CSS: " + e.getMessage());
            return "";
        }
    }
}
