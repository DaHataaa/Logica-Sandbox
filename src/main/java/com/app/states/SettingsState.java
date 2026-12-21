package com.app.states;

import com.app.AppVersion;
import com.app.Config;
import com.app.audio.AudioManager;
import com.app.graphics.ColorConfig;
import com.app.graphics.MenuBackgroundRenderer;
import com.app.graphics.SpriteManager;
import com.app.ui.ContentManagerDialog;
import com.app.ui.UiKit;
import com.app.ui.UpdateDialog;
import com.app.update.UpdateInfo;
import com.app.update.UpdateService;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.util.Duration;

/**
 * Настройки в стиле общей палитры: компактные карточки-секции,
 * подпись + короткая подсказка слева, контрол справа.
 */
public class SettingsState implements State {
    private final BorderPane root;
    private State nextState;

    private final ColorConfig colors;
    private Canvas backgroundCanvas;

    private final Config config;

    private Label updateStatusLabel;
    private Button updateCheckBtn;
    private Button updateViewBtn;
    private final Runnable updateListener = this::refreshUpdateUi;

    private static final int FIELD_WIDTH = 124;
    private static final int GROUP_WIDTH = 700;

    private static final String[] RESOLUTIONS = {
            "1280x720",
            "1366x768",
            "1600x900",
            "1920x1080",
            "2560x1440",
            "3840x2160"
    };

    public SettingsState() {
        this.config = Config.getInstance();
        this.colors = SpriteManager.getInstance().getColors();

        root = new BorderPane();
        root.setStyle("-fx-background-color: " + colors.getBackground() + ";");

        VBox header = new VBox(5);
        header.setAlignment(Pos.CENTER);
        Label title = UiKit.label("SETTINGS", Color.web(colors.getGrid()), 32, true);
        Label subtitle = UiKit.label("Changes save automatically   ·   RESTART applies on relaunch",
                Color.web(colors.getGrid(), 0.58), 12.5, true);
        header.getChildren().addAll(title, subtitle);

        VBox groupsContainer = new VBox(18);
        groupsContainer.setAlignment(Pos.TOP_CENTER);
        groupsContainer.setPadding(new Insets(2, 14, 8, 14));

        ScrollPane scrollPane = new ScrollPane(groupsContainer);
        scrollPane.getStyleClass().add("map-scroll-pane");
        scrollPane.setFitToWidth(true);
        scrollPane.setPrefWidth(744);
        scrollPane.setMinWidth(744);
        scrollPane.setMaxWidth(744);
        scrollPane.setStyle("-fx-background: transparent; -fx-background-color: transparent;"
                + "-fx-border-color: transparent;");
        VBox.setVgrow(scrollPane, Priority.ALWAYS);

        Button backBtn = UiKit.button("← BACK", colors, UiKit.ButtonKind.SECONDARY);
        backBtn.setOnAction(e -> backToMenu());
        Button contentBtn = UiKit.smallButton("CONTENT LIBRARY", colors, UiKit.ButtonKind.SECONDARY);
        contentBtn.setOnAction(e -> openContentLibrary());
        HBox bottomRow = new HBox(10, backBtn, contentBtn);
        bottomRow.setAlignment(Pos.CENTER);

        VBox centerPanel = new VBox(14, header, scrollPane, bottomRow);
        centerPanel.setAlignment(Pos.TOP_CENTER);
        centerPanel.setPadding(new Insets(22, 24, 20, 24));
        centerPanel.setMaxWidth(820);

        backgroundCanvas = new Canvas();
        StackPane stack = new StackPane(backgroundCanvas, centerPanel);
        backgroundCanvas.widthProperty().bind(stack.widthProperty());
        backgroundCanvas.heightProperty().bind(stack.heightProperty());
        backgroundCanvas.widthProperty().addListener(o -> drawBackground());
        backgroundCanvas.heightProperty().addListener(o -> drawBackground());
        root.setCenter(stack);

        groupsContainer.getChildren().addAll(
                buildGameplayGroup(),
                buildVideoGroup(),
                buildAudioGroup(),
                buildAdvancedGroup(),
                buildUpdatesGroup()
        );
        refreshUpdateUi();
    }

    private void drawBackground() {
        if (backgroundCanvas != null) MenuBackgroundRenderer.draw(backgroundCanvas, colors);
    }

    // ============================================================
    // Секции
    // ============================================================

    private VBox buildGameplayGroup() {
        VBox rows = new VBox(0);
        rows.getChildren().addAll(
                intRow("Simulation speed", "Ticks per second · MAX or 0 (pause)",
                        String.valueOf(config.getSimulationSpeed()), true, false,
                        config::setSimulationSpeed, this::formatSpeed),
                separator(),
                intRow("Undo depth", "Edit steps kept for Ctrl+Z",
                        String.valueOf(config.getUndoDepth()), false, false,
                        config::setUndoDepth, String::valueOf)
        );
        return group("GAMEPLAY", rows);
    }

    private VBox buildVideoGroup() {
        VBox rows = new VBox(0);
        rows.getChildren().addAll(
                resolutionRow(),
                separator(),
                boolRow("Fullscreen", "Borderless fullscreen on next launch",
                        config.isFullscreen(), true, config::setFullscreen),
                separator(),
                intRow("Cell size min", "Smallest zoom in the editor",
                        String.valueOf(config.getCellSizeMin()), false, false,
                        v -> {
                            if (v < 1) v = 1;
                            if (v >= config.getCellSizeMax()) v = config.getCellSizeMax() - 1;
                            config.setCellSizeMin(v);
                        }, String::valueOf),
                separator(),
                intRow("Cell size max", "Largest zoom in the editor",
                        String.valueOf(config.getCellSizeMax()), false, false,
                        v -> {
                            if (v <= config.getCellSizeMin()) v = config.getCellSizeMin() + 1;
                            if (v > 512) v = 512;
                            config.setCellSizeMax(v);
                        }, String::valueOf)
        );
        return group("VIDEO", rows);
    }

    private VBox buildAudioGroup() {
        VBox rows = new VBox(0);
        rows.getChildren().addAll(
                sliderRow("Master volume", "Overall game volume",
                        config.getMasterVolume(), config::setMasterVolume),
                separator(),
                sliderRow("UI volume", "Buttons and menus",
                        config.getUiClickVolume(), config::setUiClickVolume),
                separator(),
                sliderRow("Editor volume", "Placement and removal sounds",
                        config.getEditorVolume(), config::setEditorVolume)
        );
        return group("AUDIO", rows);
    }

    private VBox buildAdvancedGroup() {
        VBox rows = new VBox(0);
        rows.getChildren().addAll(
                intRow("Script run delay (sec)", "Pause before a script starts",
                        String.valueOf(config.getScriptRunDelay()), false, false,
                        v -> {
                            if (v < 0) v = 0;
                            if (v > 3600) v = 3600;
                            config.setScriptRunDelay(v);
                        }, String::valueOf),
                separator(),
                intRow("Debug sample every", "Ticks between debug samples",
                        String.valueOf(config.getDebugSampleEvery()), false, false,
                        v -> {
                            if (v < 1) v = 1;
                            if (v > 1000) v = 1000;
                            config.setDebugSampleEvery(v);
                        }, String::valueOf),
                separator(),
                intRow("Debug avg window", "Samples used for the average",
                        String.valueOf(config.getDebugAvgWindow()), false, false,
                        v -> {
                            if (v < 1) v = 1;
                            if (v > 10000) v = 10000;
                            config.setDebugAvgWindow(v);
                        }, String::valueOf)
        );
        return group("ADVANCED", rows);
    }

    private VBox buildUpdatesGroup() {
        HBox autoRow = boolRow("Check for updates on launch",
                "Quietly checks GitHub releases when the app starts",
                config.isAutoCheckUpdates(), false, config::setAutoCheckUpdates);

        Label title = UiKit.label("Application version", Color.web(colors.getGrid()), 15, true);
        updateStatusLabel = UiKit.label("", Color.web(colors.getGrid(), 0.6), 12, false);
        updateStatusLabel.setWrapText(true);
        VBox texts = new VBox(3, title, updateStatusLabel);
        HBox.setHgrow(texts, Priority.ALWAYS);
        texts.setMaxWidth(Double.MAX_VALUE);

        Label version = UiKit.label(AppVersion.current(), Color.web(colors.getGrid()), 14, true);
        updateViewBtn = UiKit.smallButton("VIEW UPDATE", colors, UiKit.ButtonKind.PRIMARY);
        updateViewBtn.setVisible(false);
        updateViewBtn.setManaged(false);
        updateViewBtn.setOnAction(e -> {
            UpdateInfo info = UpdateService.get().visibleUpdate();
            if (info == null) return;
            javafx.stage.Window owner = root.getScene() == null ? null : root.getScene().getWindow();
            UpdateDialog.show(owner, info);
        });
        updateCheckBtn = UiKit.smallButton("CHECK NOW", colors, UiKit.ButtonKind.SECONDARY);
        updateCheckBtn.setOnAction(e -> {
            UpdateService.get().checkNow(res -> refreshUpdateUi());
            refreshUpdateUi();
        });

        HBox control = new HBox(8, version, updateViewBtn, updateCheckBtn);
        control.setAlignment(Pos.CENTER_RIGHT);
        HBox versionRow = new HBox(12, texts, control);
        versionRow.setAlignment(Pos.CENTER_LEFT);
        versionRow.setPadding(new Insets(11, 16, 11, 16));

        VBox rows = new VBox(0, autoRow, separator(), versionRow);
        return group("UPDATES", rows);
    }

    private void refreshUpdateUi() {
        if (updateStatusLabel == null) return;
        UpdateService svc = UpdateService.get();
        UpdateService.State st = svc.getState();
        UpdateInfo info = svc.visibleUpdate();
        boolean checking = st == UpdateService.State.CHECKING;
        if (updateCheckBtn != null) updateCheckBtn.setDisable(checking);
        if (info != null) {
            updateStatusLabel.setText("Update " + info.version + " is available (you have " + AppVersion.current() + ").");
            updateStatusLabel.setTextFill(Color.web(colors.getGrid(), 0.72));
            updateViewBtn.setVisible(true);
            updateViewBtn.setManaged(true);
        } else {
            updateViewBtn.setVisible(false);
            updateViewBtn.setManaged(false);
            if (checking) {
                updateStatusLabel.setText("Checking for updates...");
                updateStatusLabel.setTextFill(Color.web(colors.getGrid(), 0.6));
            } else if (st == UpdateService.State.UP_TO_DATE) {
                updateStatusLabel.setText("You have the latest version.");
                updateStatusLabel.setTextFill(Color.web(colors.getGrid(), 0.6));
            } else if (st == UpdateService.State.FAILED) {
                updateStatusLabel.setText("Could not check for updates. Check your internet connection.");
                updateStatusLabel.setTextFill(Color.web(colors.getPower()));
            } else {
                updateStatusLabel.setText("Updates are checked on launch.");
                updateStatusLabel.setTextFill(Color.web(colors.getGrid(), 0.6));
            }
        }
    }

    private VBox group(String titleText, VBox rowsContainer) {
        Label title = UiKit.label(titleText, Color.web(colors.getGrid(), 0.62), 12.5, true);
        title.setPadding(new Insets(0, 2, 0, 2));

        rowsContainer.setFillWidth(true);
        rowsContainer.setStyle("-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + UiKit.rgba(Color.web(colors.getGrid()), 0.55) + ";"
                + "-fx-border-width: 1.5; -fx-border-radius: 8; -fx-background-radius: 8;");

        VBox group = new VBox(8, title, rowsContainer);
        group.setAlignment(Pos.TOP_LEFT);
        group.setPrefWidth(GROUP_WIDTH);
        group.setMaxWidth(GROUP_WIDTH);
        return group;
    }

    private Region separator() {
        Region sep = new Region();
        sep.setPrefHeight(1);
        sep.setMinHeight(1);
        sep.setMaxHeight(1);
        sep.setStyle("-fx-background-color: " + UiKit.rgba(Color.web(colors.getGrid()), 0.16) + ";");
        VBox.setMargin(sep, new Insets(0, 14, 0, 14));
        return sep;
    }

    private HBox rowBase(String labelText, String hintText, Node control, boolean restartRequired) {
        Label label = UiKit.label(labelText, Color.web(colors.getGrid()), 15, true);

        HBox titleRow = new HBox(9);
        titleRow.setAlignment(Pos.CENTER_LEFT);
        titleRow.getChildren().add(label);
        if (restartRequired) {
            Label marker = UiKit.label("RESTART", Color.web(colors.getPower()), 10, true);
            marker.setStyle(UiKit.fontCss(10, true)
                    + "-fx-text-fill: " + colors.getPower() + ";"
                    + "-fx-border-color: " + UiKit.rgba(Color.web(colors.getPower()), 0.55) + ";"
                    + "-fx-border-width: 1; -fx-border-radius: 3; -fx-background-radius: 3;"
                    + "-fx-padding: 1 5 1 5;");
            Tooltip.install(marker, new Tooltip("Applies after restart"));
            titleRow.getChildren().add(marker);
        }

        VBox texts = new VBox(3, titleRow);
        if (hintText != null && !hintText.isEmpty()) {
            Label hint = UiKit.label(hintText, Color.web(colors.getGrid(), 0.58), 12, false);
            hint.setWrapText(true);
            texts.getChildren().add(hint);
        }
        HBox.setHgrow(texts, Priority.ALWAYS);
        texts.setMaxWidth(Double.MAX_VALUE);

        HBox row = new HBox(12);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(11, 16, 11, 16));
        row.getChildren().add(texts);

        if (control != null) row.getChildren().add(control);
        return row;
    }

    // ============================================================
    // Числовые поля
    // ============================================================

    private interface IntConsumer { void accept(int v); }
    private interface IntFormatter { String format(int v); }

    private HBox intRow(String labelText, String hintText,
                        String initial, boolean speedMode, boolean restartRequired,
                        IntConsumer apply, IntFormatter formatter) {
        TextField field = createField(initial);

        Runnable commit = () -> {
            String text = field.getText().trim().toUpperCase();

            if (speedMode && (text.equals("MAX") || text.equals("-1"))) {
                apply.accept(-1);
                setFieldTextSilently(field, "MAX");
                flashBorder(field, colors.getSignalOn());
                return;
            }
            if (speedMode && (text.equals("PAUSE") || text.equals("PAUSED"))) {
                apply.accept(0);
                setFieldTextSilently(field, "0");
                flashBorder(field, colors.getSignalOn());
                return;
            }

            try {
                int v = Integer.parseInt(text);
                apply.accept(v);
                setFieldTextSilently(field, formatter.format(v));
                flashBorder(field, colors.getSignalOn());
            } catch (NumberFormatException e) {
                setFieldTextSilently(field, formatter.format(parseCurrent(field)));
                flashBorder(field, colors.getNot());
            }
        };

        field.setOnAction(e -> commit.run());
        field.focusedProperty().addListener((obs, was, is) -> {
            if (was && !is) commit.run();
        });

        return rowBase(labelText, hintText, field, restartRequired);
    }

    private int parseCurrent(TextField field) {
        try {
            return Integer.parseInt(field.getText().trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private TextField createField(String initial) {
        TextField field = new TextField(initial);
        field.setPrefWidth(FIELD_WIDTH);
        field.setMinWidth(FIELD_WIDTH);
        field.setMaxWidth(FIELD_WIDTH);
        field.setAlignment(Pos.CENTER);
        field.setStyle(fieldStyle(false));
        field.setFocusTraversable(true);

        field.focusedProperty().addListener((obs, was, is) -> field.setStyle(fieldStyle(is)));
        field.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                field.getParent().requestFocus();
                e.consume();
            }
        });
        return field;
    }

    private String fieldStyle(boolean focused) {
        return fieldStyle(focused ? colors.getSignalOn()
                : UiKit.rgba(Color.web(colors.getGrid()), 0.45));
    }

    private String fieldStyle(String border) {
        return "-fx-font-family: 'Monospaced'; -fx-font-size: 14px; -fx-font-weight: bold;"
                + "-fx-alignment: center;"
                + "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-text-fill: " + colors.getGrid() + ";"
                + "-fx-control-inner-background: " + colors.getBackground() + ";"
                + "-fx-highlight-fill: " + colors.getSignalOn() + ";"
                + "-fx-highlight-text-fill: " + colors.getBackground() + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: 2; -fx-border-radius: 4;"
                + "-fx-background-radius: 4; -fx-padding: 5 8 5 8;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;";
    }

    private void setFieldTextSilently(TextField field, String text) {
        field.setText(text);
    }

    private void flashBorder(TextField field, String flashColor) {
        field.setStyle(fieldStyle(flashColor));
        PauseTransition pt = new PauseTransition(Duration.millis(280));
        pt.setOnFinished(e -> field.setStyle(fieldStyle(field.isFocused())));
        pt.play();
    }

    private String formatSpeed(int v) {
        if (v == -1) return "MAX";
        return String.valueOf(v);
    }

    // ============================================================
    // Выпадающий список
    // ============================================================

    private HBox resolutionRow() {
        ComboBox<String> combo = new ComboBox<>();
        combo.getItems().addAll(RESOLUTIONS);
        combo.setPrefWidth(164);
        combo.setMinWidth(164);
        combo.setMaxWidth(164);
        combo.setVisibleRowCount(6);

        String current = config.getWindowWidth() + "x" + config.getWindowHeight();
        if (!combo.getItems().contains(current)) combo.getItems().add(0, current);
        combo.setValue(current);
        styleCombo(combo);

        combo.setOnAction(e -> {
            String sel = combo.getValue();
            if (sel == null) return;
            String[] parts = sel.split("x");
            if (parts.length == 2) {
                try {
                    config.setWindowWidth(Integer.parseInt(parts[0].trim()));
                    config.setWindowHeight(Integer.parseInt(parts[1].trim()));
                } catch (NumberFormatException ignored) {}
            }
        });

        return rowBase("Startup resolution", "Window size on next launch", combo, true);
    }

    private void styleCombo(ComboBox<String> combo) {
        combo.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 14px; -fx-font-weight: bold;"
                + "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-text-fill: " + colors.getGrid() + ";"
                + "-fx-border-color: " + UiKit.rgba(Color.web(colors.getGrid()), 0.45) + ";"
                + "-fx-border-width: 2; -fx-border-radius: 4; -fx-background-radius: 4;"
                + "-fx-padding: 0;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");

        combo.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setStyle("");
                } else {
                    setText(item);
                    setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 14px; -fx-font-weight: bold;"
                            + "-fx-text-fill: " + colors.getGrid() + ";"
                            + "-fx-background-color: " + colors.getBackground() + ";");
                }
            }
        });

        combo.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                } else {
                    setText(item);
                    setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 14px; -fx-font-weight: bold;"
                            + "-fx-text-fill: " + colors.getGrid() + ";"
                            + "-fx-background-color: " + colors.getBackground() + ";");
                }
            }
        });

        Platform.runLater(() -> {
            Node listView = combo.lookup(".list-view");
            if (listView != null) {
                listView.setStyle("-fx-background-color: " + colors.getBackground() + ";"
                        + "-fx-border-color: " + colors.getGrid() + "; -fx-border-width: 1;");
            }
            Node arrow = combo.lookup(".arrow");
            if (arrow != null) arrow.setStyle("-fx-background-color: " + colors.getGrid() + ";");
        });
    }

    // ============================================================
    // Переключатель ON / OFF
    // ============================================================

    private interface BoolConsumer { void accept(boolean v); }

    private HBox boolRow(String labelText, String hintText, boolean initial,
                         boolean restartRequired, BoolConsumer apply) {
        Button toggle = new Button(initial ? "ON" : "OFF");
        styleToggle(toggle, initial, false, false);

        toggle.setOnAction(e -> {
            boolean newVal = !"ON".equals(toggle.getText());
            apply.accept(newVal);
            toggle.setText(newVal ? "ON" : "OFF");
            styleToggle(toggle, newVal, false, false);
        });
        toggle.setOnMouseEntered(e -> styleToggle(toggle, isOn(toggle), false, true));
        toggle.setOnMouseExited(e -> styleToggle(toggle, isOn(toggle), false, false));

        return rowBase(labelText, hintText, toggle, restartRequired);
    }

    private boolean isOn(Button toggle) { return "ON".equals(toggle.getText()); }

    private void styleToggle(Button toggle, boolean on, boolean pressed, boolean hover) {
        String bg;
        String fg;
        String border;
        if (pressed) {
            bg = colors.getPower();
            fg = colors.getBackground();
            border = colors.getPower();
        } else if (hover) {
            bg = on ? colors.getSignalOn() : colors.getBackground();
            fg = on ? colors.getBackground() : colors.getGrid();
            border = on ? colors.getSignalOn() : colors.getGrid();
        } else if (on) {
            bg = colors.getSignalOn();
            fg = colors.getBackground();
            border = colors.getSignalOn();
        } else {
            bg = colors.getBackground();
            fg = UiKit.rgba(Color.web(colors.getGrid()), 0.65);
            border = UiKit.rgba(Color.web(colors.getGrid()), 0.5);
        }
        toggle.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 13px; -fx-font-weight: bold;"
                + "-fx-background-color: " + bg + ";"
                + "-fx-text-fill: " + fg + ";"
                + "-fx-background-radius: 4; -fx-border-radius: 4;"
                + "-fx-border-width: 2; -fx-border-color: " + border + ";"
                + "-fx-padding: 5 16 5 16; -fx-min-width: 82; -fx-pref-height: 32;"
                + "-fx-cursor: hand; -fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
    }

    // ============================================================
    // Слайдер + поле значения
    // ============================================================

    private HBox sliderRow(String labelText, String hintText, int initial, IntConsumer apply) {
        Slider slider = new Slider(0, 100, initial);
        slider.setPrefWidth(190);
        slider.setMinWidth(190);
        slider.setMaxWidth(190);
        slider.setBlockIncrement(5);
        slider.setMajorTickUnit(25);
        slider.setMinorTickCount(4);
        slider.setShowTickMarks(false);
        slider.setShowTickLabels(false);

        TextField field = createField(String.valueOf(initial));
        field.setPrefWidth(64);
        field.setMinWidth(64);
        field.setMaxWidth(64);

        Region fill = new Region();
        fill.setMouseTransparent(true);
        fill.setPrefHeight(4);
        fill.setMaxHeight(4);
        fill.setMinHeight(4);
        fill.setStyle("-fx-background-color: " + colors.getSignalOn() + "; -fx-background-radius: 2;");

        StackPane sliderStack = new StackPane(slider, fill);
        sliderStack.setAlignment(Pos.CENTER_LEFT);
        sliderStack.setPrefWidth(190);
        sliderStack.setMinWidth(190);
        sliderStack.setMaxWidth(190);

        Runnable updateFill = () -> {
            double w = slider.getWidth();
            if (w <= 0) return;
            double frac = (slider.getValue() - slider.getMin()) / (slider.getMax() - slider.getMin());
            double thumbW = 16.0;
            double usable = Math.max(0, w - thumbW);
            double fillW = Math.max(0, thumbW / 2 + frac * usable);
            fill.setPrefWidth(fillW);
            fill.setMaxWidth(fillW);
            fill.setMinWidth(fillW);
        };
        slider.valueProperty().addListener((o, ov, nv) -> updateFill.run());
        slider.widthProperty().addListener((o, ov, nv) -> updateFill.run());

        final boolean[] suppress = {false};

        slider.valueProperty().addListener((obs, oldV, newV) -> {
            if (suppress[0]) return;
            int v = (int) Math.round(newV.doubleValue());
            suppress[0] = true;
            setFieldTextSilently(field, String.valueOf(v));
            suppress[0] = false;
            apply.accept(v);
            AudioManager.getInstance().refreshVolumes();
        });

        Runnable commitField = () -> {
            try {
                int v = Integer.parseInt(field.getText().trim());
                if (v < 0) v = 0;
                if (v > 100) v = 100;
                apply.accept(v);
                suppress[0] = true;
                slider.setValue(v);
                setFieldTextSilently(field, String.valueOf(v));
                suppress[0] = false;
                flashBorder(field, colors.getSignalOn());
                AudioManager.getInstance().refreshVolumes();
            } catch (NumberFormatException e) {
                suppress[0] = true;
                setFieldTextSilently(field, String.valueOf((int) slider.getValue()));
                suppress[0] = false;
                flashBorder(field, colors.getNot());
            }
        };

        field.setOnAction(e -> commitField.run());
        field.focusedProperty().addListener((obs, was, is) -> {
            if (was && !is) commitField.run();
        });

        styleSlider(slider);
        Platform.runLater(() -> {
            styleSlider(slider);
            updateFill.run();
        });

        HBox control = new HBox(10, sliderStack, field);
        control.setAlignment(Pos.CENTER_RIGHT);
        return rowBase(labelText, hintText, control, false);
    }

    private void styleSlider(Slider slider) {
        Node track = slider.lookup(".track");
        if (track != null) {
            track.setStyle("-fx-background-color: " + UiKit.rgba(Color.web(colors.getGrid()), 0.28) + ";"
                    + "-fx-background-radius: 2; -fx-pref-height: 4; -fx-min-height: 4; -fx-max-height: 4;");
        }
        Node thumb = slider.lookup(".thumb");
        if (thumb != null) {
            thumb.setStyle("-fx-background-color: " + colors.getSignalOn() + ";"
                    + "-fx-background-radius: 50%; -fx-padding: 7;");
        }
    }

    // ============================================================

    private void backToMenu() {
        config.save();
        AudioManager.getInstance().refreshVolumes();
        nextState = new MenuState();
    }

    private void openContentLibrary() {
        javafx.stage.Window owner = root.getScene() == null ? null : root.getScene().getWindow();
        ContentManagerDialog.Result res = ContentManagerDialog.show(owner, ContentManagerDialog.Filter.MAPS);
        if (res == null) return;
        if (res.texturepackChanged) {
            if (owner != null && owner.getScene() != null) {
                com.app.StyleManager.refresh(owner.getScene());
            }
            nextState = new SettingsState();
        }
    }

    @Override
    public void enter() {
        System.out.println("Entering SettingsState");
        nextState = this;
        drawBackground();
        UpdateService.get().addListener(updateListener);
        refreshUpdateUi();
    }

    @Override
    public void exit() {
        System.out.println("Exiting SettingsState");
        UpdateService.get().removeListener(updateListener);
        config.save();
        AudioManager.getInstance().refreshVolumes();
    }

    @Override
    public void update() {}

    @Override
    public void handleKeyPressed(KeyEvent event) {
        if (event.getCode() == KeyCode.ESCAPE) backToMenu();
    }

    @Override public void handleKeyReleased(KeyEvent event) {}
    @Override public void handleMousePressed(MouseEvent event) {}
    @Override public void handleMouseReleased(MouseEvent event) {}
    @Override public void handleMouseDragged(MouseEvent event) {}
    @Override public void handleMouseMoved(MouseEvent event) {}
    @Override public void handleScroll(ScrollEvent event) {}

    @Override
    public State getNextState() { return nextState; }

    @Override
    public BorderPane getRoot() { return root; }
}
