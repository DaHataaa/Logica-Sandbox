package com.app.ui;

import com.app.Config;
import com.app.audio.AudioManager;
import com.app.core.Script;
import com.app.core.ScriptManager;
import com.app.graphics.ColorConfig;
import com.app.graphics.SpriteManager;
import com.app.states.MainState;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Менеджер скриптов: слева карточки скриптов, справа редактор кода.
 * Действия со скриптом — по ПКМ (запуск, переименование, удаление с подтверждением),
 * создание нового — ПКМ по пустому месту списка. Внизу только SAVE и RUN.
 */
public class ScriptsDialog {

    public interface OnRun {
        void run(String code, int delaySeconds);
    }

    private static final int MAX_NAME_LEN = 48;

    public static void show(Stage owner, OnRun onRun) {
        show(owner, onRun, null);
    }

    /** Вариант с предварительно выбранным скриптом (из хаба). */
    public static void show(Stage owner, OnRun onRun, String initialScriptName) {
        ColorConfig uiColors = UiKit.uiColors();
        ColorConfig colors = uiColors != null ? uiColors : SpriteManager.getInstance().getColors();
        final boolean[] contextMenuOpen = {false};

        Stage dialog = new Stage();
        dialog.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) dialog.initOwner(owner);
        dialog.setTitle("Scripts — Logica-Sandbox");

        // ===== Левая панель: список скриптов =====
        VBox listBox = new VBox(6);
        listBox.setPadding(new Insets(12, 12, 12, 12));
        listBox.setStyle("-fx-background-color: " + colors.getBackground() + ";");

        ScrollPane listScroll = UiKit.scroll(colors);
        listScroll.setContent(listBox);
        listScroll.setFitToWidth(true);
        listScroll.setPrefWidth(300);
        listScroll.setMinWidth(300);
        listScroll.setMaxWidth(300);
        VBox.setVgrow(listScroll, Priority.ALWAYS);

        Label hint = UiKit.label("Right-click - actions  ·  Esc - close", Color.web(colors.getGrid(), 0.68), 12, false);
        HBox hintBox = new HBox(hint);
        hintBox.setAlignment(Pos.CENTER_LEFT);
        hintBox.setPrefHeight(38);
        hintBox.setMinHeight(38);
        hintBox.setPadding(new Insets(4, 12, 0, 14));

        VBox left = new VBox(listScroll, hintBox);
        left.setPrefWidth(300);
        left.setMinWidth(300);
        left.setMaxWidth(300);
        left.setPadding(new Insets(0, 0, 14, 0));
        left.setStyle("-fx-background-color: " + colors.getBackground() + ";");

        // Чёткий разделитель на всю высоту между списком и редактором
        Region divider = new Region();
        divider.setMinWidth(1.5);
        divider.setPrefWidth(1.5);
        divider.setMaxWidth(1.5);
        divider.setStyle("-fx-background-color: " + UiKit.rgba(Color.web(colors.getGrid()), 0.2) + ";");

        // ===== Правая панель: заголовок + редактор =====
        Label editorTitle = UiKit.label("No script selected", Color.web(colors.getGrid()), 18, true);
        HBox editorHeader = new HBox(editorTitle);
        editorHeader.setAlignment(Pos.CENTER_LEFT);
        editorHeader.setPadding(new Insets(0, 2, 2, 0));

        TextArea codeArea = new TextArea();
        codeArea.setWrapText(false);
        codeArea.setPromptText("Select a script on the left — or right-click the list to create one.");
        styleCodeArea(codeArea, colors, false);
        codeArea.focusedProperty().addListener((o, was, now) -> styleCodeArea(codeArea, colors, now));
        VBox.setVgrow(codeArea, Priority.ALWAYS);

        Button saveBtn = UiKit.button("SAVE", colors, UiKit.ButtonKind.SECONDARY);
        Button runBtn = UiKit.button("RUN", colors, UiKit.ButtonKind.PRIMARY);
        saveBtn.setPrefHeight(34);
        runBtn.setPrefHeight(34);
        saveBtn.setDisable(true);
        runBtn.setDisable(true);
        saveBtn.setTooltip(new Tooltip("Save the current script"));
        runBtn.setTooltip(new Tooltip("Save and run the current script"));

        Label runHint = UiKit.label("Autosaves when you switch or close  ·  runs in the map after closing",
                Color.web(colors.getGrid(), 0.68), 12, false);
        HBox btnRow = new HBox(10, runHint, UiKit.spacer(), saveBtn, runBtn);
        btnRow.setAlignment(Pos.CENTER_LEFT);
        btnRow.setPadding(new Insets(4, 0, 0, 0));

        VBox rightBox = new VBox(10, editorHeader, codeArea, btnRow);
        rightBox.setPadding(new Insets(14, 16, 14, 16));
        HBox.setHgrow(rightBox, Priority.ALWAYS);

        BorderPane root = new BorderPane();
        root.setStyle("-fx-background-color: " + colors.getBackground() + ";");
        root.setTop(UiKit.titleBar("SCRIPTS", "Automation scripts — reusable commands for your maps", colors));
        root.setCenter(new HBox(left, divider, rightBox));

        final Script[] locked = {null};
        final Script[] hovered = {null};
        final Runnable[] refresh = new Runnable[1];
        final boolean[] closing = {false};

        Consumer<Script> updateChrome = target -> {
            boolean has = target != null;
            codeArea.setDisable(!has);
            saveBtn.setDisable(!has);
            runBtn.setDisable(!has);
            editorTitle.setText(has ? target.getName() : "No script selected");
        };

        Runnable createNew = () -> {
            if (locked[0] != null) {
                locked[0].setCode(codeArea.getText());
                ScriptManager.save(locked[0]);
            }
            Script ns = ScriptManager.createNew("new_script");
            locked[0] = ns;
            hovered[0] = ns;
            codeArea.setText(ns.getCode());
            refresh[0].run();
            Platform.runLater(codeArea::requestFocus);
        };

        refresh[0] = () -> {
            listBox.getChildren().clear();
            List<Script> currentScripts = ScriptManager.loadAll();
            for (Script s : currentScripts) {
                listBox.getChildren().add(makeItem(s, colors, locked, hovered, codeArea, listBox,
                        onRun, dialog, closing, refresh[0], createNew, contextMenuOpen, updateChrome));
            }
            if (currentScripts.isEmpty()) {
                Label empty = UiKit.label("No scripts yet.\nRight-click here to create a new script.",
                        Color.web(colors.getGrid(), 0.68), 13, false);
                empty.setWrapText(true);
                empty.setPadding(new Insets(18, 6, 6, 4));
                listBox.getChildren().add(empty);
            }

            Script target = findByName(currentScripts, locked[0]);
            if (target == null) target = findByName(currentScripts, hovered[0]);

            if (target != null) {
                locked[0] = target;
                hovered[0] = target;
                if (!codeArea.getText().equals(target.getCode())) codeArea.setText(target.getCode());
            } else {
                locked[0] = null;
                hovered[0] = null;
                codeArea.clear();
            }

            updateChrome.accept(target);
            applyStyles(listBox, locked[0], hovered[0], colors);
        };

        // Клик по пустому месту списка — сохранить текущий и снять выделение
        listBox.setOnMousePressed(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.getTarget() == listBox) {
                if (locked[0] != null) {
                    locked[0].setCode(codeArea.getText());
                    ScriptManager.save(locked[0]);
                }
                locked[0] = null;
                hovered[0] = null;
                codeArea.clear();
                refresh[0].run();
            }
        });

        // ПКМ по пустому месту списка — создать скрипт
        listScroll.setOnContextMenuRequested(e -> {
            List<ContextMenuPopup.Item> items = new ArrayList<>();
            items.add(new ContextMenuPopup.Item("NEW SCRIPT", createNew));
            ContextMenuPopup.show(dialog, e.getScreenX(), e.getScreenY(), items,
                    blocked -> contextMenuOpen[0] = blocked);
            e.consume();
        });

        saveBtn.setOnAction(e -> {
            if (locked[0] == null) return;
            locked[0].setCode(codeArea.getText());
            ScriptManager.save(locked[0]);
            hovered[0] = locked[0];
            refresh[0].run();
        });

        runBtn.setOnAction(e -> {
            if (locked[0] == null) return;
            locked[0].setCode(codeArea.getText());
            ScriptManager.save(locked[0]);
            int delay = Config.getInstance().getScriptRunDelay();
            String code = locked[0].getCode();
            locked[0] = null;
            hovered[0] = null;
            closing[0] = true;
            dialog.hide();
            if (onRun != null) onRun.run(code, delay);
        });

        if (initialScriptName != null && !initialScriptName.isEmpty()) {
            for (Script s : ScriptManager.loadAll()) {
                if (s.getName().equalsIgnoreCase(initialScriptName)) {
                    locked[0] = s;
                    hovered[0] = s;
                    break;
                }
            }
        }
        refresh[0].run();

        Scene scene = new Scene(root, 1040, 660);
        scene.setOnKeyPressed(ev -> {
            if (ev.getCode() == KeyCode.ESCAPE) {
                if (scene.getFocusOwner() instanceof TextField) return;
                dialog.close();
                ev.consume();
            }
        });
        dialog.setScene(scene);
        UiKit.animateOpen(dialog, root, Color.web(colors.getBackground()));
        AudioManager.installButtonSound(scene);

        dialog.setOnCloseRequest(ev -> {
            MainState.isScriptsDialogOpen = false;
            closing[0] = true;
            if (locked[0] != null) {
                locked[0].setCode(codeArea.getText());
                ScriptManager.save(locked[0]);
            }
        });

        dialog.setOnHidden(ev -> {
            if (closing[0]) return;
            MainState.isScriptsDialogOpen = false;
            if (locked[0] != null) {
                locked[0].setCode(codeArea.getText());
                ScriptManager.save(locked[0]);
            }
        });

        dialog.showAndWait();
    }

    private static Script findByName(List<Script> list, Script ref) {
        if (ref == null) return null;
        for (Script s : list) if (s.getName().equals(ref.getName())) return s;
        return null;
    }

    private static void styleCodeArea(TextArea area, ColorConfig colors, boolean focused) {
        String border = focused ? colors.getSignalOn() : colors.getGrid();
        area.setStyle("-fx-font-family: 'Monospaced';"
                + "-fx-font-size: 14px;"
                + "-fx-control-inner-background: " + colors.getBackground() + ";"
                + "-fx-text-fill: " + colors.getGrid() + ";"
                + "-fx-highlight-fill: " + colors.getSignalOn() + ";"
                + "-fx-highlight-text-fill: " + colors.getBackground() + ";"
                + "-fx-prompt-text-fill: " + UiKit.rgba(Color.web(colors.getGrid()), 0.42) + ";"
                + "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: 2; -fx-border-radius: 6;"
                + "-fx-background-radius: 6; -fx-padding: 2;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
        Node content = area.lookup(".content");
        if (content != null) {
            content.setStyle("-fx-background-color: " + colors.getBackground() + "; -fx-background-radius: 4;");
        }
    }

    // ============ КАРТОЧКА СКРИПТА ============

    private static HBox makeItem(Script script, ColorConfig colors,
                                 Script[] locked, Script[] hovered,
                                 TextArea codeArea, VBox listBox,
                                 OnRun onRun, Stage dialog,
                                 boolean[] closing, Runnable refresh,
                                 Runnable createNew, boolean[] contextMenuOpen,
                                 Consumer<Script> updateChrome) {
        Label name = new Label(script.getName());
        name.setMaxWidth(230);
        name.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 14px; -fx-font-weight: bold;"
                + "-fx-text-fill: " + colors.getGrid() + ";");

        StackPane nameBox = new StackPane(name);
        nameBox.setAlignment(Pos.CENTER_LEFT);
        nameBox.setPadding(new Insets(2, 4, 2, 4));
        HBox.setHgrow(nameBox, Priority.ALWAYS);
        nameBox.setMaxWidth(Double.MAX_VALUE);

        HBox row = new HBox(8, nameBox);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(8, 10, 8, 10));
        row.setUserData(script);
        row.setStyle(rowStyle(colors, false, false));
        Tooltip.install(row, new Tooltip("Right-click — run, rename, delete"));

        row.setOnMouseEntered(e -> {
            if (contextMenuOpen[0]) return;
            hovered[0] = script;
            applyStyles(listBox, locked[0], hovered[0], colors);
            row.setCursor(javafx.scene.Cursor.HAND);
        });
        row.setOnMouseExited(e -> {
            if (hovered[0] == script) hovered[0] = null;
            applyStyles(listBox, locked[0], hovered[0], colors);
            row.setCursor(javafx.scene.Cursor.DEFAULT);
        });
        row.setOnMousePressed(e -> {
            if (e.getButton() == MouseButton.PRIMARY && !contextMenuOpen[0]) {
                row.setStyle("-fx-background-color: " + UiKit.toHex(Color.web(colors.getSignalOn()).interpolate(Color.web(colors.getBackground()), 0.80)) + ";"
                        + "-fx-border-color: " + colors.getSignalOn() + "; -fx-border-width: 2.0;"
                        + "-fx-border-radius: 6; -fx-background-radius: 6;");
            }
        });
        row.setOnMouseReleased(e -> applyStyles(listBox, locked[0], hovered[0], colors));

        row.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY) {
                selectScript(script, locked, hovered, codeArea, listBox, colors);
                updateChrome.accept(script);
            }
        });

        row.setOnContextMenuRequested(e -> {
            if (dialog.getScene() == null || dialog.getScene().getWindow() == null) return;

            Runnable run = () -> {
                if (locked[0] != null && locked[0] != script) {
                    locked[0].setCode(codeArea.getText());
                    ScriptManager.save(locked[0]);
                } else if (locked[0] == script) {
                    script.setCode(codeArea.getText());
                }
                ScriptManager.save(script);
                int delay = Config.getInstance().getScriptRunDelay();
                String code = script.getCode();
                locked[0] = null;
                hovered[0] = null;
                closing[0] = true;
                dialog.hide();
                if (onRun != null) onRun.run(code, delay);
            };

            List<ContextMenuPopup.Item> items = new ArrayList<>();
            items.add(ContextMenuPopup.Item.info(script.getName().toUpperCase(java.util.Locale.ROOT)));
            items.add(new ContextMenuPopup.Item("RUN", run));
            items.add(new ContextMenuPopup.Item("RENAME", () -> {
                nameBox.setStyle(nameBoxStyle(colors, true));
                beginInlineRename(name, script, nameBox, colors, locked, codeArea, refresh);
            }));
            items.add(new ContextMenuPopup.Item("DUPLICATE", () -> {
                if (locked[0] != null) {
                    locked[0].setCode(codeArea.getText());
                    ScriptManager.save(locked[0]);
                }
                String base = script.getName() + "_copy";
                Script copy = ScriptManager.createNew(base);
                copy.setCode(script.getCode());
                ScriptManager.save(copy);
                locked[0] = copy;
                hovered[0] = copy;
                codeArea.setText(copy.getCode());
                Platform.runLater(refresh);
            }));
            items.add(new ContextMenuPopup.Item("NEW SCRIPT", createNew));
            items.add(new ContextMenuPopup.Item("", null, false));
            items.add(ContextMenuPopup.Item.confirm("DELETE", "CONFIRM DELETE?", () -> {
                if (ScriptManager.delete(script.getName())) {
                    if (locked[0] == script) {
                        locked[0] = null;
                        hovered[0] = null;
                        codeArea.clear();
                    } else if (hovered[0] == script) {
                        hovered[0] = null;
                    }
                    Platform.runLater(refresh);
                }
            }));
            ContextMenuPopup.show(dialog, e.getScreenX(), e.getScreenY(), items,
                    blocked -> {
                        contextMenuOpen[0] = blocked;
                        applyStyles(listBox, locked[0], blocked ? null : hovered[0], colors);
                    });
            e.consume();
        });

        return row;
    }

    private static void selectScript(Script script, Script[] locked, Script[] hovered,
                                     TextArea codeArea, VBox listBox, ColorConfig colors) {
        hovered[0] = script;
        if (locked[0] == script) {
            // Повторный клик по уже открытому скрипту не должен сбрасывать несохранённые правки
            applyStyles(listBox, locked[0], hovered[0], colors);
            return;
        }
        if (locked[0] != null) {
            locked[0].setCode(codeArea.getText());
            ScriptManager.save(locked[0]);
        }
        locked[0] = script;
        codeArea.setText(script.getCode());
        codeArea.positionCaret(0);
        applyStyles(listBox, locked[0], hovered[0], colors);
    }

    private static void beginInlineRename(Label name, Script script, StackPane nameBox, ColorConfig colors,
                                          Script[] locked, TextArea codeArea, Runnable refresh) {
        TextField field = new TextField(script.getName());
        field.setStyle(
                "-fx-font-family: 'Monospaced';" +
                        "-fx-font-size: 14px;" +
                        "-fx-font-weight: bold;" +
                        "-fx-background-color: " + colors.getBackground() + ";" +
                        "-fx-text-fill: " + colors.getGrid() + ";" +
                        "-fx-control-inner-background: " + colors.getBackground() + ";" +
                        "-fx-border-width: 0;" +
                        "-fx-padding: 0;"
        );
        nameBox.getChildren().setAll(field);
        field.requestFocus();
        field.selectAll();

        Runnable commit = () -> {
            String nn = field.getText().trim();
            if (!nn.isEmpty() && nn.length() <= MAX_NAME_LEN
                    && !nn.equals(script.getName())
                    && !ScriptManager.exists(nn)) {
                if (locked[0] == script) {
                    script.setCode(codeArea.getText());
                }
                String old = script.getName();
                if (ScriptManager.rename(old, nn)) {
                    script.setName(nn);
                    ScriptManager.save(script);
                    name.setText(nn);
                    Platform.runLater(refresh);
                }
            }
            nameBox.getChildren().setAll(name);
            nameBox.setStyle("");
        };

        field.setOnAction(ev -> commit.run());
        field.focusedProperty().addListener((obs, was, is) -> {
            if (was && !is) commit.run();
        });
        field.setOnKeyPressed(ev -> {
            if (ev.getCode() == KeyCode.ESCAPE) {
                nameBox.getChildren().setAll(name);
                nameBox.setStyle("");
            }
        });
    }

    private static void applyStyles(VBox listBox, Script locked, Script hovered, ColorConfig colors) {
        for (Node n : listBox.getChildren()) {
            if (!(n instanceof HBox)) continue;
            Script s = (Script) n.getUserData();
            if (s == null) continue;
            boolean sel = s == locked;
            boolean hov = !sel && s == hovered;
            n.setStyle(rowStyle(colors, sel, hov));
        }
    }

    private static String rowStyle(ColorConfig colors, boolean selected, boolean hover) {
        String bg = UiKit.toHex(Color.web(colors.getBackground()).interpolate(Color.web(colors.getGrid()),
                selected ? 0.045 : hover ? 0.06 : 0.03));
        String border = selected ? colors.getSignalOn() : hover ? colors.getGrid() : "transparent";
        // Постоянная толщина рамки, чтобы выбор и наведение не сдвигали текст строки.
        final double bw = 2.0;
        return "-fx-background-color: " + bg + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: " + bw + ";"
                + "-fx-border-radius: 6; -fx-background-radius: 6;";
    }

    private static String nameBoxStyle(ColorConfig colors, boolean active) {
        String border = active ? colors.getSignalOn() : "transparent";
        return "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: 2;"
                + "-fx-border-radius: 4; -fx-background-radius: 4;"
                + "-fx-padding: 2 4 2 4;";
    }
}
