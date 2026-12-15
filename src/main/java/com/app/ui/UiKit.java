package com.app.ui;

import com.app.graphics.ColorConfig;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;

import java.util.function.UnaryOperator;

/**
 * Небольшой набор UI-примитивов в стиле палитры Logica-Sandbox:
 * Monospaced, цвета из активного текстурпака, одинаковая типографика и отступы.
 */
public final class UiKit {

    public enum ButtonKind { PRIMARY, SECONDARY, DANGER }

    private UiKit() {
    }

    public static String fontCss(double size, boolean bold) {
        return "-fx-font-family: 'Monospaced'; -fx-font-size: " + size + "px;"
                + "-fx-font-weight: " + (bold ? "bold" : "normal") + ";";
    }

    public static Label label(String text, Color color, double size, boolean bold) {
        Label l = new Label(text);
        // -fx-text-fill в inline-стиле: обычный Label не должен перекрываться стилями из styles.css
        String fill = color.getOpacity() >= 0.999 ? toHex(color) : rgba(color, color.getOpacity());
        l.setStyle(fontCss(size, bold) + "-fx-text-fill: " + fill + ";");
        l.setTextFill(color);
        return l;
    }

    public static Label caption(String text, ColorConfig colors) {
        Label l = label(text, Color.web(colors.getGrid(), 0.62), 11, true);
        return l;
    }

    public static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    public static HBox titleBar(String title, String subtitle, ColorConfig colors) {
        Label t = label(title, Color.web(colors.getGrid()), 26, true);
        Label s = label(subtitle, Color.web(colors.getGrid(), 0.6), 12, false);
        VBox box = new VBox(2, t, s);
        HBox bar = new HBox(box, spacer());
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(18, 22, 14, 22));
        bar.setStyle("-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + colors.getGrid() + "; -fx-border-width: 0 0 2 0;");
        return bar;
    }

    public static Button button(String text, ColorConfig colors, ButtonKind kind) {
        return button(text, colors, kind, false);
    }

    /** Компактная кнопка для тулбаров (высота 28px, шрифт 12px). */
    public static Button smallButton(String text, ColorConfig colors, ButtonKind kind) {
        return button(text, colors, kind, true);
    }

    private static Button button(String text, ColorConfig colors, ButtonKind kind, boolean compact) {
        Button b = new Button(text);
        applyButton(b, colors, kind, ButtonState.NORMAL, compact);
        b.setOnMouseEntered(e -> { if (!b.isDisabled()) applyButton(b, colors, kind, ButtonState.HOVER, compact); });
        b.setOnMouseExited(e -> applyButton(b, colors, kind, ButtonState.NORMAL, compact));
        b.setOnMousePressed(e -> { if (!b.isDisabled()) applyButton(b, colors, kind, ButtonState.PRESSED, compact); });
        b.setOnMouseReleased(e -> {
            if (!b.isDisabled()) applyButton(b, colors, kind, b.isHover() ? ButtonState.HOVER : ButtonState.NORMAL, compact);
        });
        b.disabledProperty().addListener((o, was, now) -> applyButton(b, colors, kind, ButtonState.NORMAL, compact));
        return b;
    }

    private enum ButtonState { NORMAL, HOVER, PRESSED }

    private static void applyButton(Button b, ColorConfig colors, ButtonKind kind, ButtonState st, boolean compact) {
        String bg;
        String fg;
        String border;
        if (kind == ButtonKind.PRIMARY) {
            border = "transparent";
            switch (st) {
                case HOVER -> { bg = colors.getSignalOn(); fg = colors.getBackground(); }
                case PRESSED -> { bg = colors.getPower(); fg = colors.getBackground(); }
                default -> { bg = colors.getBridge(); fg = colors.getBackground(); }
            }
        } else if (kind == ButtonKind.DANGER) {
            switch (st) {
                case HOVER -> { bg = colors.getPower(); fg = colors.getBackground(); border = colors.getPower(); }
                case PRESSED -> { bg = colors.getPower(); fg = colors.getBackground(); border = colors.getPower(); }
                default -> { bg = colors.getBackground(); fg = colors.getPower(); border = colors.getPower(); }
            }
        } else {
            switch (st) {
                case HOVER -> { bg = colors.getGrid(); fg = colors.getBackground(); border = colors.getGrid(); }
                case PRESSED -> { bg = colors.getPower(); fg = colors.getBackground(); border = colors.getPower(); }
                default -> { bg = colors.getBackground(); fg = colors.getGrid(); border = colors.getGrid(); }
            }
        }
        if (compact) {
            b.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 12px; -fx-font-weight: bold;"
                    + "-fx-background-color: " + border + ", " + bg + ";"
                    + "-fx-background-insets: 0, 1.5;"
                    + "-fx-background-radius: 4, 3;"
                    + "-fx-text-fill: " + fg + ";"
                    + "-fx-padding: 4 10 4 10;"
                    + "-fx-min-width: 0; -fx-min-height: 28; -fx-pref-height: 28;"
                    + "-fx-cursor: hand;"
                    + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
        } else {
            b.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 13px; -fx-font-weight: bold;"
                    + "-fx-background-color: " + border + ", " + bg + ";"
                    + "-fx-background-insets: 0, 1.5;"
                    + "-fx-background-radius: 5, 4;"
                    + "-fx-text-fill: " + fg + ";"
                    + "-fx-padding: 7 14 7 14;"
                    + "-fx-min-width: 0; -fx-min-height: 34; -fx-pref-height: 34;"
                    + "-fx-cursor: hand;"
                    + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
        }
    }

    public static TextField field(ColorConfig colors, String initial, int maxLen) {
        TextField f = new TextField(initial == null ? "" : initial);
        styleField(f, colors, false);
        f.focusedProperty().addListener((o, was, now) -> styleField(f, colors, now));
        if (maxLen > 0) {
            UnaryOperator<TextFormatter.Change> filter = change -> {
                String nt = change.getControlNewText();
                if (nt.length() > maxLen) return null;
                return change;
            };
            f.setTextFormatter(new TextFormatter<>(filter));
        }
        return f;
    }

    public static void styleField(TextField f, ColorConfig colors, boolean focused) {
        String border = focused ? colors.getSignalOn() : colors.getGrid();
        f.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 13px; -fx-font-weight: bold;"
                + "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-text-fill: " + colors.getGrid() + ";"
                + "-fx-control-inner-background: " + colors.getBackground() + ";"
                + "-fx-highlight-fill: " + colors.getSignalOn() + ";"
                + "-fx-highlight-text-fill: " + colors.getBackground() + ";"
                + "-fx-prompt-text-fill: " + rgba(Color.web(colors.getGrid()), 0.42) + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: 2; -fx-border-radius: 4;"
                + "-fx-background-radius: 4; -fx-padding: 5 8 5 8;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
    }

    public static String cardStyle(ColorConfig colors) {
        return "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + colors.getGrid() + "; -fx-border-width: 1.5;"
                + "-fx-border-radius: 6; -fx-background-radius: 6;";
    }

    public static String softCardStyle(ColorConfig colors) {
        Color grid = Color.web(colors.getGrid());
        Color bg = Color.web(colors.getBackground());
        Color mix = grid.interpolate(bg, 0.92);
        return "-fx-background-color: " + toHex(mix) + ";"
                + "-fx-background-radius: 5;";
    }

    public static ScrollPane scroll(ColorConfig colors) {
        ScrollPane sp = new ScrollPane();
        sp.setFitToWidth(true);
        sp.setStyle("-fx-background: " + colors.getBackground() + ";"
                + "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: transparent; -fx-padding: 0;");
        return sp;
    }

    public static String toHex(Color c) {
        return String.format("#%02X%02X%02X",
                (int) Math.round(c.getRed() * 255),
                (int) Math.round(c.getGreen() * 255),
                (int) Math.round(c.getBlue() * 255));
    }

    public static String rgba(Color c, double alpha) {
        return String.format(java.util.Locale.ROOT, "rgba(%d,%d,%d,%.3f)",
                (int) Math.round(c.getRed() * 255),
                (int) Math.round(c.getGreen() * 255),
                (int) Math.round(c.getBlue() * 255),
                alpha);
    }

    public static Label heading(String text, ColorConfig colors) {
        Label l = label(text, Color.web(colors.getGrid()), 15, true);
        return l;
    }
}
