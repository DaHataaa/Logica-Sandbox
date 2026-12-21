package com.app.ui;

import com.app.graphics.ColorConfig;
import com.app.graphics.SpriteManager;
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
        return makeButton(text, colors, kind, false, 13, 34);
    }

    /** Кнопка с явным размером шрифта и высотой: hover/disabled не меняют её габариты. */
    public static Button button(String text, ColorConfig colors, ButtonKind kind, double fontSize, double height) {
        return makeButton(text, colors, kind, false, fontSize, height);
    }

    /** Компактная кнопка для тулбаров (высота 28px, шрифт 12px). */
    public static Button smallButton(String text, ColorConfig colors, ButtonKind kind) {
        return makeButton(text, colors, kind, true, 12, 28);
    }

    /** Компактная кнопка с явным размером шрифта и высотой. */
    public static Button smallButton(String text, ColorConfig colors, ButtonKind kind, double fontSize, double height) {
        return makeButton(text, colors, kind, true, fontSize, height);
    }

    private static Button makeButton(String text, ColorConfig colors, ButtonKind kind, boolean compact,
                                     double fontSize, double height) {
        Button b = new Button(text);
        b.getProperties().put("uk.fontSize", fontSize);
        b.getProperties().put("uk.height", height);
        b.getProperties().put("uk.compact", compact);
        applyButton(b, colors, kind, ButtonState.NORMAL);
        b.setOnMouseEntered(e -> { if (!b.isDisabled()) applyButton(b, colors, kind, ButtonState.HOVER); });
        b.setOnMouseExited(e -> applyButton(b, colors, kind, ButtonState.NORMAL));
        b.setOnMousePressed(e -> { if (!b.isDisabled()) applyButton(b, colors, kind, ButtonState.PRESSED); });
        b.setOnMouseReleased(e -> {
            if (!b.isDisabled()) applyButton(b, colors, kind, b.isHover() ? ButtonState.HOVER : ButtonState.NORMAL);
        });
        b.disabledProperty().addListener((o, was, now) -> applyButton(b, colors, kind, ButtonState.NORMAL));
        return b;
    }

    private static String num(double v) {
        long l = Math.round(v);
        if (Math.abs(v - l) < 0.001) return String.valueOf(l);
        return String.valueOf(v);
    }

    private enum ButtonState { NORMAL, HOVER, PRESSED }

    private static void applyButton(Button b, ColorConfig colors, ButtonKind kind, ButtonState st) {
        String bg;
        String border;
        Color bgColor;
        if (kind == ButtonKind.PRIMARY) {
            border = "transparent";
            switch (st) {
                case HOVER -> bgColor = Color.web(colors.getSignalOn());
                case PRESSED -> bgColor = Color.web(colors.getPower());
                default -> bgColor = Color.web(colors.getBridge());
            }
            bg = "rgba(" + Math.round(bgColor.getRed() * 255) + "," + Math.round(bgColor.getGreen() * 255)
                    + "," + Math.round(bgColor.getBlue() * 255) + "," + bgColor.getOpacity() + ")";
        } else if (kind == ButtonKind.DANGER) {
            switch (st) {
                case HOVER -> { bgColor = Color.web(colors.getPower()); border = colors.getPower(); }
                case PRESSED -> { bgColor = Color.web(colors.getPower()); border = colors.getPower(); }
                default -> { bgColor = Color.web(colors.getBackground()); border = colors.getPower(); }
            }
            bg = "rgba(" + Math.round(bgColor.getRed() * 255) + "," + Math.round(bgColor.getGreen() * 255)
                    + "," + Math.round(bgColor.getBlue() * 255) + "," + bgColor.getOpacity() + ")";
        } else {
            switch (st) {
                case HOVER -> { bgColor = Color.web(colors.getGrid()); border = colors.getGrid(); }
                case PRESSED -> { bgColor = Color.web(colors.getPower()); border = colors.getPower(); }
                default -> { bgColor = Color.web(colors.getBackground()); border = colors.getGrid(); }
            }
            bg = "rgba(" + Math.round(bgColor.getRed() * 255) + "," + Math.round(bgColor.getGreen() * 255)
                    + "," + Math.round(bgColor.getBlue() * 255) + "," + bgColor.getOpacity() + ")";
        }
        // Текст на заливке всегда контрастный (в тёмных паках вроде Neon фон-текст не читается на bridge/power).
        Color preferred = kind == ButtonKind.SECONDARY && st == ButtonState.NORMAL
                ? Color.web(colors.getGrid()) : Color.web(colors.getBackground());
        Color fgColor = readableOn(bgColor, preferred, 4.6);
        String fg = toHex(fgColor);
        Object fsProp = b.getProperties().get("uk.fontSize");
        Object hProp = b.getProperties().get("uk.height");
        Object cProp = b.getProperties().get("uk.compact");
        double fontSize = fsProp instanceof Number ? ((Number) fsProp).doubleValue() : 13;
        double height = hProp instanceof Number ? ((Number) hProp).doubleValue() : 34;
        boolean compact = Boolean.TRUE.equals(cProp);
        String pad = compact ? "4 10 4 10" : "7 14 7 14";
        String radii = compact ? "4, 3" : "5, 4";
        b.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: " + num(fontSize) + "px; -fx-font-weight: bold;"
                + "-fx-background-color: " + border + ", " + bg + ";"
                + "-fx-background-insets: 0, 1.5;"
                + "-fx-background-radius: " + radii + ";"
                + "-fx-text-fill: " + fg + ";"
                + "-fx-padding: " + pad + ";"
                + "-fx-min-width: 0; -fx-min-height: " + num(height) + "; -fx-pref-height: " + num(height) + ";"
                + "-fx-cursor: hand;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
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

    /** Относительная яркость цвета (WCAG). */
    public static double luminance(Color c) {
        if (c == null) return 0;
        return 0.2126 * linearChannel(c.getRed()) + 0.7152 * linearChannel(c.getGreen())
                + 0.0722 * linearChannel(c.getBlue());
    }

    private static double linearChannel(double v) {
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    /** Контраст двух цветов по WCAG (от 1 до 21). */
    public static double contrast(Color a, Color b) {
        double la = luminance(a), lb = luminance(b);
        double hi = Math.max(la, lb), lo = Math.min(la, lb);
        return (hi + 0.05) / (lo + 0.05);
    }

    /**
     * Контрастный текст для заливки fill: берём цвет сетки активного текстурпака
     * и при необходимости осветляем/затемняем его до читаемого — без подстановки
     * посторонних фиксированных цветов.
     */
    public static Color contrastOn(Color fill) {
        if (fill == null) return Color.WHITE;
        Color base = Color.WHITE;
        try {
            ColorConfig cc = SpriteManager.getInstance().getColors();
            if (cc != null) {
                Color grid = Color.web(cc.getGrid());
                base = grid;
            }
        } catch (Exception ignored) {
        }
        return readableOn(fill, base, 4.6);
    }

    /** Ближайший к fg цвет, читаемый на фоне bg (контраст не ниже minContrast); меняет яркость fg, не подменяя его. */
    public static Color readableOn(Color bg, Color fg, double minContrast) {
        if (bg == null) return fg;
        if (fg == null) return contrastOn(bg);
        if (contrast(bg, fg) >= minContrast) return fg;
        Color light = fg.interpolate(Color.WHITE, 0.82);
        Color dark = fg.interpolate(Color.BLACK, 0.82);
        Color target = contrast(bg, light) >= contrast(bg, dark) ? light : dark;
        if (contrast(bg, target) < minContrast) {
            Color toWhite = fg.interpolate(Color.WHITE, 1.0);
            Color toBlack = fg.interpolate(Color.BLACK, 1.0);
            target = contrast(bg, toWhite) >= contrast(bg, toBlack) ? toWhite : toBlack;
        }
        Color best = target;
        for (int i = 1; i <= 24; i++) {
            Color m = fg.interpolate(target, i / 24.0);
            if (contrast(bg, m) >= minContrast) {
                best = m;
                break;
            }
        }
        return best;
    }

    /**
     * Палитра для интерфейса хаба: копия активного текстурпака, у которой цвет сетки (он же цвет текста)
     * достаточно контрастен фону. В тёмных паках вроде Neon текст осветляется, в остальных остаётся как есть.
     */
    public static ColorConfig uiColors() {
        ColorConfig raw = SpriteManager.getInstance().getColors();
        if (raw == null) return null;
        try {
            Color bg = Color.web(raw.getBackground());
            Color grid = Color.web(raw.getGrid());
            Color ink = readableOn(bg, grid, 4.8);
            String hex = toHex(ink);
            return hex.equalsIgnoreCase(raw.getGrid()) ? raw : raw.withGrid(hex);
        } catch (Exception ex) {
            return raw;
        }
    }

    public static Label heading(String text, ColorConfig colors) {
        Label l = label(text, Color.web(colors.getGrid()), 15, true);
        return l;
    }
}
