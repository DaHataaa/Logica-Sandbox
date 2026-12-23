package com.app.ui;

import com.app.AppVersion;
import com.app.Config;
import com.app.graphics.ColorConfig;
import com.app.graphics.SpriteManager;
import com.app.update.UpdateInfo;
import com.app.update.UpdateInstaller;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import java.awt.Desktop;
import java.net.URI;

/**
 * Небольшое окно с описанием обновления и выбором пользователя:
 * обновить сейчас, открыть страницу релиза или отложить.
 */
public final class UpdateDialog {
    private UpdateDialog() {
    }

    public static void show(Window owner, UpdateInfo info) {
        if (info == null) return;
        ColorConfig uiColors = UiKit.uiColors();
        final ColorConfig colors = uiColors != null ? uiColors : SpriteManager.getInstance().getColors();
        Color bg = Color.web(colors.getBackground());
        Color grid = Color.web(colors.getGrid());
        Color power = Color.web(colors.getPower());

        UpdateInstaller.Target target = UpdateInstaller.detect();
        String blockReason = UpdateInstaller.installBlockReason(info, target);
        final boolean canSelfInstall = blockReason == null;

        Stage stage = new Stage();
        stage.setTitle("Update - Logica-Sandbox");
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) stage.initOwner(owner);
        stage.setResizable(false);

        Label title = UiKit.label("UPDATE AVAILABLE", grid, 22, true);
        String subText = "Logica-Sandbox " + info.version + "   \u00B7   you have " + AppVersion.current();
        Label subtitle = UiKit.label(subText, Color.web(colors.getGrid(), 0.72), 12.5, true);

        String notesText = info.notes == null ? "" : info.notes.trim();
        if (notesText.isEmpty()) notesText = "No release notes.";
        TextArea notes = new TextArea(notesText);
        notes.setEditable(false);
        notes.setWrapText(true);
        notes.setPrefWidth(560);
        notes.setMinWidth(560);
        notes.setMaxWidth(560);
        notes.setPrefHeight(190);
        notes.setMinHeight(110);
        notes.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 13px;"
                + "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-text-fill: " + colors.getGrid() + ";"
                + "-fx-control-inner-background: " + colors.getBackground() + ";"
                + "-fx-highlight-fill: " + colors.getSignalOn() + ";"
                + "-fx-highlight-text-fill: " + colors.getBackground() + ";"
                + "-fx-border-color: " + UiKit.rgba(grid, 0.28) + "; -fx-border-width: 1.5; -fx-border-radius: 6;"
                + "-fx-background-radius: 6; -fx-padding: 4;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
        notes.setFocusTraversable(false);

        String pkgText = "Package: " + (info.assetName == null || info.assetName.isEmpty() ? "none" : info.assetName);
        if (info.assetSize > 0) pkgText += "  \u00B7  " + UpdateInstaller.formatSize(info.assetSize);
        Label pkgLabel = UiKit.label(pkgText, Color.web(colors.getGrid(), 0.68), 11, true);

        String noteText = canSelfInstall
                ? "Your maps, circuits, scripts and settings are kept. The app will restart after updating."
                : blockReason;
        Label noteLabel = UiKit.label(noteText, Color.web(colors.getGrid(), 0.72), 11.5, false);
        noteLabel.setWrapText(true);
        noteLabel.setMaxWidth(560);
        noteLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);

        ProgressBar progress = new ProgressBar(0);
        progress.setPrefWidth(560);
        progress.setMaxWidth(560);
        progress.setStyle("-fx-accent: " + colors.getSignalOn() + ";");
        progress.setVisible(false);
        progress.setManaged(false);

        Label status = UiKit.label("", Color.web(colors.getGrid(), 0.7), 11.5, true);
        status.setWrapText(true);
        status.setMaxWidth(560);
        status.setVisible(false);
        status.setManaged(false);
        status.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);

        Button laterBtn = UiKit.button("LATER", colors, UiKit.ButtonKind.SECONDARY);
        Button actionBtn = UiKit.button(canSelfInstall ? "UPDATE" : "OPEN RELEASE PAGE", colors, UiKit.ButtonKind.PRIMARY);
        HBox buttons = new HBox(10, UiKit.spacer(), laterBtn, actionBtn);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        final boolean[] busy = {false};
        Runnable closeIfIdle = () -> {
            if (!busy[0]) stage.close();
        };
        laterBtn.setOnAction(e -> closeIfIdle.run());

        actionBtn.setOnAction(e -> {
            if (busy[0]) return;
            if (!canSelfInstall) {
                if (!openInBrowser(info.releaseUrl)) {
                    status.setVisible(true);
                    status.setManaged(true);
                    status.setTextFill(Color.web(colors.getGrid(), 0.7));
                    status.setText("Open in browser: " + info.releaseUrl);
                }
                return;
            }
            busy[0] = true;
            laterBtn.setDisable(true);
            actionBtn.setDisable(true);
            progress.setVisible(true);
            progress.setManaged(true);
            status.setVisible(true);
            status.setManaged(true);
            status.setTextFill(Color.web(colors.getGrid(), 0.7));
            status.setText("Preparing update...");
            progress.setProgress(0);

            Thread t = new Thread(() -> {
                try {
                    UpdateInstaller.install(info, (frac, msg) -> Platform.runLater(() -> {
                        progress.setProgress(frac);
                        if (msg != null && !msg.isEmpty()) status.setText(msg);
                    }));
                    Config.getInstance().save();
                    Platform.runLater(() -> {
                        status.setText("Restarting into " + info.version + "...");
                        progress.setProgress(1.0);
                        PauseTransition pause = new PauseTransition(Duration.millis(350));
                        pause.setOnFinished(ev -> {
                            Platform.exit();
                            System.exit(0);
                        });
                        pause.play();
                    });
                } catch (Throwable ex) {
                    Platform.runLater(() -> {
                        busy[0] = false;
                        busyReset(progress, actionBtn, laterBtn);
                        status.setTextFill(power);
                        String msg = ex.getMessage();
                        if (msg == null || msg.trim().isEmpty()) msg = ex.getClass().getSimpleName();
                        status.setText("Update failed: " + msg);
                    });
                }
            }, "logica-update-install");
            t.setDaemon(true);
            t.start();
        });

        javafx.scene.layout.Region stripe = new javafx.scene.layout.Region();
        stripe.setPrefHeight(4);
        stripe.setMinHeight(4);
        stripe.setStyle("-fx-background-color: " + colors.getSignalOn() + ";");
        VBox body = new VBox(10, title, subtitle, notes, pkgLabel, noteLabel, progress, status, buttons);
        body.setPadding(new Insets(16, 22, 18, 22));
        body.setStyle("-fx-background-color: " + colors.getBackground() + ";");
        VBox root = new VBox(stripe, body);
        root.setStyle("-fx-background-color: " + colors.getBackground() + ";");
        root.setPrefWidth(604);

        Scene scene = new Scene(root);
        scene.setOnKeyPressed(ev -> {
            if (ev.getCode() == KeyCode.ESCAPE) {
                closeIfIdle.run();
                ev.consume();
            }
        });
        stage.setScene(scene);
        UiKit.animateOpen(stage, root, bg);
        stage.setOnCloseRequest(ev -> {
            if (busy[0]) ev.consume();
        });
        stage.sizeToScene();
        stage.centerOnScreen();
        stage.show();
    }

    private static void busyReset(ProgressBar progress, Button actionBtn, Button laterBtn) {
        progress.setVisible(false);
        progress.setManaged(false);
        actionBtn.setDisable(false);
        laterBtn.setDisable(false);
    }

    private static boolean openInBrowser(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            if (!Desktop.isDesktopSupported()) return false;
            Desktop d = Desktop.getDesktop();
            if (!d.isSupported(Desktop.Action.BROWSE)) return false;
            d.browse(URI.create(url));
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
