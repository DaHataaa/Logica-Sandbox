package com.app.ui;

import com.app.Config;
import com.app.audio.AudioManager;
import com.app.core.BlockType;
import com.app.core.Direction;
import com.app.graphics.ColorConfig;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.image.PixelWriter;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.util.Duration;

/**
 * Правая панель редактора карты: выбор блока, скорость симуляции, статус и слой.
 * Единый стиль с хабом: спокойные подписи, читаемый контраст, hover/pressed/selected
 * состояния у каждого элемента.
 */
public class BlockPalette extends VBox {
    private static final int PALETTE_WIDTH = 252;
    private static final int ROW_SPACING = 6;

    private final com.app.graphics.SpriteManager spriteManager;
    private final ColorConfig rawColors;
    private final ColorConfig colors;
    private final Color bg;
    private final Color ink;
    private final Color signal;
    private final Color power;
    private final Color bridge;

    private int iconSize = 48;
    private BlockType[] blockTypes;
    private int selectedIndex = 0;
    private Direction currentDirection = Direction.UP;
    private HBox[] itemContainers;
    private Canvas[] icons;
    private Label[] keyLabels;
    private Runnable onSelectionChange;
    private Runnable onSpeedChange;
    private int hoverIndex = -1;
    private boolean pointerDown = false;

    private Label simStatusText;
    private Region simStatusDot;
    private Label layerValueLabel;
    private Label actualTpsLabel;

    private TextField speedField;
    private PauseTransition speedDebounce;

    private int currentLayer = 0;
    private int maxLayers = 5;
    private boolean isSimulationRunning = true;
    private int currentSpeed = 60;
    private boolean suppressSpeedListener = false;

    public BlockPalette() {
        super(6);
        spriteManager = com.app.graphics.SpriteManager.getInstance();
        rawColors = spriteManager.getColors();
        ColorConfig ui = UiKit.uiColors();
        colors = ui != null ? ui : rawColors;
        bg = Color.web(colors.getBackground());
        ink = Color.web(colors.getGrid());
        signal = Color.web(colors.getSignalOn());
        power = Color.web(colors.getPower());
        bridge = Color.web(colors.getBridge());

        blockTypes = BlockType.values();
        icons = new Canvas[blockTypes.length];
        itemContainers = new HBox[blockTypes.length];
        keyLabels = new Label[blockTypes.length];
        currentSpeed = Config.getInstance().getSimulationSpeed();
        maxLayers = Math.max(1, Config.getInstance().getLayers());

        setStyle("-fx-background-color: " + UiKit.toHex(bg) + ";"
                + "-fx-padding: 14 14 12 14;"
                + "-fx-border-color: " + UiKit.rgba(ink, 0.22) + ";"
                + "-fx-border-width: 0 0 0 1.5;");
        setPrefWidth(PALETTE_WIDTH);
        setMinWidth(PALETTE_WIDTH);
        setMaxWidth(PALETTE_WIDTH);
        setAlignment(Pos.TOP_CENTER);

        Label caption = UiKit.label("BLOCKS", Color.web(colors.getGrid(), 0.66), 12.5, true);
        caption.setMaxWidth(Double.MAX_VALUE);
        caption.setPadding(new Insets(0, 0, 3, 6));
        getChildren().add(caption);

        createItems();
        createSpeedControl();
        createInfoCard();

        heightProperty().addListener((h, oldH, newH) -> resizePalette());
        parentProperty().addListener((obs, old, newParent) -> {
            if (newParent != null) resizePalette();
        });
        sceneProperty().addListener((obs, old, newScene) -> {
            if (newScene != null) {
                newScene.heightProperty().addListener((h, oldH, newH) -> resizePalette());
                resizePalette();
            }
        });
    }

    private void createItems() {
        for (int i = 0; i < blockTypes.length; i++) {
            final int index = i;
            BlockType type = blockTypes[i];

            Label key = UiKit.label(getNumberForIndex(i), Color.web(colors.getGrid(), 0.82), 13, true);
            key.setAlignment(Pos.CENTER);
            key.setMinSize(30, 30);
            key.setPrefSize(30, 30);
            key.setMaxSize(30, 30);
            keyLabels[i] = key;

            Canvas canvas = new Canvas(iconSize, iconSize);
            canvas.setWidth(iconSize);
            canvas.setHeight(iconSize);
            canvas.setMouseTransparent(true);
            icons[i] = canvas;

            Label name = UiKit.label(type.getName().toUpperCase(java.util.Locale.ROOT), ink, 14.5, true);
            name.setMaxWidth(Double.MAX_VALUE);

            HBox row = new HBox(10, key, canvas, name);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(4, 8, 4, 8));
            row.setMaxWidth(Double.MAX_VALUE);
            row.setCursor(Cursor.HAND);

            row.setOnMouseClicked(e -> {
                selectedIndex = index;
                pointerDown = false;
                updateSelection();
                if (onSelectionChange != null) onSelectionChange.run();
                AudioManager.getInstance().playBlockSelected(type);
            });
            row.setOnMouseEntered(e -> {
                hoverIndex = index;
                refreshRowStyles();
            });
            row.setOnMouseExited(e -> {
                if (hoverIndex == index) hoverIndex = -1;
                pointerDown = false;
                refreshRowStyles();
            });
            row.setOnMousePressed(e -> {
                pointerDown = true;
                refreshRowStyles();
            });
            row.setOnMouseReleased(e -> {
                pointerDown = false;
                refreshRowStyles();
            });

            drawIcon(canvas, getSpriteName(type), type.hasDirection(), currentDirection);
            itemContainers[i] = row;
            getChildren().add(row);
        }
        updateSelection();
    }

    private void createSpeedControl() {
        VBox speedBox = new VBox(6);
        speedBox.setPadding(new Insets(6, 0, 0, 0));
        speedBox.setMaxWidth(Double.MAX_VALUE);

        speedBox.getChildren().add(separator());

        Label speedLabel = UiKit.label("SIM. SPEED", Color.web(colors.getGrid(), 0.68), 12.5, true);
        speedLabel.setPadding(new Insets(0, 0, 0, 6));

        speedField = new TextField(getSpeedString(currentSpeed));
        speedField.setPrefWidth(PALETTE_WIDTH - 28);
        speedField.setPrefHeight(42);
        speedField.setMinHeight(42);
        speedField.setMaxWidth(Double.MAX_VALUE);
        speedField.setAlignment(Pos.CENTER);
        speedField.setStyle(fieldStyle(false));
        speedField.setFocusTraversable(true);
        speedField.setTooltip(new javafx.scene.control.Tooltip("Ticks per second: number, MAX or 0 (pause)"));

        speedField.textProperty().addListener((obs, oldText, newText) -> {
            if (suppressSpeedListener) return;
            speedField.setStyle(fieldStyle(speedField.isFocused()));
        });

        speedField.setOnAction(e -> applySpeedFromField());
        speedField.focusedProperty().addListener((obs, wasFocused, isFocused) -> {
            speedField.setStyle(fieldStyle(isFocused));
            if (wasFocused && !isFocused) applySpeedFromField();
        });
        speedField.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                setFieldTextSilently(getSpeedString(currentSpeed));
                speedField.setStyle(fieldStyle(false));
                speedField.getParent().requestFocus();
                e.consume();
            }
        });

        actualTpsLabel = UiKit.label("actual: 0 TPS", Color.web(colors.getGrid(), 0.70), 12.5, true);
        actualTpsLabel.setMaxWidth(Double.MAX_VALUE);
        actualTpsLabel.setAlignment(Pos.CENTER);

        speedBox.getChildren().addAll(speedLabel, speedField, actualTpsLabel);
        getChildren().add(speedBox);
    }

    private void createInfoCard() {
        VBox card = new VBox(8);
        card.setPadding(new Insets(10, 12, 10, 12));
        card.setMaxWidth(Double.MAX_VALUE);
        card.setStyle("-fx-background-color: " + UiKit.toHex(soft(ink, 0.92)) + ";"
                + "-fx-background-radius: 9; -fx-border-radius: 9;"
                + "-fx-border-color: " + UiKit.rgba(ink, 0.18) + "; -fx-border-width: 1.2;");

        Label statusCap = UiKit.label("STATUS", Color.web(colors.getGrid(), 0.68), 12.5, true);
        simStatusDot = new Region();
        simStatusDot.setMinSize(11, 11);
        simStatusDot.setPrefSize(11, 11);
        simStatusDot.setMaxSize(11, 11);
        simStatusDot.setStyle("-fx-background-radius: 50%; -fx-background-color: " + UiKit.toHex(signal) + ";");
        simStatusText = UiKit.label("RUNNING", signal, 15, true);
        HBox statusRow = new HBox(7, statusCap, UiKit.spacer(), simStatusDot, simStatusText);
        statusRow.setAlignment(Pos.CENTER_LEFT);

        Label layerCap = UiKit.label("LAYER", Color.web(colors.getGrid(), 0.68), 12.5, true);
        layerValueLabel = UiKit.label((currentLayer + 1) + " / " + maxLayers, signal, 15, true);
        HBox layerRow = new HBox(7, layerCap, UiKit.spacer(), layerValueLabel);
        layerRow.setAlignment(Pos.CENTER_LEFT);

        card.getChildren().addAll(statusRow, layerRow);
        getChildren().add(card);
    }

    private Region separator() {
        Region sep = new Region();
        sep.setPrefHeight(1);
        sep.setMinHeight(1);
        sep.setMaxHeight(1);
        sep.setStyle("-fx-background-color: " + UiKit.rgba(ink, 0.18) + ";");
        return sep;
    }

    private String fieldStyle(boolean focused) {
        String border = focused ? UiKit.toHex(signal) : UiKit.rgba(ink, 0.45);
        return "-fx-font-family: 'Monospaced'; -fx-font-size: 18px; -fx-font-weight: bold;"
                + "-fx-alignment: center;"
                + "-fx-background-color: " + UiKit.toHex(bg) + ";"
                + "-fx-text-fill: " + UiKit.toHex(ink) + ";"
                + "-fx-control-inner-background: " + UiKit.toHex(bg) + ";"
                + "-fx-highlight-fill: " + UiKit.toHex(signal) + ";"
                + "-fx-highlight-text-fill: " + UiKit.toHex(bg) + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: 2; -fx-border-radius: 6;"
                + "-fx-background-radius: 6; -fx-padding: 8 10 8 10;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;";
    }

    private void setFieldTextSilently(String text) {
        suppressSpeedListener = true;
        speedField.setText(text);
        suppressSpeedListener = false;
    }

    private void applySpeedFromField() {
        if (speedField == null) return;
        String text = speedField.getText().trim().toUpperCase(java.util.Locale.ROOT);
        if (text.isEmpty()) {
            setFieldTextSilently(getSpeedString(currentSpeed));
            speedField.setStyle(fieldStyle(speedField.isFocused()));
            return;
        }
        int newSpeed;
        if (text.equals("MAX") || text.equals("-1")) {
            newSpeed = -1;
        } else if (text.equals("PAUSE") || text.equals("PAUSED") || text.equals("0")) {
            newSpeed = 0;
        } else {
            try {
                newSpeed = Integer.parseInt(text);
                if (newSpeed < 0) newSpeed = -1;
            } catch (NumberFormatException e) {
                setFieldTextSilently(getSpeedString(currentSpeed));
                speedField.setStyle(fieldStyle(speedField.isFocused()));
                return;
            }
        }
        boolean changed = (newSpeed != currentSpeed);
        currentSpeed = newSpeed;
        setFieldTextSilently(getSpeedString(currentSpeed));
        speedField.setStyle(fieldStyle(speedField.isFocused()));
        if (changed && onSpeedChange != null) onSpeedChange.run();
    }

    private String getSpeedString(int speed) {
        if (speed == -1) return "MAX";
        if (speed == 0) return "0";
        return String.valueOf(speed);
    }

    public int getCurrentSpeed() { return currentSpeed; }
    public boolean isMaxSpeed() { return currentSpeed == -1; }

    public void setCurrentSpeed(int speed) {
        this.currentSpeed = speed;
        if (speedField != null) {
            setFieldTextSilently(getSpeedString(speed));
            speedField.setStyle(fieldStyle(speedField.isFocused()));
        }
    }

    public void setActualTps(int tps) {
        if (actualTpsLabel == null) return;
        String text = currentSpeed == 0 ? "actual: paused" : "actual: " + tps + " TPS";
        actualTpsLabel.setText(text);
    }

    public void setOnSpeedChange(Runnable callback) { this.onSpeedChange = callback; }

    public void updateSimulationStatus(boolean isRunning) {
        this.isSimulationRunning = isRunning;
        if (simStatusText != null && simStatusDot != null) {
            if (isRunning) {
                simStatusText.setText("RUNNING");
                simStatusText.setTextFill(signal);
                simStatusDot.setStyle("-fx-background-radius: 50%; -fx-background-color: " + UiKit.toHex(signal) + ";");
            } else {
                simStatusText.setText("PAUSED");
                simStatusText.setTextFill(UiKit.readableOn(bg, ink, 4.5));
                simStatusDot.setStyle("-fx-background-radius: 50%; -fx-background-color: " + UiKit.rgba(ink, 0.6) + ";");
            }
        }
    }

    public void updateLayer(int layer) {
        this.currentLayer = layer;
        if (layerValueLabel != null) layerValueLabel.setText((layer + 1) + " / " + maxLayers);
    }

    private void resizePalette() {
        double h = getScene() != null && getScene().getHeight() > 0
                ? getScene().getHeight()
                : (getHeight() > 0 ? getHeight() : 0);
        if (h <= 0) return;
        // Высота сцены (а не палитры, которая сама растягивается по содержимому):
        // 10 строк блоков + крупные SIM. SPEED / STATUS / LAYER должны помещаться целиком.
        int target = (int) Math.floor((h - 296.0) / 10.0 - 10.0);
        if (target > 52) target = 52;
        if (target < 24) target = 24;
        if (target != iconSize) {
            iconSize = target;
            resizeIcons();
        }
    }

    private String getNumberForIndex(int index) {
        if (index >= 0 && index <= 8) return String.valueOf(index + 1);
        if (index == 9) return "0";
        return String.valueOf(index + 1);
    }

    private String getSpriteName(BlockType type) {
        return type.getName();
    }

    private void resizeIcons() {
        for (int i = 0; i < icons.length; i++) {
            Canvas canvas = icons[i];
            canvas.setWidth(iconSize);
            canvas.setHeight(iconSize);
            drawIcon(canvas, getSpriteName(blockTypes[i]), blockTypes[i].hasDirection(), currentDirection);
        }
        updateSelection();
    }

    private void drawIcon(Canvas canvas, String spriteName, boolean hasDirection, Direction dir) {
        GraphicsContext gc = canvas.getGraphicsContext2D();
        gc.clearRect(0, 0, iconSize, iconSize);
        gc.setFill(bg);
        gc.fillRect(0, 0, iconSize, iconSize);

        int[] sprite;
        if (hasDirection) {
            sprite = spriteManager.getRotatedSprite(spriteName, iconSize, dir);
        } else {
            sprite = spriteManager.getSprite(spriteName, iconSize);
        }
        if (sprite != null) drawSprite(gc, sprite, iconSize, 0, 0);
    }

    private void drawSprite(GraphicsContext gc, int[] sprite, int size, int x, int y) {
        PixelWriter pw = gc.getPixelWriter();
        for (int py = 0; py < size; py++) {
            int srcRowStart = py * size;
            for (int px = 0; px < size; px++) {
                int color = sprite[srcRowStart + px];
                if ((color & 0xFF000000) != 0) {
                    pw.setArgb(x + px, y + py, color);
                }
            }
        }
    }

    private void refreshRowStyles() {
        for (int i = 0; i < itemContainers.length; i++) {
            applyRowStyle(i);
            drawIcon(icons[i], getSpriteName(blockTypes[i]), blockTypes[i].hasDirection(), currentDirection);
        }
    }

    private void applyRowStyle(int i) {
        HBox row = itemContainers[i];
        Label key = keyLabels[i];
        Label name = (Label) row.getChildren().get(2);
        boolean selected = i == selectedIndex;
        boolean hover = i == hoverIndex && !selected;
        boolean pressed = i == hoverIndex && pointerDown;

        Color fill;
        String fillCss;
        String border;
        // Толщина рамки одинакова во всех состояниях: hover/press/selected меняют только цвет,
        // поэтому строка палитры не дёргается и содержимое не сдвигается.
        final double bw = 1.5;
        if (pressed) {
            fill = power.interpolate(bg, 0.82);
            fillCss = UiKit.toHex(fill);
            border = UiKit.toHex(power);
        } else if (selected) {
            fill = signal.interpolate(bg, 0.84);
            fillCss = UiKit.toHex(fill);
            border = UiKit.toHex(signal);
        } else if (hover) {
            fill = soft(ink, 0.91);
            fillCss = UiKit.toHex(fill);
            border = UiKit.rgba(ink, 0.34);
        } else {
            fill = bg;
            fillCss = "transparent";
            border = "transparent";
        }
        row.setStyle("-fx-background-color: " + fillCss + ";"
                + "-fx-background-radius: 7; -fx-border-radius: 7;"
                + "-fx-border-color: " + border + "; -fx-border-width: " + bw + ";");

        Color keyBg;
        Color keyFg;
        if (selected) {
            keyBg = signal;
            keyFg = UiKit.contrastOn(signal);
        } else if (pressed) {
            keyBg = power;
            keyFg = UiKit.contrastOn(power);
        } else {
            keyBg = soft(ink, 0.86);
            keyFg = UiKit.readableOn(keyBg, ink, 4.5);
        }
        key.setStyle(UiKit.fontCss(13, true) + "-fx-alignment: center;"
                + "-fx-text-fill: " + UiKit.toHex(keyFg) + ";"
                + "-fx-background-color: " + UiKit.toHex(keyBg) + ";"
                + "-fx-background-radius: 5;");
        name.setTextFill(selected ? UiKit.readableOn(fill, signal, 4.5) : UiKit.readableOn(fill, ink, 4.5));
    }

    private Color soft(Color base, double towardBg) {
        return base.interpolate(bg, towardBg);
    }

    private void updateSelection() {
        refreshRowStyles();
    }

    public void setDirection(Direction dir) {
        this.currentDirection = dir;
        for (int i = 0; i < icons.length; i++) {
            drawIcon(icons[i], getSpriteName(blockTypes[i]), blockTypes[i].hasDirection(), dir);
        }
        refreshRowStyles();
    }

    public BlockType getSelectedBlock() { return blockTypes[selectedIndex]; }
    public Direction getCurrentDirection() { return currentDirection; }

    public void setSelectedIndex(int index) {
        if (index >= 0 && index < blockTypes.length) {
            boolean changed = (selectedIndex != index);
            selectedIndex = index;
            updateSelection();
            if (onSelectionChange != null) onSelectionChange.run();
            if (changed) AudioManager.getInstance().playBlockSelected(blockTypes[index]);
        }
    }

    public void setOnSelectionChange(Runnable callback) { this.onSelectionChange = callback; }
    public void forceResize() { resizePalette(); }
}
