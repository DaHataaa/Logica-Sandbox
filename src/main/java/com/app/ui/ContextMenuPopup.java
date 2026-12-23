package com.app.ui;

import com.app.graphics.ColorConfig;
import com.app.graphics.SpriteManager;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Popup;
import javafx.stage.Window;

import java.util.List;

/**
 * Единое контекстное меню приложения.
 * Опасные пункты ({@link Item#confirm}) работают в два шага: первый клик превращает
 * пункт в подтверждение, второй — выполняет действие. Клик мимо или Esc отменяют.
 */
public class ContextMenuPopup {

    public static class Item {
        public final String text;
        public final Runnable action;
        public final boolean enabled;
        /** Текст подтверждения после первого клика; null — обычный пункт. */
        public final String confirmText;
        public final boolean danger;

        public Item(String text, Runnable action) {
            this(text, action, true, null, false);
        }

        public Item(String text, Runnable action, boolean enabled) {
            this(text, action, enabled, null, false);
        }

        public Item(String text, Runnable action, boolean enabled, String confirmText, boolean danger) {
            this.text = text;
            this.action = action;
            this.enabled = enabled;
            this.confirmText = confirmText;
            this.danger = danger;
        }

        /** Удаляющий пункт с подтверждением по второму клику. */
        public static Item confirm(String text, String confirmText, Runnable action) {
            return new Item(text, action, true, confirmText, true);
        }

        /** Удаляющий пункт: подтверждение строится автоматически. */
        public static Item danger(String text, Runnable action) {
            return confirm(text, "CONFIRM " + text + "?", action);
        }

        /** Некликабельная подпись-заголовок (мелкий серый текст). */
        public static Item info(String text) {
            return new Item(text, null, false, null, false);
        }
    }

    /** Колбэк: попап открыт — блокируем hover на фоне; закрыт — снимаем. */
    public interface HoverBlocker {
        void setBlocked(boolean blocked);
    }

    public static void show(Window owner, double screenX, double screenY,
                            List<Item> items, HoverBlocker blocker) {
        if (owner == null || items == null || items.isEmpty()) return;

        ColorConfig uiColors = UiKit.uiColors();
        final ColorConfig colors = uiColors != null ? uiColors : SpriteManager.getInstance().getColors();

        VBox box = new VBox(1);
        box.setPadding(new Insets(6));
        box.setStyle(
                "-fx-background-color: " + colors.getBackground() + ";" +
                        "-fx-border-color: " + colors.getGrid() + ";" +
                        "-fx-border-width: 2;" +
                        "-fx-border-radius: 8;" +
                        "-fx-background-radius: 8;" +
                        "-fx-effect: dropshadow(gaussian, " + UiKit.rgba(javafx.scene.paint.Color.web(colors.getGrid()), 0.35) + ", 18, 0.15, 0, 4);"
        );

        Popup popup = new Popup();
        popup.setAutoHide(true);
        popup.setHideOnEscape(true);

        if (blocker != null) blocker.setBlocked(true);

        for (Item item : items) {
            if (item.action == null && item.confirmText == null) {
                // Подпись-заголовок или разделитель
                if (item.text == null || item.text.isEmpty()) {
                    javafx.scene.layout.Region gap = new javafx.scene.layout.Region();
                    gap.setMinHeight(5);
                    box.getChildren().add(gap);
                } else {
                    Label info = new Label(item.text);
                    info.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 10.5px;"
                            + "-fx-font-weight: bold; -fx-text-fill: "
                            + UiKit.rgba(javafx.scene.paint.Color.web(colors.getGrid()), 0.6) + ";");
                    info.setPadding(new Insets(6, 12, 3, 12));
                    box.getChildren().add(info);
                }
                continue;
            }

            HBox row = new HBox(10);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(8, 16, 8, 16));
            row.setMinWidth(216);

            Label lbl = new Label(item.text);
            row.getChildren().add(lbl);
            box.getChildren().add(row);

            if (!item.enabled) {
                row.setStyle(rowStyle(colors, State.DISABLED));
                lbl.setStyle(labelStyle(colors, State.DISABLED, item.danger));
                row.setDisable(true);
                row.setOpacity(0.55);
                continue;
            }

            final boolean[] armed = {false};
            final boolean[] hover = {false};
            final boolean[] pressed = {false};

            Runnable update = () -> {
                State st;
                if (armed[0]) st = State.ARMED;
                else if (pressed[0]) st = item.danger ? State.DANGER_HOVER : State.PRESSED;
                else if (hover[0]) st = item.danger ? State.DANGER_HOVER : State.HOVER;
                else st = item.danger ? State.DANGER : State.NORMAL;
                row.setStyle(rowStyle(colors, st));
                lbl.setStyle(labelStyle(colors, st, item.danger));
                lbl.setText(armed[0] ? item.confirmText : item.text);
            };
            update.run();

            row.setOnMouseEntered(e -> {
                hover[0] = true;
                update.run();
            });
            row.setOnMouseExited(e -> {
                hover[0] = false;
                pressed[0] = false;
                update.run();
            });
            row.setOnMousePressed(e -> {
                if (e.getButton() == MouseButton.PRIMARY) {
                    pressed[0] = true;
                    update.run();
                }
            });
            row.setOnMouseReleased(e -> {
                if (e.getButton() != MouseButton.PRIMARY) return;
                boolean wasPressed = pressed[0];
                pressed[0] = false;
                // Клик должен начинаться на этой строке: отпускание кнопки, зажатой в другом месте,
                // не должно запускать действие или вооружать подтверждение.
                if (!wasPressed) {
                    update.run();
                    return;
                }
                if (item.confirmText != null && !armed[0]) {
                    armed[0] = true;
                    update.run();
                    return;
                }
                popup.hide();
                if (item.action != null) item.action.run();
            });
        }

        popup.getContent().add(box);

        Scene scene = owner.getScene();
        if (scene != null) {
            javafx.event.EventHandler<MouseEvent> outside = ev -> {
                if (!popup.isShowing()) return;
                Node pick = ev.getPickResult() != null ? ev.getPickResult().getIntersectedNode() : null;
                boolean inside = false;
                Node n = pick;
                while (n != null) {
                    if (n == box) { inside = true; break; }
                    n = n.getParent();
                }
                if (!inside) popup.hide();
            };
            scene.addEventFilter(MouseEvent.MOUSE_PRESSED, outside);
            popup.setOnHidden(ev -> {
                scene.removeEventFilter(MouseEvent.MOUSE_PRESSED, outside);
                if (blocker != null) blocker.setBlocked(false);
            });
        } else {
            popup.setOnHidden(ev -> { if (blocker != null) blocker.setBlocked(false); });
        }

        box.setOpacity(0);
        popup.show(owner, screenX, screenY);
        UiKit.fadeIn(box, 90, 4);
    }

    /** Упрощённый вариант без блокировки фона. */
    public static void show(Window owner, double screenX, double screenY, List<Item> items) {
        show(owner, screenX, screenY, items, null);
    }

    private enum State { NORMAL, HOVER, PRESSED, DANGER, DANGER_HOVER, ARMED, DISABLED }

    private static String rowStyle(ColorConfig colors, State st) {
        switch (st) {
            case HOVER:
                return "-fx-background-color: " + colors.getSignalOn() + "; -fx-background-radius: 5;";
            case PRESSED:
                return "-fx-background-color: "
                        + UiKit.toHex(Color.web(colors.getSignalOn()).interpolate(Color.web(colors.getBackground()), 0.22))
                        + "; -fx-background-radius: 5;";
            case DANGER_HOVER:
            case ARMED:
                return "-fx-background-color: " + colors.getPower() + "; -fx-background-radius: 5;";
            default:
                return "-fx-background-color: transparent; -fx-background-radius: 5;";
        }
    }

    private static String labelStyle(ColorConfig colors, State st, boolean danger) {
        Color bg = Color.web(colors.getBackground());
        Color grid = Color.web(colors.getGrid());
        Color signal = Color.web(colors.getSignalOn());
        Color power = Color.web(colors.getPower());
        Color fg;
        switch (st) {
            case HOVER:
                fg = UiKit.contrastOn(signal);
                break;
            case PRESSED:
                fg = UiKit.contrastOn(signal.interpolate(bg, 0.22));
                break;
            case DANGER_HOVER:
            case ARMED:
                fg = UiKit.contrastOn(power);
                break;
            case DANGER:
                fg = UiKit.readableOn(bg, power, 4.6);
                break;
            default:
                fg = UiKit.readableOn(bg, grid, 4.6);
        }
        return "-fx-font-family: 'Monospaced';" +
                "-fx-font-size: 13px;" +
                "-fx-font-weight: bold;" +
                "-fx-text-fill: " + UiKit.toHex(fg) + ";";
    }
}
