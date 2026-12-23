package com.app.ui;

import com.app.audio.AudioManager;
import com.app.graphics.ColorConfig;
import com.app.graphics.SpriteManager;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.util.function.UnaryOperator;

/** Окно редактирования подписей text-блока в едином стиле приложения. */
public class TextEditorDialog {
    public static class Result {
        public final String trueText;
        public final String falseText;

        public Result(String trueText, String falseText) {
            this.trueText = trueText;
            this.falseText = falseText;
        }
    }

    private static final int MAX_LEN = 256;

    private TextEditorDialog() {
    }

    public static Result show(Stage owner, String currentTrue, String currentFalse) {
        ColorConfig ui = UiKit.uiColors();
        final ColorConfig colors = ui != null ? ui : SpriteManager.getInstance().getColors();
        Color grid = Color.web(colors.getGrid());

        if (currentTrue == null) currentTrue = "";
        if (currentFalse == null) currentFalse = "";

        Stage dialog = new Stage();
        dialog.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) dialog.initOwner(owner);
        dialog.setTitle("Edit text block");
        dialog.setResizable(false);

        TextField trueField = createField(colors, currentTrue);
        TextField falseField = createField(colors, currentFalse);

        VBox trueBox = fieldBlock("TRUE LABEL", "Shown while the block is powered", trueField, colors);
        VBox falseBox = fieldBlock("FALSE LABEL", "Shown while the block is unpowered", falseField, colors);

        final Result[] result = {null};
        Button okBtn = UiKit.button("OK", colors, UiKit.ButtonKind.PRIMARY);
        Button cancelBtn = UiKit.button("CANCEL", colors, UiKit.ButtonKind.SECONDARY);
        Runnable commit = () -> {
            String t = trueField.getText() == null ? "" : trueField.getText();
            String f = falseField.getText() == null ? "" : falseField.getText();
            if (t.length() > MAX_LEN) t = t.substring(0, MAX_LEN);
            if (f.length() > MAX_LEN) f = f.substring(0, MAX_LEN);
            result[0] = new Result(t, f);
            dialog.close();
        };
        okBtn.setOnAction(e -> commit.run());
        cancelBtn.setOnAction(e -> {
            result[0] = null;
            dialog.close();
        });
        trueField.setOnAction(e -> commit.run());
        falseField.setOnAction(e -> commit.run());

        HBox buttonsRow = new HBox(10, UiKit.spacer(), cancelBtn, okBtn);
        buttonsRow.setAlignment(Pos.CENTER_RIGHT);

        Label title = UiKit.label("EDIT TEXT BLOCK", grid, 20, true);
        Label sub = UiKit.label("Text shown on the block when its signal is ON or OFF.",
                Color.web(colors.getGrid(), 0.72), 12, false);
        sub.setWrapText(true);
        sub.setMaxWidth(420);
        VBox texts = new VBox(3, title, sub);

        VBox content = new VBox(14, texts, trueBox, falseBox, buttonsRow);
        content.setPadding(new Insets(18, 22, 18, 22));
        Region stripe = new Region();
        stripe.setPrefHeight(4);
        stripe.setMinHeight(4);
        stripe.setStyle("-fx-background-color: " + colors.getSignalOn() + ";");
        VBox root = new VBox(stripe, content);
        root.setPrefWidth(470);
        root.setStyle("-fx-background-color: " + colors.getBackground() + ";");

        Scene scene = new Scene(root);
        scene.setOnKeyPressed(ev -> {
            if (ev.getCode() == KeyCode.ESCAPE) {
                result[0] = null;
                dialog.close();
                ev.consume();
            }
        });
        dialog.setScene(scene);
        UiKit.animateOpen(dialog, root, Color.web(colors.getBackground()));
        try { AudioManager.installButtonSound(scene); } catch (Throwable ignored) {}
        dialog.sizeToScene();
        if (owner != null) dialog.setOnShown(ev -> {
            dialog.setX(owner.getX() + Math.max(0, (owner.getWidth() - dialog.getWidth()) / 2));
            dialog.setY(owner.getY() + Math.max(0, (owner.getHeight() - dialog.getHeight()) / 2));
        });
        else dialog.centerOnScreen();
        Platform.runLater(trueField::requestFocus);

        dialog.showAndWait();
        return result[0];
    }

    private static VBox fieldBlock(String caption, String hint, TextField field, ColorConfig colors) {
        Label cap = UiKit.label(caption, Color.web(colors.getGrid(), 0.58), 10.5, true);
        Label h = UiKit.label(hint, Color.web(colors.getGrid(), 0.66), 11.5, false);
        VBox box = new VBox(4, cap, field, h);
        box.setAlignment(Pos.TOP_LEFT);
        return box;
    }

    private static TextField createField(ColorConfig colors, String initial) {
        TextField field = new TextField(initial);
        field.setPrefWidth(426);
        field.setMaxWidth(Double.MAX_VALUE);
        field.setAlignment(Pos.CENTER_LEFT);
        styleField(field, colors, false, false);
        field.focusedProperty().addListener((o, was, now) -> styleField(field, colors, now, false));
        field.hoverProperty().addListener((o, was, now) -> styleField(field, colors, field.isFocused(), now));

        UnaryOperator<TextFormatter.Change> filter = change -> {
            String newText = change.getControlNewText();
            if (newText.length() > MAX_LEN) return null;
            if (newText.indexOf('|') >= 0) return null;
            if (newText.indexOf('_') >= 0) return null;
            return change;
        };
        field.setTextFormatter(new TextFormatter<>(filter));
        return field;
    }

    private static void styleField(TextField f, ColorConfig colors, boolean focused, boolean hover) {
        Color ink = Color.web(colors.getGrid());
        String border = focused ? colors.getSignalOn() : (hover ? UiKit.rgba(ink, 0.72) : UiKit.rgba(ink, 0.45));
        f.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 14px; -fx-font-weight: bold;"
                + "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-text-fill: " + colors.getGrid() + ";"
                + "-fx-control-inner-background: " + colors.getBackground() + ";"
                + "-fx-highlight-fill: " + colors.getSignalOn() + ";"
                + "-fx-highlight-text-fill: " + colors.getBackground() + ";"
                + "-fx-prompt-text-fill: " + UiKit.rgba(ink, 0.42) + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: 2; -fx-border-radius: 5;"
                + "-fx-background-radius: 5; -fx-padding: 6 9 6 9;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
    }
}
