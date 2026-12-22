package com.app.ui;

import com.app.audio.AudioManager;
import com.app.graphics.ColorConfig;
import com.app.graphics.SpriteManager;
import com.app.graphics.TexturePackIO;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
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

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Редактор текстурпака: слева список спрайтов, в центре пиксельный холст 16×16
 * и живое превью всех блоков на сетке (только блоки, без образцов палитры рядом),
 * справа выбор цвета выбранного спрайта и палитра всего пака.
 */
public final class TexturePackEditorDialog {
    private static final int CELL = 20;
    private static final int CANVAS_PX = TexturePackIO.SIZE * CELL;
    private static final int PREVIEW_W = 560;
    private static final int PREVIEW_H = 120;

    private TexturePackEditorDialog() {
    }

    /** Открывает модальный редактор; возвращает true, если пак был сохранён. */
    public static boolean show(Stage owner, String packName, Path packDir) {
        Editor editor = new Editor(owner, packName, packDir);
        editor.dialog.showAndWait();
        return editor.saved;
    }

    private static final class RowRefs {
        final HBox row;
        final Canvas thumb;
        final Label name;

        RowRefs(HBox row, Canvas thumb, Label name) {
            this.row = row;
            this.thumb = thumb;
            this.name = name;
        }
    }

    private static final class Editor {
        final Stage dialog;
        final String packName;
        final Path packDir;
        final ColorConfig theme;
        final Color bg, ink, signal;

        final LinkedHashMap<String, String> palette;
        final LinkedHashMap<String, boolean[]> masks = new LinkedHashMap<>();
        final List<String> spriteNames;
        final Map<String, RowRefs> spriteRows = new LinkedHashMap<>();
        final Map<String, ColorPicker> palettePickers = new LinkedHashMap<>();
        final Map<String, Label> paletteHexLabels = new LinkedHashMap<>();

        String selectedSprite;
        boolean dirty;
        boolean saved;
        boolean syncing;
        boolean pencilTool = true;
        boolean mouseDown;
        boolean dragInk;
        int lastCellX = -1;
        int lastCellY = -1;

        Canvas canvas;
        Canvas preview;
        Label selectedLabel;
        Label statusLabel;
        Label errorLabel;
        Button pencilBtn;
        Button eraserBtn;
        Button saveBtn;
        ColorPicker activePicker;
        TextField hexField;
        Label colorHint;

        Editor(Stage owner, String packName, Path packDir) {
            this.packName = packName;
            this.packDir = packDir;
            ColorConfig ui = UiKit.uiColors();
            this.theme = ui != null ? ui : SpriteManager.getInstance().getColors();
            this.bg = Color.web(theme.getBackground());
            this.ink = Color.web(theme.getGrid());
            this.signal = Color.web(theme.getSignalOn());
            this.palette = TexturePackIO.readColors(packDir);
            this.spriteNames = TexturePackIO.spriteNames(packDir);
            for (String s : spriteNames) masks.put(s, TexturePackIO.loadMask(packDir, s));
            this.selectedSprite = spriteNames.isEmpty() ? "arrow" : spriteNames.get(0);

            dialog = new Stage();
            dialog.initModality(Modality.APPLICATION_MODAL);
            if (owner != null) dialog.initOwner(owner);
            dialog.setTitle("Texture Pack Editor - " + packName);
            dialog.setResizable(false);

            BorderPane root = new BorderPane();
            root.setStyle("-fx-background-color: " + UiKit.toHex(bg) + ";");
            String author = palette.getOrDefault("author", "").trim();
            String sub = packName + (author.isEmpty() ? "" : "  \u00B7  " + author)
                    + "  \u00B7  pixel sprites, palette and live block preview";
            root.setTop(UiKit.titleBar("TEXTURE PACK EDITOR", sub, theme));
            root.setCenter(buildCenterArea());
            root.setBottom(buildFooter());

            Scene scene = new Scene(root, 1160, 700);
            scene.setOnKeyPressed(ev -> {
                if (ev.getCode() == KeyCode.ESCAPE) {
                    requestClose();
                    ev.consume();
                } else if (ev.isControlDown() && ev.getCode() == KeyCode.S) {
                    save();
                    ev.consume();
                }
            });
            dialog.setScene(scene);
            dialog.setOnCloseRequest(ev -> {
                ev.consume();
                requestClose();
            });
            try { AudioManager.installButtonSound(scene); } catch (Throwable ignored) {}
            dialog.setOnShown(ev -> {
                if (owner != null) {
                    dialog.setX(owner.getX() + Math.max(0, (owner.getWidth() - dialog.getWidth()) / 2));
                    dialog.setY(owner.getY() + Math.max(0, (owner.getHeight() - dialog.getHeight()) / 2));
                } else {
                    dialog.centerOnScreen();
                }
            });
            refreshAll();
            dialog.sizeToScene();
            Platform.runLater(canvas::requestFocus);
        }

        private HBox buildCenterArea() {
            HBox box = new HBox(0);
            box.setAlignment(Pos.TOP_LEFT);
            box.getChildren().addAll(buildSpritesPanel(), divider(), buildPixelAndPreview(), divider(), buildPalettePanel());
            return box;
        }

        private Region divider() {
            Region r = new Region();
            r.setMinWidth(1.5);
            r.setPrefWidth(1.5);
            r.setMaxWidth(1.5);
            r.setMinHeight(520);
            r.setPrefHeight(560);
            r.setStyle("-fx-background-color: " + UiKit.rgba(ink, 0.18) + ";");
            return r;
        }

        private VBox buildSpritesPanel() {
            VBox left = new VBox(7);
            left.setPrefWidth(196);
            left.setMinWidth(196);
            left.setMaxWidth(196);
            left.setPadding(new Insets(12, 10, 12, 12));

            Label cap = UiKit.label("SPRITES", Color.web(theme.getGrid(), 0.68), 11.5, true);
            Label sub = UiKit.label("16\u00D716 px \u00B7 click a block", Color.web(theme.getGrid(), 0.58), 10.5, false);

            VBox listBox = new VBox(4);
            listBox.setPadding(new Insets(2, 2, 2, 0));
            for (String name : spriteNames) {
                Canvas thumb = new Canvas(30, 30);
                Label nm = UiKit.label(displayName(name), ink, 12.5, true);
                HBox row = new HBox(10, thumb, nm);
                row.setAlignment(Pos.CENTER_LEFT);
                row.setPadding(new Insets(4, 7, 4, 7));
                row.setMaxWidth(Double.MAX_VALUE);
                row.setCursor(Cursor.HAND);
                row.setOnMouseClicked(e -> selectSprite(name));
                row.setOnMouseEntered(e -> {
                    if (!name.equals(selectedSprite)) row.setStyle(rowStyle(false, true));
                });
                row.setOnMouseExited(e -> {
                    if (!name.equals(selectedSprite)) row.setStyle(rowStyle(false, false));
                });
                spriteRows.put(name, new RowRefs(row, thumb, nm));
                listBox.getChildren().add(row);
            }
            ScrollPane scroll = UiKit.scroll(theme);
            scroll.setContent(listBox);
            scroll.setFitToWidth(true);
            scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            scroll.setPrefWidth(174);
            scroll.setMinWidth(174);
            scroll.setMaxWidth(174);
            scroll.setStyle("-fx-background: " + UiKit.toHex(bg) + "; -fx-background-color: transparent; -fx-border-color: transparent;");
            VBox.setVgrow(scroll, Priority.ALWAYS);

            left.getChildren().addAll(cap, sub, scroll);
            return left;
        }

        private VBox buildPixelAndPreview() {
            VBox center = new VBox(8);
            center.setPadding(new Insets(12, 14, 12, 14));
            center.setAlignment(Pos.TOP_CENTER);
            HBox.setHgrow(center, Priority.ALWAYS);

            selectedLabel = UiKit.label(displayName(selectedSprite), ink, 17, true);
            pencilBtn = toolButton("PENCIL", true);
            eraserBtn = toolButton("ERASER", false);
            Button clearBtn = UiKit.smallButton("CLEAR", theme, UiKit.ButtonKind.SECONDARY, 11.5, 28);
            clearBtn.setTooltip(new Tooltip("Clear all pixels of the selected sprite"));
            pencilBtn.setOnAction(e -> {
                pencilTool = true;
                styleTools();
                canvas.requestFocus();
            });
            eraserBtn.setOnAction(e -> {
                pencilTool = false;
                styleTools();
                canvas.requestFocus();
            });
            clearBtn.setOnAction(e -> {
                boolean[] mask = masks.get(selectedSprite);
                if (mask == null) return;
                boolean changed = false;
                for (int i = 0; i < mask.length; i++) {
                    if (mask[i]) { mask[i] = false; changed = true; }
                }
                if (changed) {
                    markDirty();
                    refreshAll();
                }
            });

            HBox toolbar = new HBox(7, selectedLabel, UiKit.spacer(), pencilBtn, eraserBtn, clearBtn);
            toolbar.setAlignment(Pos.CENTER_LEFT);
            toolbar.setMaxWidth(Double.MAX_VALUE);

            canvas = new Canvas(CANVAS_PX, CANVAS_PX);
            canvas.setFocusTraversable(true);
            installCanvasEvents();
            StackPane canvasWrap = new StackPane(canvas);
            canvasWrap.setPadding(new Insets(7));
            canvasWrap.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            canvasWrap.setStyle("-fx-background-color: " + UiKit.toHex(bg) + ";"
                    + "-fx-border-color: " + UiKit.rgba(ink, 0.42) + "; -fx-border-width: 1.5;"
                    + "-fx-border-radius: 8; -fx-background-radius: 8;");
            StackPane.setAlignment(canvas, Pos.CENTER);

            Label previewCap = UiKit.label("LIVE PREVIEW", Color.web(theme.getGrid(), 0.68), 11.5, true);
            Label previewHint = UiKit.label("Left drag - draw  \u00B7  Right drag - erase  \u00B7  blocks only",
                    Color.web(theme.getGrid(), 0.58), 10.5, false);
            HBox previewHead = new HBox(8, previewCap, UiKit.spacer(), previewHint);
            previewHead.setAlignment(Pos.CENTER_LEFT);
            previewHead.setMaxWidth(PREVIEW_W);

            preview = new Canvas(PREVIEW_W, PREVIEW_H);
            preview.setMouseTransparent(true);
            StackPane previewWrap = new StackPane(preview);
            previewWrap.setPadding(new Insets(6));
            previewWrap.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            previewWrap.setStyle("-fx-background-color: " + UiKit.toHex(bg) + ";"
                    + "-fx-border-color: " + UiKit.rgba(ink, 0.30) + "; -fx-border-width: 1.2;"
                    + "-fx-border-radius: 8; -fx-background-radius: 8;");

            center.getChildren().addAll(toolbar, canvasWrap, previewHead, previewWrap);
            return center;
        }

        private VBox buildPalettePanel() {
            VBox right = new VBox(9);
            right.setPrefWidth(282);
            right.setMinWidth(282);
            right.setMaxWidth(282);
            right.setPadding(new Insets(12, 12, 12, 10));

            VBox colorCard = new VBox(6);
            colorCard.setPadding(new Insets(9, 10, 9, 10));
            colorCard.setStyle("-fx-background-color: " + UiKit.toHex(softColor()) + ";"
                    + "-fx-background-radius: 7; -fx-border-radius: 7;"
                    + "-fx-border-color: " + UiKit.rgba(ink, 0.18) + "; -fx-border-width: 1;");
            Label colorCap = UiKit.label("SELECTED SPRITE COLOR", Color.web(theme.getGrid(), 0.66), 10.5, true);
            activePicker = new ColorPicker(Color.BLACK);
            stylePicker(activePicker, 118, 30);
            activePicker.setTooltip(new Tooltip("Pick the color used by the selected sprite"));
            hexField = UiKit.field(theme, "#000000", 7);
            hexField.setPrefWidth(96);
            hexField.setMinWidth(96);
            hexField.setMaxWidth(96);
            hexField.setAlignment(Pos.CENTER_LEFT);
            hexField.setTooltip(new Tooltip("Exact color: #RRGGBB"));
            HBox colorRow = new HBox(8, activePicker, hexField);
            colorRow.setAlignment(Pos.CENTER_LEFT);
            colorHint = UiKit.label("Color is applied to sprite pixels instantly", Color.web(theme.getGrid(), 0.58), 10.5, false);
            colorHint.setWrapText(true);
            colorHint.setMaxWidth(240);
            colorCard.getChildren().addAll(colorCap, colorRow, colorHint);

            activePicker.setOnAction(e -> {
                if (syncing) return;
                setPaletteColor(selectedSprite, toHex(activePicker.getValue()));
            });
            hexField.setOnAction(e -> commitHexField());
            hexField.focusedProperty().addListener((o, was, now) -> {
                if (was && !now) commitHexField();
            });
            hexField.textProperty().addListener((o, a, b) -> {
                if (syncing) return;
                String t = b == null ? "" : b.trim();
                if (t.matches("#?[0-9a-fA-F]{6}")) setPaletteColor(selectedSprite, TexturePackIO.normalizeHex(t, null));
            });

            Label palCap = UiKit.label("PALETTE", Color.web(theme.getGrid(), 0.68), 11.5, true);
            VBox palList = new VBox(1);
            palList.setPadding(new Insets(1, 2, 1, 0));
            for (String key : TexturePackIO.PALETTE_KEYS) {
                Label k = UiKit.label(key, ink, 11.5, true);
                k.setPrefWidth(78);
                k.setMinWidth(78);
                ColorPicker cp = new ColorPicker(parseColor(palette.get(key), ink));
                stylePicker(cp, 92, 24);
                cp.setTooltip(new Tooltip("Palette: " + key));
                Label hx = UiKit.label(palette.get(key), Color.web(theme.getGrid(), 0.66), 10.5, true);
                hx.setPrefWidth(58);
                hx.setAlignment(Pos.CENTER_RIGHT);
                HBox row = new HBox(5, k, cp, hx);
                row.setAlignment(Pos.CENTER_LEFT);
                row.setPadding(new Insets(1, 2, 1, 3));
                palettePickers.put(key, cp);
                paletteHexLabels.put(key, hx);
                cp.setOnAction(e -> {
                    if (syncing) return;
                    setPaletteColor(key, toHex(cp.getValue()));
                });
                palList.getChildren().add(row);
            }
            ScrollPane palScroll = UiKit.scroll(theme);
            palScroll.setContent(palList);
            palScroll.setFitToWidth(true);
            palScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            palScroll.setPannable(false);
            palScroll.setStyle("-fx-background: " + UiKit.toHex(bg) + "; -fx-background-color: transparent; -fx-border-color: transparent;");
            VBox.setVgrow(palScroll, Priority.ALWAYS);

            Label author = UiKit.label("Author: " + palette.getOrDefault("author", "Unknown"),
                    Color.web(theme.getGrid(), 0.58), 10.5, false);
            right.getChildren().addAll(colorCard, palCap, palScroll, author);
            return right;
        }

        private HBox buildFooter() {
            statusLabel = UiKit.label("No changes yet", Color.web(theme.getGrid(), 0.62), 11.5, false);
            errorLabel = UiKit.label("", Color.web(theme.getPower()), 11.5, true);
            errorLabel.setVisible(false);
            errorLabel.setManaged(false);
            errorLabel.setWrapText(false);
            Button cancelBtn = UiKit.button("CANCEL", theme, UiKit.ButtonKind.SECONDARY);
            saveBtn = UiKit.button("SAVE PACK", theme, UiKit.ButtonKind.PRIMARY);
            cancelBtn.setOnAction(e -> requestClose());
            saveBtn.setOnAction(e -> save());
            HBox row = new HBox(10, statusLabel, errorLabel, UiKit.spacer(), cancelBtn, saveBtn);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(10, 16, 12, 16));
            row.setStyle("-fx-background-color: " + UiKit.toHex(bg) + ";"
                    + "-fx-border-color: " + UiKit.rgba(ink, 0.18) + "; -fx-border-width: 1 0 0 0;");
            return row;
        }

        private Button toolButton(String text, boolean active) {
            Button b = new Button(text);
            b.setFocusTraversable(false);
            b.setCursor(Cursor.HAND);
            return b;
        }

        private void styleTools() {
            styleToolButton(pencilBtn, pencilTool);
            styleToolButton(eraserBtn, !pencilTool);
        }

        private void styleToolButton(Button b, boolean active) {
            Color fill = active ? signal : bg;
            Color fg = active ? UiKit.contrastOn(fill) : ink;
            b.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 11.5px; -fx-font-weight: bold;"
                    + "-fx-background-color: " + UiKit.toHex(fill) + "; -fx-text-fill: " + UiKit.toHex(fg) + ";"
                    + "-fx-border-color: " + (active ? UiKit.toHex(fill) : UiKit.rgba(ink, 0.45)) + "; -fx-border-width: 1.4;"
                    + "-fx-border-radius: 5; -fx-background-radius: 5; -fx-padding: 5 10 5 10;"
                    + "-fx-min-height: 28; -fx-pref-height: 28; -fx-cursor: hand;");
        }

        private void stylePicker(ColorPicker cp, double width, double height) {
            cp.setPrefWidth(width);
            cp.setMinWidth(width);
            cp.setMaxWidth(width);
            cp.setPrefHeight(height);
            cp.setMinHeight(height);
            cp.setMaxHeight(height);
            cp.setStyle("-fx-color-label-visible: false; -fx-font-family: 'Monospaced'; -fx-font-size: 11px;"
                    + "-fx-background-radius: 5; -fx-padding: 0;");
        }

        private String rowStyle(boolean selected, boolean hover) {
            if (selected) {
                Color fill = signal.interpolate(bg, 0.84);
                return "-fx-background-color: " + UiKit.toHex(fill) + ";"
                        + "-fx-border-color: " + UiKit.toHex(signal) + "; -fx-border-width: 1.6;"
                        + "-fx-border-radius: 7; -fx-background-radius: 7;";
            }
            if (hover) {
                Color fill = ink.interpolate(bg, 0.91);
                return "-fx-background-color: " + UiKit.toHex(fill) + ";"
                        + "-fx-border-color: " + UiKit.rgba(ink, 0.30) + "; -fx-border-width: 1.2;"
                        + "-fx-border-radius: 7; -fx-background-radius: 7;";
            }
            return "-fx-background-color: transparent;"
                    + "-fx-border-color: transparent; -fx-border-width: 1.2;"
                    + "-fx-border-radius: 7; -fx-background-radius: 7;";
        }

        private Color softColor() {
            return ink.interpolate(bg, 0.92);
        }

        private void selectSprite(String name) {
            if (name == null || !masks.containsKey(name)) return;
            selectedSprite = name;
            applySpriteRowStyles();
            syncSelectedColorUi();
            refreshColorHint();
            redrawCanvas();
            if (selectedLabel != null) selectedLabel.setText(displayName(name));
        }

        private void applySpriteRowStyles() {
            for (Map.Entry<String, RowRefs> en : spriteRows.entrySet()) {
                en.getValue().row.setStyle(rowStyle(en.getKey().equals(selectedSprite), false));
            }
        }

        private void installCanvasEvents() {
            canvas.setOnMousePressed(ev -> {
                mouseDown = true;
                canvas.requestFocus();
                if (ev.getButton() == MouseButton.SECONDARY) dragInk = false;
                else if (ev.getButton() == MouseButton.PRIMARY) dragInk = pencilTool;
                else { mouseDown = false; return; }
                int[] cell = cellAt(ev.getX(), ev.getY());
                if (cell != null) {
                    lastCellX = cell[0];
                    lastCellY = cell[1];
                    if (setPixel(cell[0], cell[1], dragInk)) {
                        markDirty();
                        refreshAfterPixelChange();
                    }
                }
                ev.consume();
            });
            canvas.setOnMouseDragged(ev -> {
                if (!mouseDown) return;
                int[] cell = cellAt(ev.getX(), ev.getY());
                if (cell != null) {
                    boolean changed = false;
                    if (lastCellX >= 0 && lastCellY >= 0) {
                        changed = paintLine(lastCellX, lastCellY, cell[0], cell[1], dragInk);
                    } else {
                        changed = setPixel(cell[0], cell[1], dragInk);
                    }
                    lastCellX = cell[0];
                    lastCellY = cell[1];
                    if (changed) {
                        markDirty();
                        refreshAfterPixelChange();
                    }
                }
                ev.consume();
            });
            canvas.setOnMouseReleased(ev -> {
                mouseDown = false;
                lastCellX = -1;
                lastCellY = -1;
                ev.consume();
            });
            canvas.setOnMouseExited(ev -> {
                if (!ev.isPrimaryButtonDown() && !ev.isSecondaryButtonDown()) {
                    mouseDown = false;
                    lastCellX = -1;
                    lastCellY = -1;
                }
            });
            canvas.setOnContextMenuRequested(ev -> ev.consume());
        }

        private int[] cellAt(double px, double py) {
            int cx = (int) Math.floor(px / CELL);
            int cy = (int) Math.floor(py / CELL);
            if (cx < 0 || cy < 0 || cx >= TexturePackIO.SIZE || cy >= TexturePackIO.SIZE) return null;
            return new int[]{cx, cy};
        }

        private boolean setPixel(int x, int y, boolean value) {
            boolean[] mask = masks.get(selectedSprite);
            if (mask == null || x < 0 || y < 0 || x >= TexturePackIO.SIZE || y >= TexturePackIO.SIZE) return false;
            int idx = y * TexturePackIO.SIZE + x;
            if (mask[idx] == value) return false;
            mask[idx] = value;
            return true;
        }

        private boolean paintLine(int x0, int y0, int x1, int y1, boolean value) {
            boolean changed = false;
            int dx = Math.abs(x1 - x0), sx = x0 < x1 ? 1 : -1;
            int dy = -Math.abs(y1 - y0), sy = y0 < y1 ? 1 : -1;
            int err = dx + dy;
            int x = x0, y = y0;
            while (true) {
                changed |= setPixel(x, y, value);
                if (x == x1 && y == y1) break;
                int e2 = 2 * err;
                if (e2 >= dy) { err += dy; x += sx; }
                if (e2 <= dx) { err += dx; y += sy; }
            }
            return changed;
        }

        private void refreshAfterPixelChange() {
            redrawCanvas();
            drawPreview();
            redrawThumbs();
        }

        private void refreshAll() {
            if (selectedLabel != null) selectedLabel.setText(displayName(selectedSprite));
            applySpriteRowStyles();
            styleTools();
            refreshPaletteUi();
            syncSelectedColorUi();
            redrawCanvas();
            drawPreview();
            redrawThumbs();
            updateFooterState();
        }

        private void refreshPaletteUi() {
            syncing = true;
            try {
                for (String key : TexturePackIO.PALETTE_KEYS) {
                    String hex = TexturePackIO.normalizeHex(palette.get(key), "#000000");
                    palette.put(key, hex);
                    ColorPicker cp = palettePickers.get(key);
                    if (cp != null) cp.setValue(parseColor(hex, ink));
                    Label hx = paletteHexLabels.get(key);
                    if (hx != null) hx.setText(hex);
                }
            } finally {
                syncing = false;
            }
            refreshPaletteTooltips();
            refreshColorHint();
        }

        /**
         * Если тем же цветом окрашены другие спрайты, подсказка в строке палитры перечисляет их:
         * в паках вроде Classic и gost несколько блоков нередко делят один оттенок.
         */
        private void refreshPaletteTooltips() {
            for (String key : TexturePackIO.PALETTE_KEYS) {
                ColorPicker cp = palettePickers.get(key);
                if (cp == null) continue;
                List<String> users = spritesUsing(key);
                String tip = "Palette: " + key + (users.isEmpty() ? "" : " - sprites: " + String.join(", ", users));
                cp.setTooltip(new Tooltip(tip));
            }
        }

        /** Имена других спрайтов, которые сейчас окрашены в тот же цвет, что и key. */
        private List<String> spritesUsing(String key) {
            List<String> out = new ArrayList<>();
            String hex = TexturePackIO.normalizeHex(palette.get(key), null);
            if (hex == null) return out;
            for (String s : spriteNames) {
                if (hex.equalsIgnoreCase(TexturePackIO.normalizeHex(palette.get(s), null))) out.add(displayName(s));
            }
            return out;
        }

        private void refreshColorHint() {
            if (colorHint == null) return;
            List<String> shared = new ArrayList<>();
            String hex = selectedColorHex();
            for (String s : spriteNames) {
                if (s.equals(selectedSprite)) continue;
                if (hex.equalsIgnoreCase(TexturePackIO.normalizeHex(palette.get(s), null))) shared.add(displayName(s));
            }
            colorHint.setText(shared.isEmpty()
                    ? "Color is applied to sprite pixels instantly"
                    : "Same color as " + String.join(", ", shared));
        }

        private void syncSelectedColorUi() {
            if (activePicker == null || hexField == null) return;
            String hex = selectedColorHex();
            syncing = true;
            try {
                activePicker.setValue(parseColor(hex, ink));
                hexField.setText(hex);
            } finally {
                syncing = false;
            }
        }

        private String selectedColorHex() {
            return TexturePackIO.normalizeHex(palette.get(selectedSprite), "#000000");
        }

        private void commitHexField() {
            String t = hexField.getText() == null ? "" : hexField.getText().trim();
            if (!t.matches("#?[0-9a-fA-F]{6}")) {
                syncSelectedColorUi();
                return;
            }
            setPaletteColor(selectedSprite, TexturePackIO.normalizeHex(t, "#000000"));
        }

        private void setPaletteColor(String key, String hex) {
            if (key == null) return;
            String norm = TexturePackIO.normalizeHex(hex, palette.get(key));
            String old = palette.get(key);
            palette.put(key, norm);
            syncing = true;
            try {
                ColorPicker cp = palettePickers.get(key);
                if (cp != null) cp.setValue(parseColor(norm, ink));
                Label hx = paletteHexLabels.get(key);
                if (hx != null) hx.setText(norm);
                if (key.equals(selectedSprite)) {
                    activePicker.setValue(parseColor(norm, ink));
                    hexField.setText(norm);
                }
            } finally {
                syncing = false;
            }
            if (!norm.equalsIgnoreCase(old)) {
                markDirty();
                redrawCanvas();
                drawPreview();
                redrawThumbs();
            }
            refreshPaletteTooltips();
            refreshColorHint();
            if (colorHint != null) colorHint.requestLayout();
        }

        private void markDirty() {
            if (!dirty) {
                dirty = true;
                updateFooterState();
            }
        }

        private void updateFooterState() {
            if (statusLabel != null) {
                statusLabel.setText(dirty ? "Unsaved changes" : "No changes yet");
                statusLabel.setTextFill(dirty ? UiKit.readableOn(bg, signal, 4.5) : Color.web(theme.getGrid(), 0.62));
            }
            if (saveBtn != null) saveBtn.setDisable(!dirty);
            if (errorLabel != null && !dirty) {
                errorLabel.setVisible(false);
                errorLabel.setManaged(false);
            }
            dialog.setTitle("Texture Pack Editor - " + packName + (dirty ? " *" : ""));
        }

        private void redrawCanvas() {
            if (canvas == null) return;
            GraphicsContext gc = canvas.getGraphicsContext2D();
            double size = canvas.getWidth();
            Color packBg = parseColor(palette.get("background"), Color.WHITE);
            Color packGrid = parseColor(palette.get("grid"), Color.BLACK);
            Color spriteColor = parseColor(selectedColorHex(), packGrid);
            boolean[] mask = masks.get(selectedSprite);
            if (mask == null) mask = new boolean[TexturePackIO.SIZE * TexturePackIO.SIZE];
            Color checker = packBg.interpolate(packGrid, 0.07);
            gc.setImageSmoothing(false);
            gc.setFill(packBg);
            gc.fillRect(0, 0, size, size);
            for (int y = 0; y < TexturePackIO.SIZE; y++) {
                for (int x = 0; x < TexturePackIO.SIZE; x++) {
                    boolean inked = mask[y * TexturePackIO.SIZE + x];
                    gc.setFill(inked ? spriteColor : ((x + y) % 2 == 0 ? packBg : checker));
                    gc.fillRect(x * CELL, y * CELL, CELL, CELL);
                }
            }
            gc.setStroke(Color.color(packGrid.getRed(), packGrid.getGreen(), packGrid.getBlue(), 0.22));
            gc.setLineWidth(1);
            for (int i = 0; i <= TexturePackIO.SIZE; i++) {
                double p = Math.min(size - 0.5, i * CELL + 0.5);
                gc.strokeLine(p, 0, p, size);
                gc.strokeLine(0, p, size, p);
            }
            gc.setStroke(Color.color(packGrid.getRed(), packGrid.getGreen(), packGrid.getBlue(), 0.55));
            gc.setLineWidth(1.4);
            gc.strokeRect(0.7, 0.7, size - 1.4, size - 1.4);
        }

        private void drawPreview() {
            if (preview == null) return;
            GraphicsContext gc = preview.getGraphicsContext2D();
            double w = preview.getWidth(), h = preview.getHeight();
            Color packBg = parseColor(palette.get("background"), Color.WHITE);
            Color packGrid = parseColor(palette.get("grid"), Color.BLACK);
            int n = Math.max(1, spriteNames.size());
            int cell = (int) Math.floor((w - 28.0) / n);
            cell = Math.min(cell, 96);
            cell = Math.max(cell, 10);
            if (cell * n > w - 16) cell = Math.max(8, (int) Math.floor((w - 16) / n));
            int totalW = cell * n;
            int startX = (int) Math.round((w - totalW) / 2.0);
            int startY = (int) Math.round((h - cell) / 2.0);

            gc.setImageSmoothing(false);
            gc.setFill(packBg);
            gc.fillRect(0, 0, w, h);
            Color gridSoft = Color.color(packGrid.getRed(), packGrid.getGreen(), packGrid.getBlue(), 0.45);
            gc.setStroke(gridSoft);
            gc.setLineWidth(1.1);
            int gx0 = ((startX % cell) + cell) % cell;
            int gy0 = ((startY % cell) + cell) % cell;
            for (double x = gx0; x < w; x += cell) gc.strokeLine(x, 0, x, h);
            for (double y = gy0; y < h; y += cell) gc.strokeLine(0, y, w, y);

            for (int i = 0; i < spriteNames.size(); i++) {
                String spr = spriteNames.get(i);
                int x = startX + i * cell;
                int y = startY;
                gc.setFill(packBg);
                gc.fillRect(x, y, cell, cell);
                Color tint = parseColor(palette.get(spr), packGrid);
                WritableImage img = tintedMask(masks.get(spr), tint);
                double inset = Math.max(2, cell * 0.07);
                gc.drawImage(img, x + inset, y + inset, cell - inset * 2, cell - inset * 2);
            }

            gc.setStroke(Color.color(packGrid.getRed(), packGrid.getGreen(), packGrid.getBlue(), 0.62));
            gc.setLineWidth(1.3);
            for (double x = gx0; x < w; x += cell) gc.strokeLine(x, 0, x, h);
            for (double y = gy0; y < h; y += cell) gc.strokeLine(0, y, w, y);
            gc.setStroke(Color.color(packGrid.getRed(), packGrid.getGreen(), packGrid.getBlue(), 0.35));
            gc.setLineWidth(1);
            gc.strokeRect(0.5, 0.5, w - 1, h - 1);
        }

        private WritableImage tintedMask(boolean[] mask, Color tint) {
            int tr = (int) Math.round(tint.getRed() * 255);
            int tg = (int) Math.round(tint.getGreen() * 255);
            int tb = (int) Math.round(tint.getBlue() * 255);
            int argb = 0xFF000000 | (tr << 16) | (tg << 8) | tb;
            WritableImage img = new WritableImage(TexturePackIO.SIZE, TexturePackIO.SIZE);
            PixelWriter pw = img.getPixelWriter();
            for (int y = 0; y < TexturePackIO.SIZE; y++) {
                for (int x = 0; x < TexturePackIO.SIZE; x++) {
                    boolean ink = mask != null && y * TexturePackIO.SIZE + x < mask.length
                            && mask[y * TexturePackIO.SIZE + x];
                    pw.setArgb(x, y, ink ? argb : 0);
                }
            }
            return img;
        }

        private void redrawThumbs() {
            Color packBg = parseColor(palette.get("background"), Color.WHITE);
            for (Map.Entry<String, RowRefs> en : spriteRows.entrySet()) {
                String name = en.getKey();
                Canvas c = en.getValue().thumb;
                GraphicsContext gc = c.getGraphicsContext2D();
                double size = c.getWidth();
                gc.setImageSmoothing(false);
                gc.setFill(packBg);
                gc.fillRect(0, 0, size, size);
                Color tint = parseColor(palette.get(name), parseColor(palette.get("grid"), Color.BLACK));
                gc.drawImage(tintedMask(masks.get(name), tint), 2, 2, size - 4, size - 4);
                gc.setStroke(Color.color(ink.getRed(), ink.getGreen(), ink.getBlue(), 0.28));
                gc.setLineWidth(1);
                gc.strokeRect(0.5, 0.5, size - 1, size - 1);
            }
        }

        private void save() {
            if (errorLabel != null) {
                errorLabel.setVisible(false);
                errorLabel.setManaged(false);
            }
            try {
                if (packDir == null) throw new IOException("Texture pack folder is not available.");
                TexturePackIO.savePack(packDir, masks, palette);
            } catch (Exception ex) {
                if (errorLabel != null) {
                    errorLabel.setText("Could not save: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
                    errorLabel.setVisible(true);
                    errorLabel.setManaged(true);
                }
                if (statusLabel != null) statusLabel.setText("Save failed");
                dialog.getScene().getRoot().applyCss();
                dialog.getScene().getRoot().layout();
                return;
            }
            saved = true;
            dirty = false;
            dialog.close();
        }

        private void requestClose() {
            if (!dirty) {
                dialog.close();
                return;
            }
            int choice = UiKit.choiceDialog(dialog, "Unsaved changes",
                    "Save changes to \"" + packName + "\"?\nClosing without saving keeps the old pack files on disk.",
                    new String[]{"CANCEL", "DISCARD", "SAVE"},
                    new UiKit.ButtonKind[]{UiKit.ButtonKind.SECONDARY, UiKit.ButtonKind.DANGER, UiKit.ButtonKind.PRIMARY},
                    2, 0, theme);
            if (choice == 2) {
                save();
            } else if (choice == 1) {
                dirty = false;
                dialog.close();
            }
        }

        private String displayName(String name) {
            return name == null ? "" : name.toUpperCase(Locale.ROOT);
        }

        private Color parseColor(String hex, Color fallback) {
            try {
                return Color.web(TexturePackIO.normalizeHex(hex, null));
            } catch (Exception ex) {
                return fallback;
            }
        }

        private String toHex(Color c) {
            if (c == null) return "#000000";
            return String.format("#%02X%02X%02X",
                    (int) Math.round(c.getRed() * 255),
                    (int) Math.round(c.getGreen() * 255),
                    (int) Math.round(c.getBlue() * 255));
        }
    }
}
