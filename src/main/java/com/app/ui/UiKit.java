package com.app.ui;

import com.app.audio.AudioManager;
import com.app.graphics.ColorConfig;
import com.app.graphics.SpriteManager;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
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
import javafx.stage.Window;
import javafx.util.Duration;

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

    /**
     * Минималистичное появление окна/попапа: лёгкий подъём на несколько пикселей и плавное
     * проявление содержимого. Вызывать после setScene и до show()/showAndWait().
     * Не перезаписывает существующий onShown окна.
     */
    public static void animateOpen(Window w, Node content, Color sceneFill) {
        animateOpen(w, content, sceneFill, 140, 6);
    }

    @SuppressWarnings("unchecked")
    public static void animateOpen(Window w, Node content, Color sceneFill, double durationMs, double slidePx) {
        if (w == null || content == null) return;
        if (content.getScene() != null && sceneFill != null) content.getScene().setFill(sceneFill);
        content.setOpacity(0);
        content.setTranslateY(slidePx);
        final ChangeListener<Boolean>[] holder = new ChangeListener[1];
        holder[0] = (obs, was, now) -> {
            if (!now) return;
            w.showingProperty().removeListener(holder[0]);
            playFadeIn(content, durationMs, slidePx);
        };
        if (w.isShowing()) {
            holder[0].changed(w.showingProperty(), false, true);
        } else {
            w.showingProperty().addListener(holder[0]);
        }
    }

    /** Плавное проявление панели/режима внутри окна (fade + лёгкий подъём). */
    public static void fadeIn(Node node, double durationMs, double slidePx) {
        if (node == null) return;
        node.setOpacity(0);
        node.setTranslateY(slidePx);
        playFadeIn(node, durationMs, slidePx);
    }

    private static void playFadeIn(Node content, double durationMs, double slidePx) {
        Object oldProp = content.getProperties().get("uk.fadeTimeline");
        if (oldProp instanceof Timeline) ((Timeline) oldProp).stop();
        content.getProperties().remove("uk.fadeTimeline");
        DoubleProperty p = new SimpleDoubleProperty(0);
        p.addListener((o, a, v) -> {
            double t = v.doubleValue();
            content.setOpacity(t);
            content.setTranslateY(slidePx * (1.0 - t));
        });
        Timeline tl = new Timeline(new KeyFrame(Duration.millis(durationMs),
                new KeyValue(p, 1.0, Interpolator.EASE_OUT)));
        tl.setOnFinished(e -> {
            content.getProperties().remove("uk.fadeTimeline");
            content.setOpacity(1);
            content.setTranslateY(0);
        });
        content.getProperties().put("uk.fadeTimeline", tl);
        tl.play();
    }

    public static HBox titleBar(String title, String subtitle, ColorConfig colors) {
        Label t = label(title, Color.web(colors.getGrid()), 26, true);
        Label s = label(subtitle, Color.web(colors.getGrid(), 0.6), 12, false);
        VBox box = new VBox(2, t, s);
        HBox bar = new HBox(box, spacer());
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(16, 22, 13, 22));
        bar.setStyle("-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + rgba(Color.web(colors.getGrid()), 0.22) + "; -fx-border-width: 0 0 1.5 0;");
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
        applyButton(b, colors, kind, ButtonState.NORMAL, false);
        b.setOnMouseEntered(e -> { if (!b.isDisabled()) applyButton(b, colors, kind, ButtonState.HOVER, true); });
        b.setOnMouseExited(e -> {
            applyButton(b, colors, kind, ButtonState.NORMAL, !b.isDisabled());
            animateButtonScale(b, 1.0, 100);
        });
        b.setOnMousePressed(e -> {
            if (!b.isDisabled()) {
                applyButton(b, colors, kind, ButtonState.PRESSED, true);
                animateButtonScale(b, 0.965, 70);
            }
        });
        b.setOnMouseReleased(e -> {
            applyButton(b, colors, kind, !b.isDisabled() && b.isHover() ? ButtonState.HOVER : ButtonState.NORMAL,
                    !b.isDisabled());
            animateButtonScale(b, 1.0, 110);
        });
        b.disabledProperty().addListener((o, was, now) -> {
            applyButton(b, colors, kind, ButtonState.NORMAL, false);
            if (now) resetButtonScale(b);
        });
        return b;
    }

    /** Минималистичное нажатие: лёгкое сжатие кнопки (визуально, layout не меняется). */
    private static void animateButtonScale(Button b, double target, double durationMs) {
        Object tlProp = b.getProperties().get("uk.scaleTimeline");
        if (tlProp instanceof Timeline) ((Timeline) tlProp).stop();
        b.getProperties().remove("uk.scaleTimeline");
        if (Math.abs(b.getScaleX() - target) < 0.0005 && Math.abs(b.getScaleY() - target) < 0.0005) return;
        Timeline tl = new Timeline(new KeyFrame(Duration.millis(durationMs),
                new KeyValue(b.scaleXProperty(), target, Interpolator.EASE_OUT),
                new KeyValue(b.scaleYProperty(), target, Interpolator.EASE_OUT)));
        tl.setOnFinished(e -> b.getProperties().remove("uk.scaleTimeline"));
        b.getProperties().put("uk.scaleTimeline", tl);
        tl.play();
    }

    private static void resetButtonScale(Button b) {
        Object tlProp = b.getProperties().get("uk.scaleTimeline");
        if (tlProp instanceof Timeline) ((Timeline) tlProp).stop();
        b.getProperties().remove("uk.scaleTimeline");
        b.setScaleX(1.0);
        b.setScaleY(1.0);
    }

    private static String num(double v) {
        long l = Math.round(v);
        if (Math.abs(v - l) < 0.001) return String.valueOf(l);
        return String.valueOf(v);
    }

    private enum ButtonState { NORMAL, HOVER, PRESSED }

    /** Готовая палитра одного состояния кнопки: фон, контрастный текст, цвет и прозрачность рамки. */
    private static final class ButtonLook {
        final Color bg;
        final Color fg;
        final Color border;
        final double borderAlpha;

        ButtonLook(Color bg, Color fg, Color border, double borderAlpha) {
            this.bg = bg;
            this.fg = fg;
            this.border = border;
            this.borderAlpha = borderAlpha;
        }

        static ButtonLook lerp(ButtonLook a, ButtonLook b, double t) {
            return new ButtonLook(
                    a.bg.interpolate(b.bg, t),
                    a.fg.interpolate(b.fg, t),
                    a.border.interpolate(b.border, t),
                    a.borderAlpha + (b.borderAlpha - a.borderAlpha) * t);
        }

        boolean sameAs(ButtonLook o) {
            return sameColor(bg, o.bg) && sameColor(fg, o.fg) && sameColor(border, o.border)
                    && Math.abs(borderAlpha - o.borderAlpha) < 0.002;
        }

        private static boolean sameColor(Color a, Color b) {
            return Math.abs(a.getRed() - b.getRed()) < 0.002 && Math.abs(a.getGreen() - b.getGreen()) < 0.002
                    && Math.abs(a.getBlue() - b.getBlue()) < 0.002 && Math.abs(a.getOpacity() - b.getOpacity()) < 0.002;
        }
    }

    private static ButtonLook lookFor(ColorConfig colors, ButtonKind kind, ButtonState st) {
        Color bg = Color.web(colors.getBackground());
        Color grid = Color.web(colors.getGrid());
        Color signal = Color.web(colors.getSignalOn());
        Color power = Color.web(colors.getPower());
        Color bridge = Color.web(colors.getBridge());
        Color bgColor;
        Color borderColor;
        double borderAlpha = 1.0;
        if (kind == ButtonKind.PRIMARY) {
            borderColor = bg;
            borderAlpha = 0.0;
            switch (st) {
                case HOVER -> bgColor = signal;
                // Нажатие — мягкое затемнение/приглушение основной заливки, без красной вспышки power.
                case PRESSED -> bgColor = bridge.interpolate(bg, 0.20);
                default -> bgColor = bridge;
            }
        } else if (kind == ButtonKind.DANGER) {
            switch (st) {
                case HOVER -> { bgColor = power; borderColor = power; }
                case PRESSED -> { bgColor = power.interpolate(bg, 0.22); borderColor = power; }
                default -> { bgColor = bg; borderColor = power; }
            }
        } else {
            switch (st) {
                case HOVER -> { bgColor = grid; borderColor = grid; }
                case PRESSED -> { bgColor = grid.interpolate(bg, 0.20); borderColor = grid; }
                default -> { bgColor = bg; borderColor = grid; }
            }
        }
        // Текст на заливке всегда контрастный (в тёмных паках вроде Neon фон-текст не читается на bridge).
        Color preferred = kind != ButtonKind.PRIMARY && st == ButtonState.NORMAL ? grid : bg;
        Color fgColor = readableOn(bgColor, preferred, 4.6);
        return new ButtonLook(bgColor, fgColor, borderColor, borderAlpha);
    }

    private static void applyButton(Button b, ColorConfig colors, ButtonKind kind, ButtonState st, boolean animate) {
        ButtonLook target = lookFor(colors, kind, st);
        Object tlProp = b.getProperties().get("uk.timeline");
        if (tlProp instanceof Timeline) ((Timeline) tlProp).stop();
        b.getProperties().remove("uk.timeline");
        Object curProp = b.getProperties().get("uk.look");
        ButtonLook current = curProp instanceof ButtonLook ? (ButtonLook) curProp : null;
        if (!animate || current == null || current.sameAs(target)) {
            b.getProperties().put("uk.look", target);
            renderButton(b, target);
            return;
        }
        final ButtonLook from = current;
        DoubleProperty progress = new SimpleDoubleProperty(0);
        progress.addListener((o, a, v) -> {
            ButtonLook cur = ButtonLook.lerp(from, target, v.doubleValue());
            b.getProperties().put("uk.look", cur);
            renderButton(b, cur);
        });
        Timeline tl = new Timeline(new KeyFrame(Duration.millis(105), new KeyValue(progress, 1.0, Interpolator.EASE_OUT)));
        tl.setOnFinished(e -> {
            b.getProperties().remove("uk.timeline");
            b.getProperties().put("uk.look", target);
            renderButton(b, target);
        });
        b.getProperties().put("uk.timeline", tl);
        tl.play();
    }

    private static void renderButton(Button b, ButtonLook look) {
        String border = look.borderAlpha <= 0.001 ? "transparent"
                : rgba(look.border, look.border.getOpacity() * look.borderAlpha);
        String bg = rgba(look.bg, look.bg.getOpacity());
        String fg = toHex(look.fg);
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
        styleField(f, colors, false, false);
        f.focusedProperty().addListener((o, was, now) -> styleField(f, colors, now, false));
        f.hoverProperty().addListener((o, was, now) -> styleField(f, colors, f.isFocused(), now));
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
        styleField(f, colors, focused, false);
    }

    public static void styleField(TextField f, ColorConfig colors, boolean focused, boolean hover) {
        Color ink = Color.web(colors.getGrid());
        String border = focused ? colors.getSignalOn() : (hover ? rgba(ink, 0.72) : rgba(ink, 0.45));
        f.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 13px; -fx-font-weight: bold;"
                + "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-text-fill: " + colors.getGrid() + ";"
                + "-fx-control-inner-background: " + colors.getBackground() + ";"
                + "-fx-highlight-fill: " + colors.getSignalOn() + ";"
                + "-fx-highlight-text-fill: " + colors.getBackground() + ";"
                + "-fx-prompt-text-fill: " + rgba(ink, 0.42) + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: 2; -fx-border-radius: 5;"
                + "-fx-background-radius: 5; -fx-padding: 5 8 5 8;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
    }

    /**
     * Единое модальное окно подтверждения/выбора в стиле приложения.
     * Возвращает индекс выбранной кнопки или cancelIndex при ESC/закрытии.
     */
    public static int choiceDialog(Window owner, String title, String message,
                                   String[] labels, ButtonKind[] kinds,
                                   int defaultIndex, int cancelIndex, ColorConfig colors) {
        if (labels == null || labels.length == 0) return cancelIndex;
        if (colors == null) colors = SpriteManager.getInstance().getColors();
        Color bg = Color.web(colors.getBackground());
        Color grid = Color.web(colors.getGrid());
        Color power = Color.web(colors.getPower());

        Stage dlg = new Stage();
        dlg.setTitle(title == null ? "Logica-Sandbox" : title);
        dlg.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) dlg.initOwner(owner);
        dlg.setResizable(false);

        Region stripe = new Region();
        stripe.setPrefHeight(4);
        stripe.setMinHeight(4);
        stripe.setStyle("-fx-background-color: " + colors.getSignalOn() + ";");

        Label head = label(title == null ? "" : title.toUpperCase(), grid, 19, true);
        Label body = label(message == null ? "" : message, Color.web(colors.getGrid(), 0.78), 12.5, false);
        body.setWrapText(true);
        body.setMaxWidth(460);
        body.setMinHeight(Region.USE_PREF_SIZE);

        final int[] result = {cancelIndex};
        HBox buttons = new HBox(10);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        final Button[] defaultBtn = {null};
        for (int i = 0; i < labels.length; i++) {
            ButtonKind kind = kinds != null && i < kinds.length ? kinds[i] : ButtonKind.SECONDARY;
            Button b = button(labels[i], colors, kind);
            final int idx = i;
            b.setOnAction(e -> {
                result[0] = idx;
                dlg.close();
            });
            if (i == defaultIndex) defaultBtn[0] = b;
            buttons.getChildren().add(b);
        }

        VBox content = new VBox(12, head, body, buttons);
        content.setPadding(new Insets(18, 22, 18, 22));
        content.setPrefWidth(520);
        VBox rootBox = new VBox(stripe, content);
        rootBox.setStyle("-fx-background-color: " + colors.getBackground() + ";");

        Scene scene = new Scene(rootBox);
        scene.setOnKeyPressed(ev -> {
            if (ev.getCode() == KeyCode.ESCAPE) {
                result[0] = cancelIndex;
                dlg.close();
                ev.consume();
            } else if (ev.getCode() == KeyCode.ENTER && defaultBtn[0] != null && !defaultBtn[0].isDisabled()) {
                defaultBtn[0].fire();
                ev.consume();
            }
        });
        dlg.setScene(scene);
        animateOpen(dlg, rootBox, bg);
        try { AudioManager.installButtonSound(scene); } catch (Throwable ignored) {}
        dlg.sizeToScene();
        if (owner != null) {
            dlg.setOnShown(ev -> {
                dlg.setX(owner.getX() + (owner.getWidth() - dlg.getWidth()) / 2);
                dlg.setY(owner.getY() + (owner.getHeight() - dlg.getHeight()) / 2);
            });
        } else {
            dlg.centerOnScreen();
        }
        dlg.showAndWait();
        return result[0];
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
