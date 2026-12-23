package com.app.ui;

import com.app.Config;
import com.app.audio.AudioManager;
import com.app.graphics.ColorConfig;
import com.app.graphics.SpriteManager;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Единое окно справки в стиле приложения (без системного Alert). */
public class HelpDialog {
    private HelpDialog() {
    }

    public static void show() {
        ColorConfig ui = UiKit.uiColors();
        final ColorConfig colors = ui != null ? ui : SpriteManager.getInstance().getColors();
        Color grid = Color.web(colors.getGrid());

        Stage dlg = new Stage();
        dlg.setTitle("Help - Logica-Sandbox");
        dlg.initModality(Modality.APPLICATION_MODAL);
        final Window owner = findShowingOwner();
        if (owner != null) dlg.initOwner(owner);
        dlg.setResizable(true);
        dlg.setMinWidth(560);
        dlg.setMinHeight(420);

        Label t = UiKit.label("HELP", grid, 24, true);
        Label s = UiKit.label("Game manual - controls, blocks and tips", Color.web(colors.getGrid(), 0.72), 12, false);
        VBox titles = new VBox(2, t, s);
        Button close = UiKit.button("CLOSE", colors, UiKit.ButtonKind.PRIMARY);
        close.setOnAction(e -> dlg.close());
        HBox header = new HBox(14, titles, UiKit.spacer(), close);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(16, 20, 13, 20));
        header.setStyle("-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + UiKit.rgba(grid, 0.22) + "; -fx-border-width: 0 0 1.5 0;");

        TextArea textArea = new TextArea();
        textArea.setEditable(false);
        textArea.setWrapText(true);
        textArea.setFocusTraversable(false);
        textArea.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 14px;"
                + "-fx-control-inner-background: " + colors.getBackground() + ";"
                + "-fx-text-fill: " + colors.getGrid() + ";"
                + "-fx-highlight-fill: " + colors.getSignalOn() + ";"
                + "-fx-highlight-text-fill: " + colors.getBackground() + ";"
                + "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: transparent; -fx-padding: 4;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");

        try {
            Path helpPath = Config.getDataDir().resolve("help_text.txt");
            if (Files.exists(helpPath)) {
                textArea.setText(new String(Files.readAllBytes(helpPath), StandardCharsets.UTF_8));
            } else {
                textArea.setText("File: " + helpPath + "\n\n"
                        + "Please create this file with:\n"
                        + "  - Keyboard controls\n"
                        + "  - Game rules\n"
                        + "  - Tips and tricks");
            }
        } catch (IOException e) {
            textArea.setText("Error: " + e.getMessage());
            System.err.println("Failed to read help file: " + e.getMessage());
        }

        ScrollPane scroll = UiKit.scroll(colors);
        scroll.setContent(textArea);
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        VBox content = new VBox(scroll);
        content.setPadding(new Insets(12, 14, 14, 14));
        VBox.setVgrow(content, Priority.ALWAYS);
        content.setStyle("-fx-background-color: " + colors.getBackground() + ";");

        VBox rootBox = new VBox(header, content);
        VBox.setVgrow(content, Priority.ALWAYS);
        rootBox.setStyle("-fx-background-color: " + colors.getBackground() + ";");

        Scene scene = new Scene(rootBox, 840, 720);
        scene.setOnKeyPressed(ev -> {
            if (ev.getCode() == KeyCode.ESCAPE) {
                dlg.close();
                ev.consume();
            }
        });
        dlg.setScene(scene);
        UiKit.animateOpen(dlg, rootBox, Color.web(colors.getBackground()));
        try { AudioManager.installButtonSound(scene); } catch (Throwable ignored) {}
        if (owner != null) {
            dlg.setOnShown(ev -> {
                dlg.setX(owner.getX() + Math.max(0, (owner.getWidth() - dlg.getWidth()) / 2));
                dlg.setY(owner.getY() + Math.max(0, (owner.getHeight() - dlg.getHeight()) / 2));
            });
        } else {
            dlg.centerOnScreen();
        }
        Platform.runLater(close::requestFocus);
        dlg.showAndWait();
    }

    private static Window findShowingOwner() {
        for (Window w : Window.getWindows()) {
            if (w instanceof Stage && w.isShowing()) return w;
        }
        return null;
    }
}
