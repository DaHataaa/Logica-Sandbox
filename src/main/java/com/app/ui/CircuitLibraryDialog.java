package com.app.ui;

import com.app.audio.AudioManager;
import com.app.circuit.CircuitBuses;
import com.app.circuit.CircuitDefinition;
import com.app.circuit.CircuitLibrary;
import com.app.circuit.CircuitRenderer;
import com.app.circuit.Port;
import com.app.circuit.Side;
import com.app.core.Direction;
import com.app.graphics.ColorConfig;
import com.app.graphics.SpriteManager;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Point2D;
import javafx.geometry.Pos;
import javafx.geometry.VPos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.event.EventTarget;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.Tooltip;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Единое окно «Библиотека схем» + мастер.
 *
 * Мастер v2: без списка портов. Большая схема (спрайты, выделение как в редакторе,
 * зум/панорама) + компактное интерактивное превью блока (inline-правка подписей,
 * перетаскивание портов, подсветка и линии соответствий).
 */
public class CircuitLibraryDialog {

    public static class Result {
        public final CircuitDefinition placed;

        public Result(CircuitDefinition placed) {
            this.placed = placed;
        }
    }

    private enum Mode { VIEW, EDIT }

    private static final int PORT_LABEL_MAX = 5;
    private static final int BLOCK_LABEL_MAX = 16;
    private static final int NAME_MAX = 32;
    private static final int DESCRIPTION_MAX = 300;
    private static final int UNDO_LIMIT = 60;

    // Размеры канвасов
    private static final double PW = 480, PH = 280; // превью блока
    private static final double SW = 950, SH = 440; // схема
    private static final double LINK_RADIUS = 90;
    private static final int FIELD_WIDTH = 720;
    private static final double LAYER_THUMB_W = 186, LAYER_THUMB_H = 52;
    private static final double LAYER_COLUMN_WIDTH = 214;

    private final ColorConfig colors;
    private Stage stage; // только для отдельного окна (F4 из редактора); null во встроенном режиме
    private boolean embedded = false;
    private Runnable onCloseCallback = null;
    private final CircuitDefinition snapshotDraft;
    private final boolean startCreate;
    private final String initialMessage;
    private final boolean initialError;
    private Result result;

    private final List<CircuitDefinition> library = new ArrayList<>();
    private CircuitDefinition selected;
    private Mode mode = Mode.VIEW;

    // ===== Каркас окна =====
    private StackPane rootStack;
    private BorderPane basePane;
    private Pane overlayPane;
    private Canvas linkCanvas;
    private TextField searchField;
    private VBox listBox;
    private Label statusLabel;

    // ===== Верх / низ правой части =====
    private Canvas previewCanvas;
    private VBox viewTopSide;
    private VBox editTopSide;
    private VBox viewBottom;
    private VBox editBottom;
    private Label viewTitleLabel;
    private Label viewMetaLabel;
    private TextField nameField;
    private TextArea descriptionArea;
    private Label viewDescriptionLabel;

    // Тулбар схемы (без кнопок назначения портов: только счётчик выделения и FIT)
    private Canvas schematicCanvas;
    private Label selectionLabel;
    private Button fitBtn;
    private Button saveBtn;
    private Button cancelBtn;
    private VBox layerCardsBox;
    private ScrollPane layerScroll;

    // ===== Состояние редактирования =====
    private boolean editingNew = false;
    private String baseId = "";
    private int snapW = 0, snapH = 0;
    /** Блоки слоя, который сейчас открыт в большой схеме. */
    private String[][] baseBlocks;
    private CircuitDefinition liveDef;
    private String editLabel = "";
    /** Слои схемы в порядке карточек: индекс 0 — всегда главный (порты на нём). */
    private final List<LayerData> editLayers = new ArrayList<>();
    private int hoverLayerIndex = -1;
    private final List<VBox> layerCardNodes = new ArrayList<>();
    private final List<Port> editPorts = new ArrayList<>();
    private final List<SchCell> schBlocks = new ArrayList<>();
    private EditSnapshot editBaseline;
    private final Deque<EditSnapshot> undoStack = new ArrayDeque<>();
    private final Deque<EditSnapshot> redoStack = new ArrayDeque<>();
    private final Map<String, WritableImage> spriteCache = new HashMap<>();

    // ===== Превью: геометрия и наведение =====
    private double pvCell = 1, pvOffX = 0, pvOffY = 0;
    private double pvFitCell = 1, pvZoom = 1, pvPanX = 0, pvPanY = 0;
    private CircuitDefinition pvCamDef = null;
    private boolean pvPanning = false;
    private boolean pvRmbCandidate = false;
    private double pvRmbStartX = 0, pvRmbStartY = 0;
    private double pvPanStartX = 0, pvPanStartY = 0, pvPanStartPanX = 0, pvPanStartPanY = 0;
    private int pvBW = 3, pvBH = 3;
    private int hoverPreviewPort = -1;
    private boolean hoverPreviewCenter = false;

    // ===== Схема: геометрия, зум/панорама, наведение =====
    private double schFitCell = 1, schZoom = 1, schPanX = 0, schPanY = 0;
    private double schCell = 1, schOffX = 0, schOffY = 0;
    private int hoverSchX = -1, hoverSchY = -1;

    // ===== Выделение в схеме (как в редакторе: E + движение мыши) =====
    private boolean eHeld = false;
    private int selStartX = 0, selStartY = 0, selEndX = 0, selEndY = 0;
    private final Set<Integer> selectedCells = new HashSet<>();

    // ===== Мышь в схеме =====
    private boolean schPressCandidate = false;
    private int schPressX = -1, schPressY = -1;
    // ПКМ: как в редакторе — протяжка панорамирует, короткий клик открывает контекстное меню
    private boolean rmbCandidate = false;
    private double rmbStartCanvasX = 0, rmbStartCanvasY = 0;
    private double rmbLastCanvasX = 0, rmbLastCanvasY = 0;
    private boolean schPanning = false;

    // ===== Перетаскивание порта в превью =====
    private double pvPressX = 0, pvPressY = 0;
    private int pvPressPort = -1;
    private int pvPressLabelPort = -1;
    private boolean pvPressCenter = false;
    private boolean pvPressMoved = false;
    private boolean draggingPort = false;
    private int dragCellX = -1, dragCellY = -1;
    private List<Port> dragOriginalPorts = null;
    private EditSnapshot dragUndoBase = null;
    private boolean dragForbidden = false;
    private Side dragForbiddenSide = null;

    // ===== Inline-редактор подписи =====
    private TextField inlineEditor;
    private boolean inlineIsPort = false;
    private int inlinePortIndex = -1;
    private EditSnapshot inlineOldState;
    private EditSnapshot nameFocusBase = null;
    private EditSnapshot descFocusBase = null;

    private double lastSceneX = -1, lastSceneY = -1;

    // ============================================================
    // Вспомогательные структуры
    // ============================================================

    private static final class LayerData {
        final String[][] blocks;
        boolean included;

        LayerData(String[][] blocks, boolean included) {
            this.blocks = blocks;
            this.included = included;
        }
    }

    private static final class LayerSnapshot {
        final String[][] blocks;
        final boolean included;

        LayerSnapshot(String[][] blocks, boolean included) {
            this.blocks = blocks;
            this.included = included;
        }
    }

    private static final class EditSnapshot {
        final String name;
        final String description;
        final String label;
        final List<Port> ports;
        final List<LayerSnapshot> layers;

        EditSnapshot(String name, String description, String label, List<Port> ports, List<LayerData> layers) {
            this.name = name == null ? "" : name;
            this.description = description == null ? "" : description;
            this.label = label == null ? "" : label;
            this.ports = new ArrayList<>();
            if (ports != null) for (Port p : ports) if (p != null) this.ports.add(p.copy());
            this.ports.sort(Comparator.comparingInt((Port p) -> p.side.ordinal()).thenComparingInt(p -> p.order));
            this.layers = new ArrayList<>();
            if (layers != null) {
                for (LayerData l : layers) this.layers.add(new LayerSnapshot(l.blocks, l.included));
            }
        }

        boolean sameAs(EditSnapshot o) {
            if (o == null) return false;
            if (!name.equals(o.name) || !description.equals(o.description) || !label.equals(o.label)) return false;
            if (layers.size() != o.layers.size()) return false;
            for (int i = 0; i < layers.size(); i++) {
                LayerSnapshot a = layers.get(i), b = o.layers.get(i);
                if (a.blocks != b.blocks || a.included != b.included) return false;
            }
            if (ports.size() != o.ports.size()) return false;
            for (int i = 0; i < ports.size(); i++) {
                Port a = ports.get(i), b = o.ports.get(i);
                if (a.x != b.x || a.y != b.y || a.kind != b.kind || a.side != b.side
                        || a.order != b.order || !a.label.equals(b.label)
                        || !Objects.equals(a.bus, b.bus) || a.bit != b.bit || a.noBus != b.noBus) return false;
            }
            return true;
        }
    }

    private static final class SchCell {
        final int x, y;
        final String block;
        final String name;
        final char dir;

        SchCell(int x, int y, String block, String name, char dir) {
            this.x = x;
            this.y = y;
            this.block = block;
            this.name = name;
            this.dir = dir;
        }
    }

    private CircuitLibraryDialog(CircuitDefinition snapshotDraft, boolean startCreate,
                                 String initialMessage, boolean initialError) {
        ColorConfig uiColors = UiKit.uiColors();
        this.colors = uiColors != null ? uiColors : SpriteManager.getInstance().getColors();
        this.snapshotDraft = snapshotDraft;
        this.startCreate = startCreate;
        this.initialMessage = initialMessage;
        this.initialError = initialError;
    }

    public static Result show(Stage owner, CircuitDefinition snapshotDraft, boolean startCreate,
                              String initialMessage, boolean initialError) {
        CircuitLibraryDialog d = new CircuitLibraryDialog(snapshotDraft, startCreate, initialMessage, initialError);
        d.build(owner);
        d.stage.showAndWait();
        return d.result;
    }

    /** Встроенная версия для хаба: без собственного окна, закрывается через onClose. */
    public static CircuitLibraryDialog createEmbedded(CircuitDefinition snapshotDraft, Runnable onClose) {
        CircuitLibraryDialog d = new CircuitLibraryDialog(snapshotDraft, false, null, false);
        d.buildUi(null, true, onClose);
        return d;
    }

    public Parent getRoot() {
        return rootStack;
    }

    public CircuitDefinition selectedCircuit() {
        return selected;
    }

    /** Выбрать схему по id (если есть в библиотеке). */
    public void selectCircuit(String id) {
        if (id == null || id.isEmpty()) return;
        for (CircuitDefinition d : library) {
            if (id.equals(d.id)) {
                if (mode == Mode.EDIT) exitEditMode();
                selectDef(d);
                return;
            }
        }
    }

    /** Закрыть окно/встроенный редактор (с проверкой несохранённых правок). */
    public void requestClose() {
        if (mode == Mode.EDIT) guardUnsaved(this::doClose);
        else doClose();
    }

    private void doClose() {
        if (stage != null) {
            stage.setOnCloseRequest(null);
            stage.close();
        } else if (onCloseCallback != null) {
            Runnable r = onCloseCallback;
            onCloseCallback = null;
            r.run();
        }
    }

    private Window ownerWindow() {
        if (stage != null) return stage;
        Scene sc = rootStack == null ? null : rootStack.getScene();
        return sc == null ? null : sc.getWindow();
    }

    private Scene rootScene() {
        return rootStack == null ? null : rootStack.getScene();
    }

    // ============================================================
    // Построение окна
    // ============================================================

    private void build(Stage owner) {
        buildUi(owner, false, null);
    }

    private void buildUi(Stage owner, boolean embed, Runnable onClose) {
        this.embedded = embed;
        this.onCloseCallback = onClose;
        if (!embed) {
            stage = new Stage();
            stage.initModality(Modality.APPLICATION_MODAL);
            if (owner != null) stage.initOwner(owner);
            stage.setTitle("Circuits — Logica-Sandbox");
            stage.setResizable(false);
            stage.setOnCloseRequest(e -> {
                if (mode == Mode.EDIT && isDirty()) {
                    e.consume();
                    guardUnsaved(this::forceClose);
                }
            });
        }

        library.clear();
        library.addAll(CircuitLibrary.loadAll());

        basePane = new BorderPane();
        basePane.setStyle("-fx-background-color: " + colors.getBackground() + ";");
        basePane.setTop(embed ? buildEmbeddedTitleBar()
                : UiKit.titleBar("CIRCUIT LIBRARY",
                "Compact integrated circuits — reusable snapshots of world areas", colors));
        basePane.setCenter(new HBox(buildLeftPanel(), buildRightPanel()));
        basePane.setBottom(buildStatusBar());

        linkCanvas = new Canvas();
        linkCanvas.setMouseTransparent(true);
        overlayPane = new Pane(linkCanvas);
        overlayPane.setPickOnBounds(false);

        rootStack = new StackPane(basePane, overlayPane);
        rootStack.setStyle("-fx-background-color: " + colors.getBackground() + ";");
        overlayPane.layoutBoundsProperty().addListener((o, a, b) -> {
            if (b.getWidth() > 0 && b.getHeight() > 0) {
                linkCanvas.setWidth(b.getWidth());
                linkCanvas.setHeight(b.getHeight());
                redrawOverlay();
            }
        });

        EventTarget target;
        if (!embed) {
            Scene scene = new Scene(rootStack, 1560, 920);
            AudioManager.installButtonSound(scene);
            target = scene;
            stage.setScene(scene);
        } else {
            target = rootStack;
        }
        target.addEventFilter(KeyEvent.KEY_PRESSED, this::onSceneKeyPressed);
        target.addEventFilter(KeyEvent.KEY_RELEASED, this::onSceneKeyReleased);
        target.addEventFilter(MouseEvent.MOUSE_MOVED, e -> {
            lastSceneX = e.getSceneX();
            lastSceneY = e.getSceneY();
            if (mode == Mode.EDIT) {
                if (eHeld) updateSelectionEndFromScene();
                redrawOverlay();
            }
        });
        target.addEventFilter(MouseEvent.MOUSE_DRAGGED, e -> {
            lastSceneX = e.getSceneX();
            lastSceneY = e.getSceneY();
            if (mode == Mode.EDIT) {
                if (eHeld) {
                    updateSelectionEndFromScene();
                    redrawSchematic();
                    redrawOverlay();
                }
            }
        });

        if (!library.isEmpty()) selected = library.get(0);
        setMode(Mode.VIEW);
        refreshViewTexts();
        refreshList();
        redrawPreview();

        if (startCreate && snapshotDraft != null) {
            openEditNewInternal();
        } else if (initialMessage != null && !initialMessage.isEmpty()) {
            setStatus(initialMessage, initialError);
        }

        if (!embed) stage.centerOnScreen();
        Platform.runLater(() -> {
            redrawPreview();
            redrawSchematic();
            redrawOverlay();
            if (embed && previewCanvas != null) previewCanvas.requestFocus();
        });
    }

    private HBox buildEmbeddedTitleBar() {
        Button back = UiKit.button("\u2190 BACK TO HUB", colors, UiKit.ButtonKind.SECONDARY);
        back.setOnAction(e -> requestClose());
        Label t = UiKit.label("CIRCUIT LIBRARY", Color.web(colors.getGrid()), 26, true);
        Label s = UiKit.label("Embedded circuit editor — reusable snapshots of world areas",
                Color.web(colors.getGrid(), 0.6), 12, false);
        VBox box = new VBox(2, t, s);
        HBox bar = new HBox(14, back, box, UiKit.spacer());
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(14, 22, 12, 22));
        bar.setStyle("-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + colors.getGrid() + "; -fx-border-width: 0 0 2 0;");
        return bar;
    }

    private VBox buildLeftPanel() {
        VBox left = new VBox(10);
        left.setPrefWidth(320);
        left.setMinWidth(320);
        left.setMaxWidth(320);
        left.setPadding(new Insets(16, 16, 14, 22));
        left.setStyle("-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + colors.getGrid() + "; -fx-border-width: 0 2 0 0;");

        searchField = UiKit.field(colors, "", 40);
        searchField.setPromptText("Search circuits...");
        searchField.textProperty().addListener((o, a, b) -> refreshList());

        listBox = new VBox(8);
        listBox.setPadding(new Insets(2, 4, 6, 0));
        ScrollPane listScroll = UiKit.scroll(colors);
        listScroll.setContent(listBox);
        listScroll.setPrefHeight(440);
        VBox.setVgrow(listScroll, Priority.ALWAYS);
        // ПКМ по пустому месту списка — создание схемы из выделения
        listScroll.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.SECONDARY) {
                showLibraryEmptyMenu(e.getScreenX(), e.getScreenY());
                e.consume();
            }
        });

        Label hint = UiKit.label(embedded
                        ? "Right-click - actions\nDouble-click - edit circuit"
                        : "Right-click - actions\nDouble-click - place",
                Color.web(colors.getGrid(), 0.58), 11, false);
        hint.setWrapText(true);
        hint.setLineSpacing(2);
        hint.setPadding(new Insets(2, 2, 0, 2));

        left.getChildren().addAll(searchField, listScroll, hint);
        return left;
    }

    private void showLibraryEmptyMenu(double screenX, double screenY) {
        if (embedded) return;
        List<ContextMenuPopup.Item> items = new ArrayList<>();
        if (snapshotDraft != null) {
            items.add(new ContextMenuPopup.Item("NEW FROM SELECTION",
                    () -> inViewMode(this::openEditNewInternal)));
        } else {
            items.add(ContextMenuPopup.Item.info("NEW FROM SELECTION"));
            items.add(new ContextMenuPopup.Item("Select an area in the editor first (E + drag)", null, false));
        }
        Window ow = ownerWindow();
        if (ow != null) ContextMenuPopup.show(ow, screenX, screenY, items);
    }

    /** Выполнить действие в режиме просмотра; из редактора — с проверкой несохранённых правок. */
    private void inViewMode(Runnable action) {
        if (action == null) return;
        if (mode == Mode.EDIT) {
            guardUnsaved(() -> {
                exitEditMode();
                action.run();
            });
        } else {
            action.run();
        }
    }

    private VBox buildRightPanel() {
        VBox right = new VBox(8);
        right.setPadding(new Insets(12, 22, 10, 22));
        HBox.setHgrow(right, Priority.ALWAYS);

        // ===== Превью блока (всегда на одном месте) =====
        previewCanvas = new Canvas(PW, PH);
        previewCanvas.setFocusTraversable(true);
        previewCanvas.setOnMouseMoved(this::onPreviewMouseMoved);
        previewCanvas.setOnMouseExited(e -> {
            if (mode != Mode.EDIT || draggingPort) return;
            if (hoverPreviewPort != -1 || hoverPreviewCenter) {
                hoverPreviewPort = -1;
                hoverPreviewCenter = false;
                previewCanvas.setCursor(Cursor.DEFAULT);
                refreshHoverVisuals();
            }
        });
        previewCanvas.setOnMousePressed(this::onPreviewMousePressed);
        previewCanvas.setOnMouseDragged(this::onPreviewMouseDragged);
        previewCanvas.setOnMouseReleased(this::onPreviewMouseReleased);
        previewCanvas.setOnScroll(this::onPreviewScroll);

        StackPane previewCard = new StackPane(previewCanvas);
        previewCard.setStyle(UiKit.cardStyle(colors));
        previewCard.setPadding(new Insets(6));
        previewCard.setMinSize(PW + 12, PH + 12);
        previewCard.setPrefSize(PW + 12, PH + 12);
        previewCard.setMaxSize(PW + 12, PH + 12);

        Button pvFitBtn = UiKit.smallButton("FIT", colors, UiKit.ButtonKind.SECONDARY);
        pvFitBtn.setTooltip(new Tooltip("Reset preview zoom and pan"));
        pvFitBtn.setOnAction(e -> {
            resetPreviewView();
            CircuitDefinition def = mode == Mode.EDIT ? liveDef : selected;
            if (def != null) {
                layoutPreview(def);
                redrawPreview();
                redrawOverlay();
            }
        });
        Button pvBitsBtn = UiKit.smallButton("BITS", colors, UiKit.ButtonKind.SECONDARY);
        pvBitsBtn.setTooltip(new Tooltip("Expand/collapse bus bit numbers"));
        pvBitsBtn.setOnAction(e -> {
            CircuitDefinition def = mode == Mode.EDIT ? liveDef : selected;
            if (def == null) return;
            def.busNumbersExpanded = !def.busNumbersExpanded;
            closeInlineEditor(true);
            redrawPreview();
            redrawOverlay();
        });
        HBox pvTools = new HBox(4, pvBitsBtn, pvFitBtn);
        pvTools.setAlignment(Pos.TOP_RIGHT);
        pvTools.setMaxSize(javafx.scene.layout.Region.USE_PREF_SIZE, javafx.scene.layout.Region.USE_PREF_SIZE);
        pvTools.setPickOnBounds(false);
        StackPane.setAlignment(pvTools, Pos.TOP_RIGHT);
        StackPane.setMargin(pvTools, new Insets(6, 6, 0, 0));
        previewCard.getChildren().add(pvTools);

        Label pvHint = UiKit.label("Wheel - zoom · RMB drag - pan · Click port - label/bus",
                Color.web(colors.getGrid(), 0.52), 10.5, false);
        VBox previewCol = new VBox(4, previewCard, pvHint);
        previewCol.setMinWidth(PW + 12);
        previewCol.setPrefWidth(PW + 12);
        previewCol.setMaxWidth(PW + 12);

        // ===== Правая колонка верхнего ряда =====
        viewTopSide = buildViewTopSide();
        editTopSide = buildEditTopSide();
        StackPane topSideHost = new StackPane(viewTopSide, editTopSide);
        topSideHost.setAlignment(Pos.TOP_LEFT);
        HBox.setHgrow(topSideHost, Priority.ALWAYS);
        topSideHost.setPrefWidth(420);

        HBox topRow = new HBox(14, previewCol, topSideHost);
        topRow.setAlignment(Pos.TOP_LEFT);

        // ===== Нижняя часть: просмотр / редактирование =====
        viewBottom = buildViewBottom();
        editBottom = buildEditBottom();
        StackPane bottomArea = new StackPane(viewBottom, editBottom);
        bottomArea.setAlignment(Pos.TOP_LEFT);
        VBox.setVgrow(bottomArea, Priority.ALWAYS);

        right.getChildren().addAll(topRow, bottomArea);
        return right;
    }

    private VBox buildViewTopSide() {
        viewTitleLabel = UiKit.label("", Color.web(colors.getGrid()), 24, true);
        viewMetaLabel = UiKit.label("", Color.web(colors.getGrid(), 0.66), 12, true);
        viewTitleLabel.setWrapText(true);
        viewTitleLabel.setMaxWidth(FIELD_WIDTH);
        Label hint = UiKit.label(embedded
                        ? "Double-click — edit circuit   ·   Right-click — edit, duplicate, delete"
                        : "Double-click — place   ·   Right-click — edit, duplicate, delete",
                Color.web(colors.getGrid(), 0.58), 11.5, false);
        hint.setWrapText(true);
        hint.setMaxWidth(FIELD_WIDTH);

        VBox box = new VBox(7, viewTitleLabel, viewMetaLabel, hint);
        box.setAlignment(Pos.TOP_LEFT);
        box.setPadding(new Insets(8, 0, 0, 0));
        return box;
    }

    private VBox buildEditTopSide() {
        nameField = UiKit.field(colors, "", NAME_MAX);
        nameField.setPromptText("e.g. Half Adder");
        nameField.setPrefWidth(FIELD_WIDTH);
        nameField.setMaxWidth(FIELD_WIDTH);
        nameField.focusedProperty().addListener((o, was, now) -> {
            if (now) {
                nameFocusBase = captureState();
            } else if (nameFocusBase != null) {
                if (mode == Mode.EDIT) pushUndo(nameFocusBase);
                nameFocusBase = null;
            }
        });
        nameField.textProperty().addListener((o, a, b) -> {
            if (mode == Mode.EDIT) refreshLiveDef();
        });

        descriptionArea = new TextArea();
        descriptionArea.setPromptText("What does this circuit do?");
        descriptionArea.setWrapText(true);
        descriptionArea.setPrefWidth(FIELD_WIDTH);
        descriptionArea.setMaxWidth(FIELD_WIDTH);
        descriptionArea.setPrefHeight(116);
        descriptionArea.setMaxHeight(116);
        styleDescriptionArea(false);
        descriptionArea.focusedProperty().addListener((o, was, now) -> {
            styleDescriptionArea(now);
            if (now) {
                descFocusBase = captureState();
            } else if (descFocusBase != null) {
                if (mode == Mode.EDIT) pushUndo(descFocusBase);
                descFocusBase = null;
            }
        });
        descriptionArea.textProperty().addListener((o, a, b) -> {
            if (b != null && b.length() > DESCRIPTION_MAX) {
                String cut = b.substring(0, DESCRIPTION_MAX);
                descriptionArea.setText(cut);
                descriptionArea.positionCaret(cut.length());
                return;
            }
            if (mode == Mode.EDIT) refreshLiveDef();
        });

        VBox box = new VBox(4, UiKit.caption("NAME", colors), nameField,
                UiKit.caption("DESCRIPTION", colors), descriptionArea);
        box.setAlignment(Pos.TOP_LEFT);
        return box;
    }

    private void styleDescriptionArea(boolean focused) {
        String border = focused ? colors.getSignalOn() : colors.getGrid();
        descriptionArea.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 12px;"
                + "-fx-control-inner-background: " + colors.getBackground() + ";"
                + "-fx-text-fill: " + colors.getGrid() + ";"
                + "-fx-highlight-fill: " + colors.getSignalOn() + ";"
                + "-fx-highlight-text-fill: " + colors.getBackground() + ";"
                + "-fx-prompt-text-fill: " + UiKit.rgba(Color.web(colors.getGrid()), 0.42) + ";"
                + "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: 2; -fx-border-radius: 4;"
                + "-fx-background-radius: 4; -fx-padding: 2;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
        Node content = descriptionArea.lookup(".content");
        if (content != null) {
            content.setStyle("-fx-background-color: " + colors.getBackground() + "; -fx-background-radius: 2;");
        }
    }

    private VBox buildViewBottom() {
        VBox card = new VBox(8);
        card.setStyle(UiKit.cardStyle(colors));
        card.setPadding(new Insets(14, 16, 14, 16));
        card.setPrefWidth(1120);
        card.setMaxWidth(Double.MAX_VALUE);

        viewDescriptionLabel = UiKit.label("", Color.web(colors.getGrid()), 13, false);
        viewDescriptionLabel.setWrapText(true);
        viewDescriptionLabel.setMaxWidth(Double.MAX_VALUE);
        viewDescriptionLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);

        card.getChildren().addAll(UiKit.caption("DESCRIPTION", colors), viewDescriptionLabel);
        VBox box = new VBox(card);
        box.setAlignment(Pos.TOP_LEFT);
        box.setFillWidth(true);
        return box;
    }

    private VBox buildEditBottom() {
        VBox box = new VBox(6);

        // Тулбар схемы: только название, счётчик выделения и FIT.
        // SET IN / SET OUT / CLEAR PORTS — клавиши I / O / R и ПКМ-меню по выделению.
        Label schCaption = UiKit.caption("SCHEMATIC", colors);
        selectionLabel = UiKit.label("", Color.web(colors.getGrid(), 0.62), 11, true);
        fitBtn = UiKit.smallButton("FIT", colors, UiKit.ButtonKind.SECONDARY);
        fitBtn.setTooltip(new Tooltip("Fit schematic to the window"));
        fitBtn.setOnAction(e -> fitSchematicView());
        HBox toolbar = new HBox(8, schCaption, selectionLabel, UiKit.spacer(), fitBtn);
        toolbar.setAlignment(Pos.CENTER_LEFT);

        // Схема
        schematicCanvas = new Canvas(SW, SH);
        schematicCanvas.setFocusTraversable(true);
        schematicCanvas.setOnMouseMoved(this::onSchematicMouseMoved);
        schematicCanvas.setOnMouseExited(e -> {
            if (mode != Mode.EDIT || draggingPort || schPanning) return;
            if (hoverSchX != -1 || hoverSchY != -1) {
                hoverSchX = -1;
                hoverSchY = -1;
                refreshHoverVisuals();
            }
        });
        schematicCanvas.setOnMousePressed(this::onSchematicMousePressed);
        schematicCanvas.setOnMouseDragged(this::onSchematicMouseDragged);
        schematicCanvas.setOnMouseReleased(this::onSchematicMouseReleased);
        schematicCanvas.setOnScroll(this::onSchematicScroll);

        StackPane schCard = new StackPane(schematicCanvas);
        schCard.setStyle(UiKit.cardStyle(colors));
        schCard.setPadding(new Insets(3));
        schCard.setMinSize(SW + 10, SH + 8);
        schCard.setPrefSize(SW + 10, SH + 8);
        schCard.setMaxSize(SW + 10, SH + 8);

        // Колонка мини-окошечек слоёв справа от схемы
        layerCardsBox = new VBox(6);
        layerCardsBox.setPadding(new Insets(1, 0, 1, 0));
        layerCardsBox.setStyle("-fx-background-color: transparent;");
        layerScroll = UiKit.scroll(colors);
        layerScroll.setContent(layerCardsBox);
        layerScroll.setFitToWidth(true);
        layerScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        layerScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        layerScroll.setPrefWidth(LAYER_COLUMN_WIDTH);
        layerScroll.setMinWidth(LAYER_COLUMN_WIDTH);
        layerScroll.setMaxWidth(LAYER_COLUMN_WIDTH);
        layerScroll.setPrefHeight(SH + 8);
        layerScroll.setMinHeight(SH + 8);

        HBox mainRow = new HBox(12, schCard, layerScroll);
        mainRow.setAlignment(Pos.TOP_LEFT);

        saveBtn = UiKit.button("SAVE", colors, UiKit.ButtonKind.PRIMARY);
        cancelBtn = UiKit.button("CANCEL", colors, UiKit.ButtonKind.SECONDARY);
        saveBtn.setOnAction(e -> saveEdit());
        cancelBtn.setOnAction(e -> guardUnsaved(this::exitEditMode));
        HBox btnRow = new HBox(10, saveBtn, cancelBtn);
        btnRow.setAlignment(Pos.CENTER_RIGHT);

        box.getChildren().addAll(toolbar, mainRow, btnRow);
        return box;
    }

    private HBox buildStatusBar() {
        statusLabel = UiKit.label("", Color.web(colors.getGrid()), 12, true);
        HBox bar = new HBox(statusLabel);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(8, 22, 8, 22));
        bar.setStyle("-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + colors.getGrid() + "; -fx-border-width: 2 0 0 0;");
        return bar;
    }

    // ============================================================
    // Режимы, статус, guard
    // ============================================================

    private void setMode(Mode m) {
        mode = m;
        boolean view = (m == Mode.VIEW);
        if (view) {
            closeInlineEditor(false);
            clearSelHover();
        }
        viewTopSide.setVisible(view);
        viewTopSide.setManaged(view);
        editTopSide.setVisible(!view);
        editTopSide.setManaged(!view);
        viewBottom.setVisible(view);
        viewBottom.setManaged(view);
        editBottom.setVisible(!view);
        editBottom.setManaged(!view);
        if (layerScroll != null) {
            layerScroll.setVisible(!view);
            layerScroll.setManaged(!view);
        }
        refreshList();
        updateSelectionUi();
        redrawPreview();
        redrawSchematic();
        redrawOverlay();
    }

    private void setStatus(String text, boolean error) {
        if (statusLabel == null) return;
        statusLabel.setText(text == null ? "" : text);
        statusLabel.setTextFill(Color.web(error ? colors.getPower() : colors.getGrid()));
    }

    private void forceClose() {
        doClose();
    }

    private boolean isDirty() {
        if (mode != Mode.EDIT || editBaseline == null) return false;
        return !captureState().sameAs(editBaseline);
    }

    private void guardUnsaved(Runnable action) {
        if (mode != Mode.EDIT || !isDirty()) {
            action.run();
            return;
        }
        ButtonType save = new ButtonType("SAVE", ButtonBar.ButtonData.YES);
        ButtonType discard = new ButtonType("DISCARD", ButtonBar.ButtonData.NO);
        ButtonType cancel = new ButtonType("CANCEL", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, "", save, discard, cancel);
        Window ow = ownerWindow();
        if (ow != null) alert.initOwner(ow);
        alert.initModality(Modality.APPLICATION_MODAL);
        alert.setTitle("Unsaved changes");
        alert.setHeaderText("Save changes to \"" + displayEditName() + "\"?");
        alert.setContentText("Your port assignments and labels will be lost if you discard them.");
        alert.getDialogPane().setStyle("-fx-background-color: " + colors.getBackground()
                + "; -fx-font-family: 'Monospaced';");
        alert.setOnShown(ev -> {
            Node header = alert.getDialogPane().lookup(".header-panel");
            if (header != null) {
                header.setStyle("-fx-background-color: " + colors.getSignalOn() + ";");
            }
            for (Node n : alert.getDialogPane().lookupAll(".button")) {
                if (n instanceof Button) {
                    Button b = (Button) n;
                    b.setStyle(UiKit.fontCss(12, true)
                            + "-fx-min-width: 0; -fx-min-height: 32; -fx-pref-height: 32;"
                            + "-fx-background-insets: 0; -fx-cursor: hand;");
                }
            }
        });
        Optional<ButtonType> r = alert.showAndWait();
        if (r.isEmpty() || r.get() == cancel) return;
        if (r.get() == save) {
            if (!saveEdit()) return;
        }
        action.run();
    }

    private String displayEditName() {
        String n = nameField == null || nameField.getText() == null ? "" : nameField.getText().trim();
        return n.isEmpty() ? "untitled circuit" : n;
    }

    // ============================================================
    // Список библиотеки (левая панель)
    // ============================================================

    private void refreshList() {
        if (listBox == null) return;
        listBox.getChildren().clear();
        String q = searchField == null ? "" : searchField.getText().trim().toLowerCase(Locale.ROOT);
        int shown = 0;
        for (CircuitDefinition d : library) {
            String nm = d.name == null ? "" : d.name;
            if (!q.isEmpty() && !nm.toLowerCase(Locale.ROOT).contains(q)) continue;
            listBox.getChildren().add(buildListRow(d));
            shown++;
        }
        if (shown == 0) {
            Label empty = UiKit.label(library.isEmpty()
                            ? "No circuits yet.\nRight-click here to create one from a selection."
                            : "Nothing matches the search.",
                    Color.web(colors.getGrid(), 0.52), 12, false);
            empty.setWrapText(true);
            empty.setPadding(new Insets(18, 6, 6, 4));
            empty.setLineSpacing(2);
            listBox.getChildren().add(empty);
        }
    }

    private boolean isRowSelected(CircuitDefinition d) {
        return selected != null && d != null && selected.id != null && selected.id.equals(d.id);
    }

    private HBox buildListRow(CircuitDefinition d) {
        boolean isSelected = isRowSelected(d);
        Canvas thumb = new Canvas(92, 42);
        drawThumb(thumb, d);

        String nm = d.name == null || d.name.isEmpty() ? "(unnamed)" : d.name;
        Label nameLbl = UiKit.label(nm, Color.web(colors.getGrid()), 13.5, true);
        nameLbl.setMaxWidth(148);
        String meta = d.getBlockWidth() + "×" + d.getBlockHeight() + " · "
                + d.countKind(Port.Kind.IN) + " IN · " + d.countKind(Port.Kind.OUT) + " OUT";
        if (d.getLayerCount() > 1) meta += " · " + d.getLayerCount() + " LAYERS";
        Label metaLbl = UiKit.label(meta, Color.web(colors.getGrid(), 0.58), 10, false);

        VBox textCol = new VBox(2, nameLbl, metaLbl);
        String desc = d.description == null ? "" : d.description.trim().replaceAll("\\s+", " ");
        if (!desc.isEmpty()) {
            Label descLbl = UiKit.label(desc, Color.web(colors.getGrid(), 0.48), 10, false);
            descLbl.setMaxWidth(148);
            textCol.getChildren().add(descLbl);
        }
        textCol.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(textCol, Priority.ALWAYS);

        HBox row = new HBox(9, thumb, textCol);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(6, 8, 6, 6));
        row.setUserData(d);
        applyRowStyle(row, isSelected, false);
        Tooltip.install(row, new Tooltip(embedded
                ? "Double-click — edit circuit\nRight-click — edit, duplicate, delete"
                : "Double-click — place\nRight-click — edit, duplicate, delete"));

        row.setOnMouseEntered(e -> {
            applyRowStyle(row, isRowSelected(d), true);
            row.setCursor(Cursor.HAND);
        });
        row.setOnMouseExited(e -> {
            applyRowStyle(row, isRowSelected(d), false);
            row.setCursor(Cursor.DEFAULT);
        });
        row.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY) {
                if (mode == Mode.VIEW) {
                    if (e.getClickCount() >= 2) {
                        placeDef(d);
                    } else if (!isRowSelected(d)) {
                        selectDef(d);
                    }
                } else {
                    guardUnsaved(() -> {
                        exitEditMode();
                        selected = d;
                        refreshViewTexts();
                        refreshList();
                        redrawPreview();
                    });
                }
            } else if (e.getButton() == MouseButton.SECONDARY) {
                e.consume();
                if (mode == Mode.VIEW && !isRowSelected(d)) {
                    selectDef(d);
                }
                showCircuitContextMenu(d, e.getScreenX(), e.getScreenY());
            }
        });
        return row;
    }

    private void showCircuitContextMenu(CircuitDefinition d, double screenX, double screenY) {
        if (d == null) return;
        String nm = d.name == null || d.name.isEmpty() ? "UNTITLED" : d.name;
        List<ContextMenuPopup.Item> items = new ArrayList<>();
        items.add(ContextMenuPopup.Item.info(nm.toUpperCase(Locale.ROOT)));
        if (embedded) {
            items.add(new ContextMenuPopup.Item("EDIT", () -> editDef(d)));
            items.add(new ContextMenuPopup.Item("DUPLICATE", () -> inViewMode(() -> duplicateDef(d))));
        } else {
            items.add(new ContextMenuPopup.Item("PLACE", () -> inViewMode(() -> placeDef(d))));
            items.add(new ContextMenuPopup.Item("EDIT", () -> editDef(d)));
            items.add(new ContextMenuPopup.Item("DUPLICATE", () -> inViewMode(() -> duplicateDef(d))));
        }
        items.add(new ContextMenuPopup.Item("", null, false));
        items.add(ContextMenuPopup.Item.confirm("DELETE", "CONFIRM DELETE?", () -> inViewMode(() -> deleteCircuit(d))));
        Window ow = ownerWindow();
        if (ow != null) ContextMenuPopup.show(ow, screenX, screenY, items);
    }

    private void placeDef(CircuitDefinition d) {
        if (d == null || mode != Mode.VIEW) return;
        if (embedded) {
            editDef(d);
            return;
        }
        selected = d;
        result = new Result(d);
        doClose();
    }

    private void editDef(CircuitDefinition d) {
        if (d == null) return;
        if (mode == Mode.EDIT) {
            guardUnsaved(() -> {
                exitEditMode();
                openEditExisting(d);
            });
        } else {
            openEditExisting(d);
        }
    }

    private void applyRowStyle(HBox row, boolean selected, boolean hover) {
        String bg = UiKit.toHex(Color.web(colors.getBackground()).interpolate(Color.web(colors.getGrid()),
                selected ? 0.045 : hover ? 0.06 : 0.03));
        String border = selected ? colors.getSignalOn() : hover ? colors.getGrid() : "transparent";
        double bw = selected ? 2.5 : 1.5;
        row.setStyle("-fx-background-color: " + bg + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: " + bw + ";"
                + "-fx-border-radius: 7; -fx-background-radius: 7;");
    }

    private void drawThumb(Canvas canvas, CircuitDefinition def) {
        GraphicsContext gc = canvas.getGraphicsContext2D();
        double cw = canvas.getWidth();
        double ch = canvas.getHeight();
        gc.clearRect(0, 0, cw, ch);
        gc.setFill(Color.web(colors.getBackground()));
        gc.fillRect(0, 0, cw, ch);
        if (def == null) return;
        double cell = CircuitRenderer.fitCellSize(def, cw - 8, ch - 6, 14);
        int bw = def.getBlockWidth();
        int bh = def.getBlockHeight();
        double ox = (cw - bw * cell) / 2.0;
        double oy = (ch - bh * cell) / 2.0;
        CircuitRenderer.render(gc, def, 0, ox, oy, cell, null, null, 0, false);
    }

    private void selectDef(CircuitDefinition d) {
        selected = d;
        refreshViewTexts();
        refreshRowSelectionStyles();
        redrawPreview();
    }

    /** Обновляет только подсветку карточек, не пересоздавая строки (чтобы не ломать двойной клик). */
    private void refreshRowSelectionStyles() {
        if (listBox == null) return;
        for (Node n : listBox.getChildren()) {
            if (n instanceof HBox && n.getUserData() instanceof CircuitDefinition) {
                HBox row = (HBox) n;
                CircuitDefinition item = (CircuitDefinition) n.getUserData();
                applyRowStyle(row, isRowSelected(item), row.isHover());
            }
        }
    }

    private void duplicateDef(CircuitDefinition d) {
        if (d == null || mode != Mode.VIEW) return;
        CircuitDefinition copy = d.copy();
        copy.id = CircuitLibrary.newId();
        copy.name = uniqueCopyName(d.name == null ? "Circuit" : d.name);
        if (CircuitLibrary.save(copy)) {
            library.clear();
            library.addAll(CircuitLibrary.loadAll());
            CircuitDefinition saved = null;
            for (CircuitDefinition x : library) if (x.id.equals(copy.id)) { saved = x; break; }
            refreshList();
            selectDef(saved != null ? saved : copy);
            setStatus("Duplicated as \"" + copy.name + "\".", false);
        } else {
            setStatus("Failed to save the copy.", true);
        }
    }

    private String uniqueCopyName(String base) {
        String candidate = base + " (copy)";
        int n = 2;
        while (nameExists(candidate, null)) {
            candidate = base + " (copy " + n + ")";
            n++;
        }
        return candidate;
    }

    private boolean nameExists(String name, String exceptId) {
        for (CircuitDefinition d : library) {
            if (exceptId != null && exceptId.equals(d.id)) continue;
            if (d.name != null && d.name.equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    private void deleteCircuit(CircuitDefinition d) {
        if (d == null || d.id == null || mode != Mode.VIEW) return;
        String nm = d.name;
        String id = d.id;
        if (CircuitLibrary.delete(id)) {
            library.clear();
            library.addAll(CircuitLibrary.loadAll());
            selected = library.isEmpty() ? null : library.get(0);
            refreshViewTexts();
            refreshList();
            redrawPreview();
            setStatus("Deleted \"" + nm + "\" from the library. Placed circuits on maps keep working.", false);
        } else {
            setStatus("Failed to delete the circuit file.", true);
        }
    }
    // ============================================================
    // Просмотр: тексты и распиновка
    // ============================================================

    private void refreshViewTexts() {
        if (viewTitleLabel == null) return;
        CircuitDefinition def = selected;
        if (def == null) {
            viewTitleLabel.setText("No circuit selected");
            viewMetaLabel.setText("");
            if (viewDescriptionLabel != null) {
                viewDescriptionLabel.setText("");
                viewDescriptionLabel.setTextFill(Color.web(colors.getGrid(), 0.45));
            }
            return;
        }
        String nm = def.name == null || def.name.isEmpty() ? "(unnamed)" : def.name;
        viewTitleLabel.setText(nm);
        String meta = def.getBlockWidth() + " × " + def.getBlockHeight() + " cells"
                + "   ·   " + def.countKind(Port.Kind.IN) + " IN"
                + "   ·   " + def.countKind(Port.Kind.OUT) + " OUT";
        viewMetaLabel.setText(meta);
        if (viewDescriptionLabel != null) {
            String desc = def.description == null ? "" : def.description.trim();
            if (desc.isEmpty()) {
                viewDescriptionLabel.setText("No description.");
                viewDescriptionLabel.setTextFill(Color.web(colors.getGrid(), 0.42));
            } else {
                viewDescriptionLabel.setText(desc);
                viewDescriptionLabel.setTextFill(Color.web(colors.getGrid(), 0.9));
            }
        }
    }

    // ============================================================
    // Редактирование: вход/выход/сохранение
    // ============================================================

    private void openEditNewInternal() {
        if (snapshotDraft == null) {
            setStatus("Select an area in the editor (E + drag) first — circuits can only be created from a selection.", true);
            return;
        }
        CircuitDefinition draft = snapshotDraft.copy();
        draft.id = "";
        draft.name = "";
        draft.label = "";
        draft.description = "";
        draft.ports = new ArrayList<>();
        draft.invalidateGeometry();
        startEditFromDef(draft, true);
        setStatus("", false);
        Platform.runLater(nameField::requestFocus);
    }

    private void openEditExisting(CircuitDefinition source) {
        startEditFromDef(source.copy(), false);
        setStatus("", false);
    }

    private void startEditFromDef(CircuitDefinition source, boolean isNew) {
        closeInlineEditor(false);
        clearSelHover();
        eHeld = false;
        schPressCandidate = false;
        rmbCandidate = false;
        schPanning = false;
        draggingPort = false;
        dragForbidden = false;
        dragForbiddenSide = null;
        dragOriginalPorts = null;
        dragUndoBase = null;

        editingNew = isNew;
        baseId = source.id == null ? "" : source.id;
        snapW = Math.max(1, source.width);
        snapH = Math.max(1, source.height);
        editLayers.clear();
        int layerCount = source.getLayerCount();
        for (int l = 0; l < layerCount; l++) {
            editLayers.add(new LayerData(normalizeLayerBlocks(source.getLayerBlocks(l)), true));
        }
        baseBlocks = editLayers.get(0).blocks;
        editPorts.clear();
        if (!isNew && source.ports != null) {
            for (Port p : source.ports) if (p != null) editPorts.add(p.copy());
        }
        normalizeOrders(editPorts);
        editLabel = isNew ? "" : (source.label == null ? "" : source.label);
        schZoom = 1;
        schPanX = 0;
        schPanY = 0;

        undoStack.clear();
        redoStack.clear();
        spriteCache.clear();

        liveDef = new CircuitDefinition();
        liveDef.format = 1;
        liveDef.id = baseId;
        liveDef.width = snapW;
        liveDef.height = snapH;
        liveDef.blocks = baseBlocks;
        nameField.setText(isNew ? "" : (source.name == null ? "" : source.name));
        if (descriptionArea != null) {
            descriptionArea.setText(isNew ? "" : (source.description == null ? "" : source.description));
        }
        descFocusBase = null;
        refreshLiveDef();
        rebuildSchBlocks();
        editBaseline = captureState();

        setMode(Mode.EDIT);
        rebuildLayerCards();
        refreshHoverVisuals();
        updateSelectionUi();
        Platform.runLater(() -> {
            if (isNew) nameField.requestFocus();
            else schematicCanvas.requestFocus();
        });
    }

    private String[][] normalizeLayerBlocks(String[][] src) {
        String[][] out = new String[snapH][snapW];
        for (int y = 0; y < snapH; y++) {
            for (int x = 0; x < snapW; x++) {
                String b = (src != null && y < src.length && src[y] != null && x < src[y].length)
                        ? src[y][x] : "0";
                out[y][x] = (b == null || b.isEmpty()) ? "0" : b;
            }
        }
        return out;
    }

    private void exitEditMode() {
        closeInlineEditor(false);
        clearSelHover();
        eHeld = false;
        draggingPort = false;
        dragForbidden = false;
        dragForbiddenSide = null;
        dragOriginalPorts = null;
        dragUndoBase = null;
        schPressCandidate = false;
        rmbCandidate = false;
        schPanning = false;
        editingNew = false;
        baseId = "";
        baseBlocks = null;
        liveDef = null;
        editLayers.clear();
        editPorts.clear();
        schBlocks.clear();
        undoStack.clear();
        redoStack.clear();
        editBaseline = null;
        nameFocusBase = null;
        descFocusBase = null;
        setMode(Mode.VIEW);
        rebuildLayerCards();
        refreshViewTexts();
        redrawPreview();
    }

    private void rebuildSchBlocks() {
        schBlocks.clear();
        for (int y = 0; y < snapH; y++) {
            for (int x = 0; x < snapW; x++) {
                String b = baseBlocks[y][x];
                if (b == null || b.equals("0")) continue;
                String name = CircuitRenderer.blockName(b);
                if (name.equals("0")) continue;
                char dir = CircuitRenderer.blockDirChar(b);
                schBlocks.add(new SchCell(x, y, b, name, dir));
            }
        }
    }

    // ============================================================
    // Слои схемы: карточки-окошки, главный слой, просмотр слоёв
    // ============================================================

    private void rebuildLayerCards() {
        if (layerCardsBox == null) return;
        layerCardsBox.getChildren().clear();
        layerCardNodes.clear();
        hoverLayerIndex = -1;
        if (mode != Mode.EDIT) return;
        for (int i = 0; i < editLayers.size(); i++) {
            VBox card = buildLayerCard(i);
            layerCardNodes.add(card);
            layerCardsBox.getChildren().add(card);
        }
    }

    private VBox buildLayerCard(int index) {
        LayerData ld = editLayers.get(index);
        boolean isMain = index == 0;

        Canvas thumb = new Canvas(LAYER_THUMB_W, LAYER_THUMB_H);
        drawLayerThumb(thumb, ld.blocks, ld.included ? 1.0 : 0.38);
        StackPane thumbPane = new StackPane(thumb);
        thumbPane.setPrefSize(LAYER_THUMB_W, LAYER_THUMB_H);
        thumbPane.setMinSize(LAYER_THUMB_W, LAYER_THUMB_H);
        thumbPane.setMaxSize(LAYER_THUMB_W, LAYER_THUMB_H);
        thumbPane.setStyle("-fx-background-color: " + colors.getBackground() + ";");

        Label nameLbl = UiKit.label("LAYER " + (index + 1),
                Color.web(colors.getGrid(), ld.included ? 0.85 : 0.45), 10.5, true);
        HBox bottom = new HBox(4);
        bottom.setAlignment(Pos.CENTER_LEFT);
        bottom.setPrefHeight(20);

        if (isMain) {
            Label badge = new Label("MAIN · PORTS");
            badge.setStyle(UiKit.fontCss(9, true)
                    + "-fx-background-color: " + colors.getSignalOn() + ";"
                    + "-fx-text-fill: " + colors.getBackground() + ";"
                    + "-fx-background-radius: 3; -fx-padding: 2 5 2 5;");
            bottom.getChildren().addAll(nameLbl, UiKit.spacer(), badge);
        } else if (!ld.included) {
            Label off = new Label("OFF");
            off.setStyle(UiKit.fontCss(9, true)
                    + "-fx-background-color: transparent;"
                    + "-fx-text-fill: " + colors.getPower() + ";"
                    + "-fx-border-color: " + colors.getPower() + "; -fx-border-width: 1;"
                    + "-fx-border-radius: 3; -fx-background-radius: 3; -fx-padding: 1 5 1 5;");
            bottom.getChildren().addAll(nameLbl, UiKit.spacer(), off);
        } else {
            bottom.getChildren().add(nameLbl);
        }

        VBox card = new VBox(3, thumbPane, bottom);
        card.setPadding(new Insets(4));
        card.setMaxWidth(Double.MAX_VALUE);
        card.setAlignment(Pos.TOP_LEFT);
        Tooltip.install(card, new Tooltip(
                "E — include in logic · D — exclude from logic\nRight-click — set as MAIN / include / exclude"));

        card.setOnMouseEntered(e -> {
            if (hoverLayerIndex != index) {
                hoverLayerIndex = index;
                updateLayerCardStyles();
            }
        });
        card.setOnMouseExited(e -> {
            if (hoverLayerIndex == index) {
                hoverLayerIndex = -1;
                updateLayerCardStyles();
            }
        });
        card.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.SECONDARY) {
                e.consume();
                showLayerContextMenu(index, e.getScreenX(), e.getScreenY());
            }
        });
        applyLayerCardStyle(card, index);
        return card;
    }

    private void applyLayerCardStyle(VBox card, int index) {
        if (index < 0 || index >= editLayers.size()) return;
        LayerData ld = editLayers.get(index);
        boolean isMain = index == 0;
        boolean hovered = index == hoverLayerIndex;
        String border;
        double bw;
        if (hovered) {
            border = colors.getBridge();
            bw = 2.5;
        } else if (isMain) {
            border = colors.getSignalOn();
            bw = 2.0;
        } else {
            border = ld.included ? colors.getGrid() : UiKit.rgba(Color.web(colors.getGrid()), 0.45);
            bw = 1.5;
        }
        card.setStyle("-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: " + bw + ";"
                + "-fx-border-radius: 6; -fx-background-radius: 6;"
                + (!ld.included ? "-fx-opacity: 0.8;" : ""));
    }

    private void updateLayerCardStyles() {
        int n = Math.min(layerCardNodes.size(), editLayers.size());
        for (int i = 0; i < n; i++) applyLayerCardStyle(layerCardNodes.get(i), i);
    }

    private void showLayerContextMenu(int index, double screenX, double screenY) {
        if (index < 0 || index >= editLayers.size()) return;
        List<ContextMenuPopup.Item> items = new ArrayList<>();
        if (index == 0) {
            items.add(ContextMenuPopup.Item.info("MAIN LAYER · PORTS"));
            items.add(ContextMenuPopup.Item.info("MAIN LAYER CAN'T BE EXCLUDED"));
        } else {
            LayerData ld = editLayers.get(index);
            items.add(ContextMenuPopup.Item.info("LAYER " + (index + 1)));
            if (editPorts.isEmpty()) {
                items.add(new ContextMenuPopup.Item("SET AS MAIN (PORTS)", () -> setMainLayer(index)));
            } else {
                items.add(ContextMenuPopup.Item.confirm("SET AS MAIN (PORTS)", "CLEAR PORTS & SET MAIN?",
                        () -> setMainLayer(index)));
            }
            if (ld.included) {
                items.add(new ContextMenuPopup.Item("EXCLUDE FROM LOGIC  (D)", () -> excludeLayer(index)));
            } else {
                items.add(new ContextMenuPopup.Item("INCLUDE IN LOGIC  (E)", () -> includeLayer(index)));
            }
        }
        Window ow = ownerWindow();
        if (ow != null) ContextMenuPopup.show(ow, screenX, screenY, items);
    }

    /** E по наведённой карточке: слой начинает участвовать в логике схемы. */
    private void includeLayer(int index) {
        if (mode != Mode.EDIT || index < 0 || index >= editLayers.size()) return;
        LayerData ld = editLayers.get(index);
        if (ld.included) {
            setStatus("Layer " + (index + 1) + " is already in logic.", false);
            return;
        }
        EditSnapshot before = captureState();
        ld.included = true;
        pushUndo(before);
        refreshLiveDef();
        rebuildLayerCards();
        setStatus("Layer " + (index + 1) + " included in logic.", false);
    }

    /** D по наведённой карточке: слой убирается из логики (главный слой выключить нельзя). */
    private void excludeLayer(int index) {
        if (mode != Mode.EDIT || index < 0 || index >= editLayers.size()) return;
        if (index == 0) {
            setStatus("MAIN layer can't be excluded — set another layer as MAIN first.", true);
            return;
        }
        LayerData ld = editLayers.get(index);
        if (!ld.included) {
            setStatus("Layer " + (index + 1) + " is already excluded.", false);
            return;
        }
        EditSnapshot before = captureState();
        ld.included = false;
        pushUndo(before);
        refreshLiveDef();
        rebuildLayerCards();
        setStatus("Layer " + (index + 1) + " excluded from logic.", false);
    }

    private void drawLayerThumb(Canvas canvas, String[][] blocks, double alpha) {
        GraphicsContext gc = canvas.getGraphicsContext2D();
        double cw = canvas.getWidth(), ch = canvas.getHeight();
        gc.clearRect(0, 0, cw, ch);
        gc.setFill(Color.web(colors.getBackground()));
        gc.fillRect(0, 0, cw, ch);
        if (blocks == null || snapW <= 0 || snapH <= 0) return;

        double cell = Math.min((cw - 6.0) / snapW, (ch - 6.0) / snapH);
        if (cell < 0.4) cell = 0.4;
        double ox = (cw - snapW * cell) / 2.0;
        double oy = (ch - snapH * cell) / 2.0;
        boolean any = false;
        gc.save();
        try {
            gc.setGlobalAlpha(alpha);
            for (int y = 0; y < snapH; y++) {
                for (int x = 0; x < snapW; x++) {
                    String b = (y < blocks.length && blocks[y] != null && x < blocks[y].length) ? blocks[y][x] : "0";
                    if (b == null || b.equals("0")) continue;
                    String name = CircuitRenderer.blockName(b);
                    if (name.equals("0")) continue;
                    any = true;
                    Color col;
                    try {
                        col = Color.web(colors.getColorForBlock(name));
                    } catch (Exception ex) {
                        col = Color.web(colors.getGrid());
                    }
                    gc.setFill(col);
                    double s = Math.max(1.1, cell);
                    gc.fillRect(ox + x * cell, oy + y * cell, s, s);
                }
            }
            if (!any) {
                gc.setFill(Color.web(colors.getGrid(), 0.35));
                gc.setFont(Font.font("Monospaced", FontWeight.BOLD, 9));
                gc.setTextAlign(TextAlignment.CENTER);
                gc.setTextBaseline(VPos.CENTER);
                gc.fillText("empty", cw / 2, ch / 2);
            }
        } finally {
            gc.restore();
        }
    }

    private void setMainLayer(int index) {
        if (mode != Mode.EDIT || index <= 0 || index >= editLayers.size()) return;
        EditSnapshot before = captureState();
        LayerData chosen = editLayers.remove(index);
        chosen.included = true;
        editLayers.add(0, chosen);
        boolean hadPorts = !editPorts.isEmpty();
        editPorts.clear();
        baseBlocks = editLayers.get(0).blocks;
        selectedCells.clear();
        hoverSchX = -1;
        hoverSchY = -1;
        hoverPreviewPort = -1;
        hoverPreviewCenter = false;
        eHeld = false;
        rebuildSchBlocks();
        pushUndo(before);
        refreshLiveDef();
        updateSelectionUi();
        rebuildLayerCards();
        refreshEditAfterChange();
        if (schematicCanvas != null) schematicCanvas.requestFocus();
        setStatus("Layer " + (index + 1) + " is now MAIN (Layer 1)" + (hadPorts ? ". Ports cleared." : "."), false);
    }

    private void refreshLiveDef() {
        if (liveDef == null) return;
        if (baseBlocks != null && snapW > 0 && snapH > 0) {
            CircuitBuses.apply(editPorts, baseBlocks, snapW, snapH);
        }
        liveDef.name = nameField == null || nameField.getText() == null ? "" : nameField.getText();
        liveDef.description = descriptionArea == null || descriptionArea.getText() == null ? "" : descriptionArea.getText();
        liveDef.label = editLabel == null ? "" : editLabel;
        liveDef.ports = new ArrayList<>();
        for (Port p : editPorts) liveDef.ports.add(p.copy());
        if (!editLayers.isEmpty()) {
            liveDef.blocks = editLayers.get(0).blocks;
            List<LayerData> extra = new ArrayList<>();
            for (int i = 1; i < editLayers.size(); i++) {
                LayerData ld = editLayers.get(i);
                if (ld.included) extra.add(ld);
            }
            liveDef.layerCount = 1 + extra.size();
            liveDef.extraLayers = new String[extra.size()][][];
            for (int i = 0; i < extra.size(); i++) liveDef.extraLayers[i] = extra.get(i).blocks;
        }
        liveDef.invalidateGeometry();
    }

    private boolean saveEdit() {
        if (mode != Mode.EDIT || liveDef == null) return false;
        closeInlineEditor(true);
        refreshLiveDef();

        String name = nameField.getText() == null ? "" : nameField.getText().trim();
        if (name.isEmpty()) {
            setStatus("Name is required.", true);
            Platform.runLater(nameField::requestFocus);
            return false;
        }
        String exceptId = editingNew ? null : baseId;
        if (nameExists(name, exceptId)) {
            setStatus("A circuit named \"" + name + "\" already exists in the library.", true);
            Platform.runLater(nameField::requestFocus);
            return false;
        }
        if (editPorts.isEmpty()) {
            setStatus("Assign at least one arrow as an IN or OUT port.", true);
            return false;
        }
        normalizeOrders(editPorts);
        for (Port p : editPorts) {
            p.label = p.label == null ? "" : p.label.trim();
            if (p.label.length() > PORT_LABEL_MAX) p.label = p.label.substring(0, PORT_LABEL_MAX);
            p.bus = p.bus == null ? "" : p.bus.trim();
            if (p.bus.length() > PORT_LABEL_MAX) p.bus = p.bus.substring(0, PORT_LABEL_MAX);
        }

        String description = descriptionArea == null || descriptionArea.getText() == null ? "" : descriptionArea.getText().trim();
        if (description.length() > DESCRIPTION_MAX) description = description.substring(0, DESCRIPTION_MAX);

        CircuitDefinition def = liveDef.copy();
        def.id = (editingNew || baseId == null || baseId.isEmpty()) ? CircuitLibrary.newId() : baseId;
        def.name = name;
        def.description = description;
        def.label = editLabel == null ? "" : editLabel.trim();
        def.ports = new ArrayList<>();
        for (Port p : editPorts) def.ports.add(p.copy());
        def.invalidateGeometry();

        if (!CircuitLibrary.save(def)) {
            setStatus("Failed to save the circuit to disk.", true);
            return false;
        }

        String savedId = def.id;
        library.clear();
        library.addAll(CircuitLibrary.loadAll());
        CircuitDefinition saved = null;
        for (CircuitDefinition d : library) if (savedId.equals(d.id)) { saved = d; break; }

        closeInlineEditor(false);
        clearSelHover();
        eHeld = false;
        draggingPort = false;
        editingNew = false;
        baseId = "";
        baseBlocks = null;
        liveDef = null;
        editLayers.clear();
        editPorts.clear();
        schBlocks.clear();
        undoStack.clear();
        redoStack.clear();
        editBaseline = null;
        nameFocusBase = null;
        descFocusBase = null;

        selected = saved != null ? saved : def;
        refreshViewTexts();
        setMode(Mode.VIEW);
        rebuildLayerCards();
        refreshList();
        redrawPreview();
        setStatus("Saved \"" + def.name + "\" to the library.", false);
        return true;
    }

    // ============================================================
    // Undo / Redo
    // ============================================================

    private EditSnapshot captureState() {
        String name = nameField == null || nameField.getText() == null ? "" : nameField.getText();
        String desc = descriptionArea == null || descriptionArea.getText() == null ? "" : descriptionArea.getText();
        return new EditSnapshot(name, desc, editLabel, editPorts, editLayers);
    }

    private void pushUndo(EditSnapshot before) {
        if (before == null) return;
        EditSnapshot now = captureState();
        if (before.sameAs(now)) return;
        undoStack.push(before);
        while (undoStack.size() > UNDO_LIMIT) undoStack.removeLast();
        redoStack.clear();
    }

    private void undo() {
        if (mode != Mode.EDIT) return;
        closeInlineEditor(true);
        if (undoStack.isEmpty()) {
            setStatus("Nothing to undo.", false);
            return;
        }
        redoStack.push(captureState());
        restoreState(undoStack.pop());
        setStatus("Undo.", false);
    }

    private void redo() {
        if (mode != Mode.EDIT) return;
        closeInlineEditor(true);
        if (redoStack.isEmpty()) {
            setStatus("Nothing to redo.", false);
            return;
        }
        undoStack.push(captureState());
        restoreState(redoStack.pop());
        setStatus("Redo.", false);
    }

    private void restoreState(EditSnapshot s) {
        closeInlineEditor(false);
        hoverPreviewPort = -1;
        hoverPreviewCenter = false;
        draggingPort = false;
        dragForbidden = false;
        dragForbiddenSide = null;
        dragOriginalPorts = null;
        dragUndoBase = null;
        nameFocusBase = null;
        descFocusBase = null;
        if (nameField != null) nameField.setText(s.name);
        if (descriptionArea != null) descriptionArea.setText(s.description);
        editLabel = s.label;
        editPorts.clear();
        for (Port p : s.ports) editPorts.add(p.copy());
        normalizeOrders(editPorts);
        if (!s.layers.isEmpty()) {
            editLayers.clear();
            for (LayerSnapshot ls : s.layers) editLayers.add(new LayerData(ls.blocks, ls.included));
            baseBlocks = editLayers.get(0).blocks;
            rebuildSchBlocks();
        }
        refreshLiveDef();
        rebuildLayerCards();
        refreshEditAfterChange();
    }

    /** Обновляет всё после изменения портов/подписей (без записи в undo). */
    private void refreshEditAfterChange() {
        if (mode != Mode.EDIT) return;
        refreshLiveDef();
        hoverPreviewPort = -1;
        hoverPreviewCenter = false;
        redrawPreview();
        redrawSchematic();
        redrawOverlay();
        updateSelectionUi();
    }

    // ============================================================
    // Клавиатура диалога
    // ============================================================

    private boolean isTextInputFocused() {
        Scene sc = rootScene();
        return sc != null && sc.getFocusOwner() instanceof javafx.scene.control.TextInputControl;
    }

    private void onSceneKeyPressed(KeyEvent e) {
        if (isTextInputFocused()) return;
        KeyCode code = e.getCode();

        if (mode != Mode.EDIT) {
            if (code == KeyCode.ESCAPE) {
                requestClose();
                e.consume();
            }
            return;
        }

        if (e.isControlDown()) {
            if (code == KeyCode.Z) {
                if (e.isShiftDown()) redo();
                else undo();
                e.consume();
            } else if (code == KeyCode.Y) {
                redo();
                e.consume();
            } else if (code == KeyCode.S) {
                saveEdit();
                e.consume();
            }
            return;
        }
        if (e.isAltDown() || e.isMetaDown()) return;

        switch (code) {
            case E:
                if (hoverLayerIndex >= 0 && hoverLayerIndex < editLayers.size()) {
                    includeLayer(hoverLayerIndex);
                } else if (!eHeld) {
                    startSelectionByE();
                }
                e.consume();
                break;
            case I:
                assignByKeyOrHover(Port.Kind.IN);
                e.consume();
                break;
            case O:
                assignByKeyOrHover(Port.Kind.OUT);
                e.consume();
                break;
            case R:
            case DELETE:
            case BACK_SPACE:
                clearByKeyOrHover();
                e.consume();
                break;
            case D:
                if (hoverLayerIndex >= 0 && hoverLayerIndex < editLayers.size()) {
                    excludeLayer(hoverLayerIndex);
                } else {
                    clearSelection("Selection cleared.");
                }
                e.consume();
                break;
            case ESCAPE:
                if (eHeld) {
                    eHeld = false;
                    selStartX = selEndX;
                    selStartY = selEndY;
                    redrawSchematic();
                    updateSelectionUi();
                } else if (!selectedCells.isEmpty()) {
                    clearSelection("Selection cleared.");
                } else {
                    guardUnsaved(this::exitEditMode);
                }
                e.consume();
                break;
            default:
                break;
        }
    }

    private void onSceneKeyReleased(KeyEvent e) {
        if (mode != Mode.EDIT) return;
        if (e.getCode() == KeyCode.E && eHeld) {
            eHeld = false;
            finishSelectionRect();
            e.consume();
        }
    }

    /** Стрелка под курсором: сначала порт в превью, затем клетка схемы. */
    private int[] hoveredArrowCell() {
        if (hoverPreviewPort >= 0 && hoverPreviewPort < editPorts.size()) {
            Port p = editPorts.get(hoverPreviewPort);
            return new int[]{p.x, p.y};
        }
        if (hoverSchX >= 0 && hoverSchY >= 0 && isPortCandidate(hoverSchX, hoverSchY)) {
            return new int[]{hoverSchX, hoverSchY};
        }
        return null;
    }

    /** I / O: по выделению, а если его нет — по стрелке под курсором. */
    private void assignByKeyOrHover(Port.Kind kind) {
        if (mode != Mode.EDIT) return;
        if (!selectedCells.isEmpty()) {
            assignSelection(kind);
            return;
        }
        // Наведение на порт в превью — порт главного слоя, редактируем его напрямую
        if (hoverPreviewPort >= 0 && hoverPreviewPort < editPorts.size()) {
            Port p = editPorts.get(hoverPreviewPort);
            applyKindToCells(java.util.Collections.singletonList(p.y * snapW + p.x), kind, false);
            return;
        }
        int[] cell = hoveredArrowCell();
        if (cell == null) {
            setStatus("Hover an arrow, bridge or getter in the schematic (or select them first).", false);
            return;
        }
        applyKindToCells(java.util.Collections.singletonList(cell[1] * snapW + cell[0]), kind, false);
    }

    /** R / Delete: снять порты с выделения или с блока под курсором. */
    private void clearByKeyOrHover() {
        if (mode != Mode.EDIT) return;
        if (!selectedCells.isEmpty()) {
            clearSelectedPorts();
            return;
        }
        if (hoverPreviewPort >= 0 && hoverPreviewPort < editPorts.size()) {
            Port p = editPorts.get(hoverPreviewPort);
            clearPortsFromCells(java.util.Collections.singletonList(p.y * snapW + p.x));
            return;
        }
        int[] cell = hoveredArrowCell();
        if (cell == null) {
            setStatus("Hover an arrow, bridge or getter in the schematic (or select them first).", false);
            return;
        }
        clearPortsFromCells(java.util.Collections.singletonList(cell[1] * snapW + cell[0]));
    }

    // ============================================================
    // Выделение в схеме
    // ============================================================

    private void startSelectionByE() {
        if (schematicCanvas == null) return;
        Point2D p = schematicCanvas.sceneToLocal(lastSceneX, lastSceneY);
        if (!schematicCanvas.contains(p) && !(p.getX() >= 0 && p.getY() >= 0 && p.getX() <= SW && p.getY() <= SH)) {
            setStatus("Move the mouse over the schematic, then hold E and drag to select arrows.", false);
            return;
        }
        int[] cell = cellAtSch(p.getX(), p.getY());
        if (cell == null) {
            setStatus("Move the mouse over the schematic, then hold E and drag to select arrows.", false);
            return;
        }
        selectSchAndRequestFocus();
        eHeld = true;
        selStartX = cell[0];
        selStartY = cell[1];
        selEndX = cell[0];
        selEndY = cell[1];
        selectedCells.clear();
        hoverPreviewPort = -1;
        hoverPreviewCenter = false;
        schematicCanvas.setCursor(Cursor.CROSSHAIR);
        updateSelectionUi();
        redrawSchematic();
        redrawPreview();
        redrawOverlay();
    }

    private void selectSchAndRequestFocus() {
        if (schematicCanvas != null) schematicCanvas.requestFocus();
    }

    private void updateSelectionEndFromScene() {
        Point2D p = schematicCanvas.sceneToLocal(lastSceneX, lastSceneY);
        int[] cell = cellAtSch(p.getX(), p.getY());
        int cx, cy;
        if (cell != null) {
            cx = cell[0];
            cy = cell[1];
        } else {
            cx = (int) Math.floor((p.getX() - schOffX) / Math.max(0.0001, schCell));
            cy = (int) Math.floor((p.getY() - schOffY) / Math.max(0.0001, schCell));
            cx = Math.max(0, Math.min(snapW - 1, cx));
            cy = Math.max(0, Math.min(snapH - 1, cy));
        }
        if (cx != selEndX || cy != selEndY) {
            selEndX = cx;
            selEndY = cy;
            redrawSchematic();
        }
    }

    private void finishSelectionRect() {
        int x1 = Math.min(selStartX, selEndX);
        int x2 = Math.max(selStartX, selEndX);
        int y1 = Math.min(selStartY, selEndY);
        int y2 = Math.max(selStartY, selEndY);
        selectedCells.clear();
        int arrows = 0;
        int ports = 0;
        for (int y = y1; y <= y2; y++) {
            for (int x = x1; x <= x2; x++) {
                if (!isPortCandidate(x, y)) continue;
                selectedCells.add(y * snapW + x);
                arrows++;
                if (findPortIndexAt(x, y) >= 0) ports++;
            }
        }
        schematicCanvas.setCursor(Cursor.DEFAULT);
        updateSelectionUi();
        redrawSchematic();
        redrawPreview();
        redrawOverlay();
        if (arrows == 0) {
            setStatus("No arrow / bridge / getter blocks in the selected area.", false);
        } else {
            setStatus("Selected " + arrows + " block" + (arrows == 1 ? "" : "s")
                    + " (" + ports + " port" + (ports == 1 ? "" : "s") + ").", false);
        }
    }

    private void clearSelection(String message) {
        if (selectedCells.isEmpty()) return;
        selectedCells.clear();
        updateSelectionUi();
        redrawSchematic();
        redrawPreview();
        redrawOverlay();
        setStatus(message == null ? "" : message, false);
    }

    private void clearSelHover() {
        selectedCells.clear();
        hoverPreviewPort = -1;
        hoverPreviewCenter = false;
        hoverSchX = -1;
        hoverSchY = -1;
        eHeld = false;
        if (schematicCanvas != null) schematicCanvas.setCursor(Cursor.DEFAULT);
        if (previewCanvas != null) previewCanvas.setCursor(Cursor.DEFAULT);
    }

    private void updateSelectionUi() {
        if (selectionLabel == null) return;
        if (selectedCells.isEmpty()) {
            selectionLabel.setText(eHeld ? "selecting…" : "");
        } else {
            int ports = 0;
            for (int idx : selectedCells) {
                if (findPortIndexAt(idx % snapW, idx / snapW) >= 0) ports++;
            }
            selectionLabel.setText("selected: " + selectedCells.size() + " block"
                    + (selectedCells.size() == 1 ? "" : "s") + " · " + ports + " port" + (ports == 1 ? "" : "s"));
        }
    }

    // ============================================================
    // Логика портов
    // ============================================================

    private void normalizeOrders(List<Port> list) {
        for (Side s : Side.values()) {
            List<Port> side = new ArrayList<>();
            for (Port p : list) if (p.side == s) side.add(p);
            side.sort(Comparator.comparingInt(p -> p.order));
            for (int i = 0; i < side.size(); i++) side.get(i).order = i;
        }
    }

    private int countOnSide(Side s, Port exclude) {
        int n = 0;
        for (Port p : editPorts) if (p != exclude && p.side == s) n++;
        return n;
    }

    private boolean hasKindOnSideExcluding(Side s, Port.Kind kind, Port exclude) {
        for (Port p : editPorts) {
            if (p != exclude && p.side == s && p.kind == kind) return true;
        }
        return false;
    }

    private int findPortIndexAt(int x, int y) {
        for (int i = 0; i < editPorts.size(); i++) {
            Port p = editPorts.get(i);
            if (p.x == x && p.y == y) return i;
        }
        return -1;
    }

    /** Блоки, которые могут быть портами: arrow, bridge и getter. */
    private boolean isPortCandidate(int x, int y) {
        if (baseBlocks == null || x < 0 || y < 0 || x >= snapW || y >= snapH) return false;
        String b = baseBlocks[y][x];
        if (b == null) return false;
        String n = CircuitRenderer.blockName(b);
        return n.equals("arrow") || n.equals("bridge") || n.equals("getter");
    }

    private char arrowDirAt(int x, int y) {
        if (baseBlocks == null || x < 0 || y < 0 || x >= snapW || y >= snapH) return 'u';
        return CircuitRenderer.blockDirChar(baseBlocks[y][x]);
    }

    /**
     * Сторона по смыслу стрелки: вертикальная стрелка -> TOP/BOTTOM, горизонтальная -> LEFT/RIGHT.
     * Вход: сторона напротив направления стрелки; выход: сторона по направлению стрелки.
     */
    private Side flowSideFor(char dir, Port.Kind kind) {
        if (kind == Port.Kind.IN) {
            switch (dir) {
                case 'u': return Side.BOTTOM;
                case 'r': return Side.LEFT;
                case 'd': return Side.TOP;
                default: return Side.RIGHT; // 'l'
            }
        } else {
            switch (dir) {
                case 'u': return Side.TOP;
                case 'r': return Side.RIGHT;
                case 'd': return Side.BOTTOM;
                default: return Side.LEFT; // 'l'
            }
        }
    }

    private int distanceToSide(int cx, int cy, Side s) {
        switch (s) {
            case TOP: return cy;
            case RIGHT: return snapW - 1 - cx;
            case BOTTOM: return snapH - 1 - cy;
            default: return cx;
        }
    }

    /** Итоговая сторона: приоритетная по направлению стрелки, иначе ближайшая свободная. null — свободных нет. */
    private Side resolveSideFor(int cx, int cy, char dir, Port.Kind kind, Port exclude) {
        Side preferred = flowSideFor(dir, kind);
        Port.Kind opp = Port.opposite(kind);
        if (!hasKindOnSideExcluding(preferred, opp, exclude)) return preferred;
        List<Side> others = new ArrayList<>(Arrays.asList(Side.values()));
        others.remove(preferred);
        others.sort(Comparator.comparingInt(s -> distanceToSide(cx, cy, s)));
        for (Side s : others) {
            if (!hasKindOnSideExcluding(s, opp, exclude)) return s;
        }
        return null;
    }

    private void assignSelection(Port.Kind kind) {
        if (mode != Mode.EDIT) return;
        if (selectedCells.isEmpty()) {
            setStatus("Nothing selected: hold E on the schematic and drag over arrows first.", false);
            return;
        }
        List<Integer> cells = new ArrayList<>(selectedCells);
        cells.sort((a, b) -> {
            int ay = a / snapW, by = b / snapW;
            if (ay != by) return Integer.compare(ay, by);
            return Integer.compare(a % snapW, b % snapW);
        });
        applyKindToCells(cells, kind, true);
    }

    private void applyKindToCells(Collection<Integer> cells, Port.Kind kind, boolean fromSelection) {
        EditSnapshot before = captureState();
        hoverPreviewPort = -1;
        hoverPreviewCenter = false;
        int changed = 0, skipped = 0;
        for (int cellIdx : cells) {
            int cx = cellIdx % snapW;
            int cy = cellIdx / snapW;
            if (!isPortCandidate(cx, cy)) continue;
            int pi = findPortIndexAt(cx, cy);
            if (pi < 0) {
                Side side = resolveSideFor(cx, cy, arrowDirAt(cx, cy), kind, null);
                if (side == null) {
                    skipped++;
                    continue;
                }
                Port p = new Port(cx, cy, kind, side, countOnSide(side, null), "");
                editPorts.add(p);
                changed++;
            } else {
                Port p = editPorts.get(pi);
                if (p.kind == kind) continue;
                Port.Kind oldKind = p.kind;
                p.kind = kind;
                if (hasKindOnSideExcluding(p.side, oldKind, p)) {
                    Side ns = resolveSideFor(cx, cy, arrowDirAt(cx, cy), kind, p);
                    if (ns == null) {
                        p.kind = oldKind;
                        skipped++;
                        continue;
                    }
                    p.side = ns;
                }
                p.order = countOnSide(p.side, p);
                changed++;
            }
        }
        normalizeOrders(editPorts);
        if (changed > 0) pushUndo(before);
        refreshEditAfterChange();

        String kindName = kind == Port.Kind.IN ? "IN" : "OUT";
        if (changed == 0 && skipped == 0) {
            setStatus("Selected arrows are already " + kindName + ".", false);
        } else if (skipped > 0) {
            setStatus("Set " + changed + " port" + (changed == 1 ? "" : "s") + " as " + kindName
                    + ". Skipped " + skipped + ": no side free of " + (kind == Port.Kind.IN ? "outputs" : "inputs") + ".", true);
        } else {
            setStatus("Set " + changed + " port" + (changed == 1 ? "" : "s") + " as " + kindName + ".", false);
        }
    }

    private void clearSelectedPorts() {
        if (mode != Mode.EDIT) return;
        if (selectedCells.isEmpty()) {
            setStatus("Nothing selected: hold E on the schematic and drag over arrows first.", false);
            return;
        }
        clearPortsFromCells(selectedCells);
    }

    private void clearPortsFromCells(Collection<Integer> cells) {
        EditSnapshot before = captureState();
        hoverPreviewPort = -1;
        hoverPreviewCenter = false;
        int removed = 0;
        for (int idx : new ArrayList<>(cells)) {
            int pi = findPortIndexAt(idx % snapW, idx / snapW);
            if (pi >= 0) {
                editPorts.remove(pi);
                removed++;
            }
        }
        normalizeOrders(editPorts);
        if (removed > 0) pushUndo(before);
        refreshEditAfterChange();
        if (removed == 0) setStatus("No ports on the selected arrows.", false);
        else setStatus("Removed " + removed + " port" + (removed == 1 ? "" : "s") + ".", false);
    }

    /** Одиночный клик по стрелке в схеме: нет порта -> IN, IN -> OUT, OUT -> нет. */
    private void cyclePortAtCell(int cx, int cy) {
        if (!isPortCandidate(cx, cy)) return;
        int pi = findPortIndexAt(cx, cy);
        EditSnapshot before = captureState();
        hoverPreviewPort = -1;
        hoverPreviewCenter = false;
        boolean changed = false;
        String msg = "";
        boolean error = false;
        char dir = arrowDirAt(cx, cy);
        if (pi < 0) {
            Side side = resolveSideFor(cx, cy, dir, Port.Kind.IN, null);
            if (side == null) {
                msg = "Cannot add IN: every side already has OUT ports. Clear a side first.";
                error = true;
            } else {
                Port p = new Port(cx, cy, Port.Kind.IN, side, countOnSide(side, null), "");
                editPorts.add(p);
                changed = true;
                msg = "Added IN port on " + sideName(side) + ". Click again for OUT, once more to remove.";
            }
        } else {
            Port p = editPorts.get(pi);
            if (p.kind == Port.Kind.IN) {
                Port.Kind oldKind = Port.Kind.IN;
                p.kind = Port.Kind.OUT;
                if (hasKindOnSideExcluding(p.side, oldKind, p)) {
                    Side ns = resolveSideFor(cx, cy, dir, Port.Kind.OUT, p);
                    if (ns == null) {
                        p.kind = oldKind;
                        msg = "Cannot switch to OUT: every other side already has IN ports. Clear a side first.";
                        error = true;
                    } else {
                        p.side = ns;
                    }
                }
                if (!error) {
                    p.order = countOnSide(p.side, p);
                    changed = true;
                    msg = "Port switched to OUT (" + sideName(p.side) + ").";
                }
            } else {
                editPorts.remove(pi);
                changed = true;
                msg = "Port removed.";
            }
        }
        normalizeOrders(editPorts);
        if (changed) pushUndo(before);
        refreshEditAfterChange();
        setStatus(msg, error);
    }

    private void removePortAt(int cx, int cy) {
        int pi = findPortIndexAt(cx, cy);
        if (pi < 0) return;
        EditSnapshot before = captureState();
        Port removed = editPorts.remove(pi);
        normalizeOrders(editPorts);
        pushUndo(before);
        refreshEditAfterChange();
        setStatus("Removed port " + portDisplayName(removed) + ".", false);
    }

    private void splitBus(Port p) {
        if (p == null || !p.isBusPort()) return;
        EditSnapshot before = captureState();
        String busName = p.bus;
        for (Port q : editPorts) {
            if (q.isBusPort() && busName.equals(q.bus)) {
                q.noBus = true;
                String lbl = busName + q.bit;
                if (lbl.length() > PORT_LABEL_MAX) lbl = lbl.substring(lbl.length() - PORT_LABEL_MAX);
                q.label = lbl;
                q.bus = "";
                q.bit = -1;
            }
        }
        pushUndo(before);
        refreshEditAfterChange();
        setStatus("Bus split into single ports. Click a port to rename it.", false);
    }

    private void joinAutoBus() {
        EditSnapshot before = captureState();
        boolean changed = false;
        for (Port q : editPorts) {
            if (q.noBus) { q.noBus = false; changed = true; }
        }
        if (!changed) return;
        pushUndo(before);
        refreshEditAfterChange();
        boolean anyBus = false;
        for (Port q : editPorts) if (q.isBusPort()) { anyBus = true; break; }
        setStatus(anyBus ? "Auto bus grouping enabled." : "No matching collinear ports for a bus.", !anyBus);
    }

    private String portDisplayName(Port p) {
        if (p == null) return "";
        if (p.isBusPort()) return "\"" + p.bus + "[" + p.bit + "]\"";
        String l = p.label == null ? "" : p.label.trim();
        if (!l.isEmpty()) return "\"" + l + "\"";
        int idx = editPorts.indexOf(p);
        return "(unnamed" + (idx >= 0 ? " #" + (idx + 1) : "") + ")";
    }

    private static String sideName(Side s) {
        switch (s) {
            case TOP: return "TOP";
            case RIGHT: return "RIGHT";
            case BOTTOM: return "BOTTOM";
            default: return "LEFT";
        }
    }

    // ============================================================
    // Превью: отрисовка, наведение, перетаскивание, inline-подписи
    // ============================================================

    private void layoutPreview(CircuitDefinition def) {
        pvBW = Math.max(1, def.getBlockWidth());
        pvBH = Math.max(1, def.getBlockHeight());
        double fit = Math.min((PW - 16.0) / pvBW, (PH - 16.0) / pvBH);
        if (fit > 52) fit = 52;
        if (fit < 0.8) fit = 0.8;
        pvFitCell = fit;
        pvCell = fit * pvZoom;
        double maxPanX = Math.max(PW / 2.0, pvBW * pvCell / 2.0 + 24.0);
        double maxPanY = Math.max(PH / 2.0, pvBH * pvCell / 2.0 + 24.0);
        if (pvPanX > maxPanX) pvPanX = maxPanX;
        if (pvPanX < -maxPanX) pvPanX = -maxPanX;
        if (pvPanY > maxPanY) pvPanY = maxPanY;
        if (pvPanY < -maxPanY) pvPanY = -maxPanY;
        pvOffX = PW / 2.0 + pvPanX - pvBW * pvCell / 2.0;
        pvOffY = PH / 2.0 + pvPanY - pvBH * pvCell / 2.0;
    }

    private void resetPreviewView() {
        pvZoom = 1.0;
        pvPanX = 0.0;
        pvPanY = 0.0;
    }

    private void zoomPreviewAt(double x, double y, double factor, CircuitDefinition def) {
        if (def == null) return;
        layoutPreview(def);
        double oldCell = pvCell;
        double worldX = (x - pvOffX) / Math.max(0.0001, oldCell);
        double worldY = (y - pvOffY) / Math.max(0.0001, oldCell);
        double nz = Math.max(0.5, Math.min(12.0, pvZoom * factor));
        if (Math.abs(nz - pvZoom) < 1e-6) return;
        closeInlineEditor(true);
        pvZoom = nz;
        layoutPreview(def);
        double wantOffX = x - worldX * pvCell;
        double wantOffY = y - worldY * pvCell;
        pvPanX += wantOffX - pvOffX;
        pvPanY += wantOffY - pvOffY;
        layoutPreview(def);
        redrawPreview();
        redrawOverlay();
    }

    private void onPreviewScroll(ScrollEvent e) {
        CircuitDefinition def = mode == Mode.EDIT ? liveDef : selected;
        if (def == null || e.getDeltaY() == 0) return;
        layoutPreview(def);
        double factor = e.getDeltaY() > 0 ? 1.12 : 1.0 / 1.12;
        zoomPreviewAt(e.getX(), e.getY(), factor, def);
        e.consume();
    }

    private void redrawPreview() {
        if (previewCanvas == null) return;
        GraphicsContext gc = previewCanvas.getGraphicsContext2D();
        gc.clearRect(0, 0, PW, PH);
        gc.setFill(Color.web(colors.getBackground()));
        gc.fillRect(0, 0, PW, PH);

        CircuitDefinition def;
        if (mode == Mode.EDIT) {
            if (liveDef == null) return;
            refreshLiveDef();
            def = liveDef;
        } else {
            def = selected;
        }
        if (def == null) {
            gc.setFill(Color.web(colors.getGrid(), 0.42));
            gc.setFont(Font.font("Monospaced", FontWeight.BOLD, 12));
            gc.setTextAlign(TextAlignment.CENTER);
            gc.setTextBaseline(VPos.CENTER);
            gc.fillText("SELECT A CIRCUIT OR CREATE A NEW ONE FROM A SELECTION", PW / 2, PH / 2);
            return;
        }

        if (pvCamDef != def) {
            pvCamDef = def;
            resetPreviewView();
        }
        layoutPreview(def);
        CircuitRenderer.render(gc, def, 0, pvOffX, pvOffY, pvCell, null, null, 0, false);

        // При большом числе портов клетки мелкие — рисуем хотя бы цветные точки портов
        if (pvCell < 6) {
            for (Port p : def.ports) {
                Color kc = Color.web(p.kind == Port.Kind.IN ? colors.getBridge() : colors.getPower(), 0.6);
                double x = pvOffX + def.portBlockX(p) * pvCell;
                double y = pvOffY + def.portBlockY(p) * pvCell;
                gc.setFill(kc);
                gc.fillRect(x, y, Math.max(1.5, pvCell), Math.max(1.5, pvCell));
            }
        }

        if (mode == Mode.EDIT) {
            int active = activePortIndex();
            int activeCell = -1;
            // Подсветка портов, чьи стрелки выделены в схеме
            if (!selectedCells.isEmpty()) {
                for (int i = 0; i < editPorts.size(); i++) {
                    Port p = editPorts.get(i);
                    if (!selectedCells.contains(p.y * snapW + p.x)) continue;
                    double x = pvOffX + def.portBlockX(p) * pvCell;
                    double y = pvOffY + def.portBlockY(p) * pvCell;
                    gc.setFill(Color.web(colors.getBridge(), 0.18));
                    gc.fillRect(x, y, pvCell, pvCell);
                    gc.setStroke(Color.web(colors.getBridge(), 0.9));
                    gc.setLineWidth(1.8);
                    gc.strokeRect(x + 0.9, y + 0.9, pvCell - 1.8, pvCell - 1.8);
                }
            }
            // Активный/наведённый/перетаскиваемый порт
            if (active >= 0 && active < editPorts.size()) {
                Port p = editPorts.get(active);
                double x = pvOffX + def.portBlockX(p) * pvCell;
                double y = pvOffY + def.portBlockY(p) * pvCell;
                Color kc = Color.web(p.kind == Port.Kind.IN ? colors.getBridge() : colors.getPower());
                double lw = Math.max(2.5, pvCell * 0.09);
                gc.setFill(Color.web(colors.getSignalOn(), 0.16));
                gc.fillRect(x, y, pvCell, pvCell);
                gc.setStroke(kc);
                gc.setLineWidth(lw);
                gc.strokeRect(x + lw / 2, y + lw / 2, pvCell - lw, pvCell - lw);
                gc.setStroke(Color.web(colors.getSignalOn()));
                gc.setLineWidth(Math.max(2.0, pvCell * 0.06));
                double o = Math.min(2.5, pvCell * 0.12);
                gc.strokeRect(x - o, y - o, pvCell + 2 * o, pvCell + 2 * o);
                activeCell = p.y * snapW + p.x;
            }
            // Наведение на центр блока — подсказка, что подпись редактируется
            if (hoverPreviewCenter && active < 0 && pvBW >= 3 && pvBH >= 3) {
                gc.setStroke(Color.web(colors.getSignalOn(), 0.85));
                gc.setLineWidth(1.5);
                gc.setLineDashes(4, 4);
                gc.strokeRect(pvOffX + pvCell * 0.75, pvOffY + pvCell * 0.75,
                        (pvBW - 1.5) * pvCell, (pvBH - 1.5) * pvCell);
                gc.setLineDashes();
            }
            // Запрещённая сторона при перетаскивании
            if (draggingPort && dragForbidden && dragForbiddenSide != null) {
                double x0 = pvOffX, y0 = pvOffY;
                double x1 = pvOffX + pvBW * pvCell, y1 = pvOffY + pvBH * pvCell;
                gc.setStroke(Color.web(colors.getPower(), 0.9));
                gc.setLineWidth(4);
                gc.setLineDashes(7, 5);
                switch (dragForbiddenSide) {
                    case TOP: gc.strokeLine(x0, y0 - 1, x1, y0 - 1); break;
                    case BOTTOM: gc.strokeLine(x0, y1 + 1, x1, y1 + 1); break;
                    case LEFT: gc.strokeLine(x0 - 1, y0, x0 - 1, y1); break;
                    default: gc.strokeLine(x1 + 1, y0, x1 + 1, y1); break;
                }
                gc.setLineDashes();
            }
            if (activeCell >= 0) {
                // (подсветка в схеме выполняется в redrawSchematic)
            }
        }
    }

    private int previewPortAt(double x, double y) {
        if (liveDef == null || pvCell <= 0) return -1;
        for (int i = 0; i < editPorts.size(); i++) {
            Port p = editPorts.get(i);
            double cx = pvOffX + liveDef.portBlockX(p) * pvCell;
            double cy = pvOffY + liveDef.portBlockY(p) * pvCell;
            if (x >= cx && x <= cx + pvCell && y >= cy && y <= cy + pvCell) return i;
        }
        // Для очень мелких клеток — ближайший порт в радиусе 8 px
        if (pvCell < 10) {
            int best = -1;
            double bestD = 8.5;
            for (int i = 0; i < editPorts.size(); i++) {
                Port p = editPorts.get(i);
                double cx = pvOffX + (liveDef.portBlockX(p) + 0.5) * pvCell;
                double cy = pvOffY + (liveDef.portBlockY(p) + 0.5) * pvCell;
                double d = Math.hypot(x - cx, y - cy);
                if (d < bestD) { bestD = d; best = i; }
            }
            return best;
        }
        return -1;
    }

    private boolean previewInCenter(double x, double y) {
        if (liveDef == null || pvBW < 3 || pvBH < 3) return false;
        double x0 = pvOffX + pvCell, y0 = pvOffY + pvCell;
        double x1 = pvOffX + (pvBW - 1) * pvCell, y1 = pvOffY + (pvBH - 1) * pvCell;
        return x >= x0 && x <= x1 && y >= y0 && y <= y1;
    }

    private Side nearestPreviewSide(double x, double y) {
        double x0 = pvOffX, y0 = pvOffY;
        double x1 = pvOffX + pvBW * pvCell, y1 = pvOffY + pvBH * pvCell;
        double px = Math.max(x0, Math.min(x1, x));
        double py = Math.max(y0, Math.min(y1, y));
        double dT = Math.hypot(x - px, y - y0);
        double dB = Math.hypot(x - px, y - y1);
        double dL = Math.hypot(x - x0, y - py);
        double dR = Math.hypot(x - x1, y - py);
        Side best = Side.TOP;
        double bd = dT;
        if (dB < bd) { bd = dB; best = Side.BOTTOM; }
        if (dL < bd) { bd = dL; best = Side.LEFT; }
        if (dR < bd) { bd = dR; best = Side.RIGHT; }
        return best;
    }

    private int previewInsertIndex(Side side, Port dragged, double x, double y) {
        double proj;
        if (side == Side.TOP || side == Side.BOTTOM) {
            proj = (x - pvOffX) / Math.max(0.0001, pvCell);
        } else {
            proj = (y - pvOffY) / Math.max(0.0001, pvCell);
        }
        int idx = 0;
        for (Port q : editPorts) {
            if (q == dragged || q.side != side) continue;
            int coord = (side == Side.TOP || side == Side.BOTTOM)
                    ? liveDef.portBlockX(q) : liveDef.portBlockY(q);
            if (coord + 0.5 < proj) idx++;
        }
        return idx;
    }

    private void onPreviewMouseMoved(MouseEvent e) {
        if (mode != Mode.EDIT) return;
        if (draggingPort) return;
        double x = e.getX(), y = e.getY();
        int hp = previewPortAt(x, y);
        if (hp < 0) hp = previewBusLabelAt(x, y);
        boolean hc = hp < 0 && previewInCenter(x, y);
        if (hp != hoverPreviewPort || hc != hoverPreviewCenter) {
            hoverPreviewPort = hp;
            hoverPreviewCenter = hc;
            previewCanvas.setCursor(hp >= 0 ? Cursor.OPEN_HAND : (hc ? Cursor.TEXT : Cursor.DEFAULT));
            refreshHoverVisuals();
        }
    }

    private void onPreviewMousePressed(MouseEvent e) {
        CircuitDefinition def = mode == Mode.EDIT ? liveDef : selected;
        if (def != null && e.getButton() == MouseButton.SECONDARY) {
            layoutPreview(def);
            pvRmbCandidate = true;
            pvRmbStartX = e.getX();
            pvRmbStartY = e.getY();
            pvPanStartPanX = pvPanX;
            pvPanStartPanY = pvPanY;
            previewCanvas.requestFocus();
            e.consume();
            return;
        }
        if (def != null && mode != Mode.EDIT && e.getButton() == MouseButton.PRIMARY) {
            if (e.getClickCount() >= 2) {
                resetPreviewView();
                layoutPreview(def);
                redrawPreview();
                return;
            }
            layoutPreview(def);
            pvPanning = true;
            pvPanStartX = e.getX();
            pvPanStartY = e.getY();
            pvPanStartPanX = pvPanX;
            pvPanStartPanY = pvPanY;
            previewCanvas.setCursor(Cursor.CLOSED_HAND);
            previewCanvas.requestFocus();
            e.consume();
            return;
        }
        if (mode != Mode.EDIT) return;
        if (e.getButton() != MouseButton.PRIMARY) return;
        previewCanvas.requestFocus();
        pvPressX = e.getX();
        pvPressY = e.getY();
        pvPressMoved = false;
        draggingPort = false;
        dragForbidden = false;
        dragForbiddenSide = null;
        pvPressPort = previewPortAt(e.getX(), e.getY());
        pvPressLabelPort = -1;
        if (pvPressPort < 0) {
            int bl = previewBusLabelAt(e.getX(), e.getY());
            if (bl >= 0) {
                pvPressLabelPort = bl;
                pvPressCenter = false;
            } else {
                pvPressCenter = previewInCenter(e.getX(), e.getY());
            }
        } else {
            pvPressCenter = false;
        }
        if (pvPressPort >= 0 && pvPressPort < editPorts.size()) {
            Port p = editPorts.get(pvPressPort);
            dragCellX = p.x;
            dragCellY = p.y;
            dragUndoBase = captureState();
            dragOriginalPorts = copyPorts(editPorts);
        } else {
            dragCellX = -1;
            dragCellY = -1;
            dragUndoBase = null;
            dragOriginalPorts = null;
        }
    }

    private void onPreviewMouseDragged(MouseEvent e) {
        if (pvRmbCandidate) {
            if (Math.hypot(e.getX() - pvRmbStartX, e.getY() - pvRmbStartY) < 4.0) return;
            CircuitDefinition def = mode == Mode.EDIT ? liveDef : selected;
            if (def == null) { pvRmbCandidate = false; return; }
            pvRmbCandidate = false;
            pvPanning = true;
            pvPanStartX = pvRmbStartX;
            pvPanStartY = pvRmbStartY;
            previewCanvas.setCursor(Cursor.CLOSED_HAND);
        }
        if (pvPanning) {
            CircuitDefinition def = mode == Mode.EDIT ? liveDef : selected;
            if (def == null) return;
            pvPanX = pvPanStartPanX + (e.getX() - pvPanStartX);
            pvPanY = pvPanStartPanY + (e.getY() - pvPanStartY);
            layoutPreview(def);
            redrawPreview();
            redrawOverlay();
            e.consume();
            return;
        }
        if (mode != Mode.EDIT) return;
        if (pvPressLabelPort >= 0) {
            if (Math.hypot(e.getX() - pvPressX, e.getY() - pvPressY) >= 4.0) pvPressMoved = true;
            return;
        }
        if (pvPressPort < 0 && !draggingPort) return;
        double x = e.getX(), y = e.getY();
        if (!pvPressMoved) {
            if (Math.hypot(x - pvPressX, y - pvPressY) < 4) return;
            pvPressMoved = true;
            draggingPort = true;
            hoverPreviewPort = -1;
            hoverPreviewCenter = false;
            previewCanvas.setCursor(Cursor.CLOSED_HAND);
            closeInlineEditor(true);
        }
        if (!draggingPort) return;
        handlePortDragMove(x, y);
    }

    private int previewBusLabelAt(double x, double y) {
        if (mode != Mode.EDIT || liveDef == null || liveDef.busNumbersExpanded) return -1;
        int dw = Math.max(1, liveDef.getBlockWidth());
        int dh = Math.max(1, liveDef.getBlockHeight());
        for (CircuitBuses.Group g : CircuitBuses.groupsOf(liveDef.ports)) {
            if (g.ports == null || g.ports.isEmpty()) continue;
            Side side = g.ports.get(0).side;
            int minOx = Integer.MAX_VALUE, maxOx = Integer.MIN_VALUE;
            int minOy = Integer.MAX_VALUE, maxOy = Integer.MIN_VALUE;
            for (Port p : g.ports) {
                int bx = liveDef.portBlockX(p);
                int by = liveDef.portBlockY(p);
                if (bx < minOx) minOx = bx;
                if (bx > maxOx) maxOx = bx;
                if (by < minOy) minOy = by;
                if (by > maxOy) maxOy = by;
            }
            double x1 = pvOffX + minOx * pvCell, x2 = pvOffX + (maxOx + 1) * pvCell;
            double y1 = pvOffY + minOy * pvCell, y2 = pvOffY + (maxOy + 1) * pvCell;
            double rx1, ry1, rx2, ry2;
            if (side == Side.TOP) {
                rx1 = x1; rx2 = x2; ry1 = pvOffY + pvCell * 0.15; ry2 = pvOffY + pvCell * 1.30;
            } else if (side == Side.BOTTOM) {
                rx1 = x1; rx2 = x2; ry1 = pvOffY + (dh - 1.30) * pvCell; ry2 = pvOffY + (dh - 0.15) * pvCell;
            } else if (side == Side.LEFT) {
                ry1 = y1; ry2 = y2; rx1 = pvOffX + pvCell * 0.15; rx2 = pvOffX + pvCell * 1.30;
            } else {
                ry1 = y1; ry2 = y2; rx1 = pvOffX + (dw - 1.30) * pvCell; rx2 = pvOffX + (dw - 0.15) * pvCell;
            }
            if (x >= rx1 && x <= rx2 && y >= ry1 && y <= ry2) {
                Port p = g.ports.get(0);
                return findPortIndexAt(p.x, p.y);
            }
        }
        return -1;
    }

    private void showPreviewContextMenu(double screenX, double screenY, double x, double y) {
        if (mode != Mode.EDIT || liveDef == null) return;
        layoutPreview(liveDef);
        int pi = previewPortAt(x, y);
        if (pi < 0) pi = previewBusLabelAt(x, y);
        List<ContextMenuPopup.Item> items = new ArrayList<>();
        if (pi >= 0 && pi < editPorts.size()) {
            final int portIdx = pi;
            Port pp = editPorts.get(portIdx);
            items.add(ContextMenuPopup.Item.info("PORT · " + portDisplayName(pp)));
            items.add(new ContextMenuPopup.Item(pp.isBusPort() ? "EDIT BUS NAME" : "EDIT PORT LABEL",
                    () -> openPortLabelEditor(portIdx)));
            if (pp.isBusPort()) {
                items.add(new ContextMenuPopup.Item("SPLIT BUS", () -> splitBus(pp)));
                items.add(new ContextMenuPopup.Item(
                        liveDef.busNumbersExpanded ? "HIDE BIT NUMBERS" : "SHOW BIT NUMBERS", () -> {
                    if (liveDef == null) return;
                    liveDef.busNumbersExpanded = !liveDef.busNumbersExpanded;
                    redrawPreview();
                    redrawOverlay();
                }));
            } else if (pp.noBus) {
                items.add(new ContextMenuPopup.Item("JOIN AUTO BUS", this::joinAutoBus));
            }
            int cellIdx = pp.y * snapW + pp.x;
            items.add(new ContextMenuPopup.Item("SET AS IN", () -> applyKindToCells(
                    java.util.Collections.singletonList(cellIdx), Port.Kind.IN, false)));
            items.add(new ContextMenuPopup.Item("SET AS OUT", () -> applyKindToCells(
                    java.util.Collections.singletonList(cellIdx), Port.Kind.OUT, false)));
            items.add(ContextMenuPopup.Item.confirm("REMOVE PORT", "CONFIRM REMOVE PORT?",
                    () -> removePortAt(pp.x, pp.y)));
        } else if (previewInCenter(x, y)) {
            items.add(new ContextMenuPopup.Item("EDIT BLOCK LABEL", this::openCenterLabelEditor));
            items.add(new ContextMenuPopup.Item(
                    liveDef.busNumbersExpanded ? "HIDE BUS BIT NUMBERS" : "SHOW BUS BIT NUMBERS", () -> {
                if (liveDef == null) return;
                liveDef.busNumbersExpanded = !liveDef.busNumbersExpanded;
                redrawPreview();
                redrawOverlay();
            }));
        }
        if (!items.isEmpty()) {
            Window ow = ownerWindow();
            if (ow != null) ContextMenuPopup.show(ow, screenX, screenY, items);
        }
    }

    private void handlePortDragMove(double x, double y) {
        int di = findPortIndexAt(dragCellX, dragCellY);
        if (di < 0 || di >= editPorts.size()) return;
        Port dragged = editPorts.get(di);
        Side side = nearestPreviewSide(x, y);
        boolean forbidden = hasKindOnSideExcluding(side, Port.opposite(dragged.kind), dragged);
        if (forbidden) {
            boolean wasForbidden = dragForbidden;
            dragForbidden = true;
            dragForbiddenSide = side;
            if (!wasForbidden) {
                setStatus("Can't move " + dragged.kind + " to " + sideName(side) + ": that side already has "
                        + (dragged.kind == Port.Kind.IN ? "outputs" : "inputs") + ".", true);
            }
            boolean reverted = false;
            if (!portsEqual(editPorts, dragOriginalPorts)) {
                editPorts.clear();
                for (Port p : dragOriginalPorts) editPorts.add(p.copy());
                normalizeOrders(editPorts);
                refreshLiveDef();
                reverted = true;
            }
            if (reverted) {
                redrawPreview();
                redrawSchematic();
                redrawOverlay();
            } else {
                redrawPreview();
                redrawOverlay();
            }
            return;
        }
        dragForbidden = false;
        dragForbiddenSide = null;
        int order = previewInsertIndex(side, dragged, x, y);
        movePortTo(dragged, side, order, editPorts);
        normalizeOrders(editPorts);
        refreshLiveDef();
        // Пересчёт после возможного изменения размера блока
        layoutPreview(liveDef);
        redrawPreview();
        redrawSchematic();
        redrawOverlay();
    }

    private void movePortTo(Port port, Side side, int insertIdx, List<Port> list) {
        List<Port> others = new ArrayList<>();
        for (Port q : list) {
            if (q != port && q.side == side) others.add(q);
        }
        others.sort(Comparator.comparingInt(q -> q.order));
        int idx = Math.max(0, Math.min(insertIdx, others.size()));
        others.add(idx, port);
        port.side = side;
        for (int i = 0; i < others.size(); i++) others.get(i).order = i;
        normalizeOrders(list);
    }

    private void onPreviewMouseReleased(MouseEvent e) {
        if (pvRmbCandidate) {
            pvRmbCandidate = false;
            if (mode == Mode.EDIT) showPreviewContextMenu(e.getScreenX(), e.getScreenY(), e.getX(), e.getY());
            previewCanvas.setCursor(Cursor.DEFAULT);
            e.consume();
            return;
        }
        if (pvPanning) {
            pvPanning = false;
            previewCanvas.setCursor(Cursor.DEFAULT);
            e.consume();
            return;
        }
        if (mode != Mode.EDIT) return;
        if (e.getButton() != MouseButton.PRIMARY) return;

        if (draggingPort) {
            int di = findPortIndexAt(dragCellX, dragCellY);
            if (dragForbidden) {
                editPorts.clear();
                if (dragOriginalPorts != null) {
                    for (Port p : dragOriginalPorts) editPorts.add(p.copy());
                }
                normalizeOrders(editPorts);
                setStatus("Move cancelled: " + sideName(dragForbiddenSide) + " already has ports of the other type.", true);
            } else {
                pushUndo(dragUndoBase);
                if (di >= 0 && di < editPorts.size()) {
                    Port p = editPorts.get(di);
                    setStatus("Moved " + portDisplayName(p) + " to " + sideName(p.side) + ".", false);
                }
            }
            draggingPort = false;
            dragForbidden = false;
            dragForbiddenSide = null;
            dragOriginalPorts = null;
            dragUndoBase = null;
            dragCellX = -1;
            dragCellY = -1;
            pvPressPort = -1;
            pvPressLabelPort = -1;
            pvPressCenter = false;
            pvPressMoved = false;
            previewCanvas.setCursor(Cursor.OPEN_HAND);
            refreshEditAfterChange();
        } else if (pvPressLabelPort >= 0 && !pvPressMoved) {
            int pi = pvPressLabelPort;
            pvPressLabelPort = -1;
            pvPressPort = -1;
            pvPressMoved = false;
            pvPressCenter = false;
            if (pi >= 0) openPortLabelEditor(pi);
        } else if (pvPressPort >= 0 && !pvPressMoved) {
            int cellX = dragCellX, cellY = dragCellY;
            pvPressPort = -1;
            pvPressLabelPort = -1;
            pvPressMoved = false;
            pvPressCenter = false;
            int pi = findPortIndexAt(cellX, cellY);
            if (pi >= 0) openPortLabelEditor(pi);
        } else if (pvPressCenter && !pvPressMoved) {
            pvPressCenter = false;
            pvPressPort = -1;
            pvPressLabelPort = -1;
            pvPressMoved = false;
            openCenterLabelEditor();
        } else {
            pvPressPort = -1;
            pvPressLabelPort = -1;
            pvPressCenter = false;
            pvPressMoved = false;
        }
    }

    private List<Port> copyPorts(List<Port> src) {
        List<Port> out = new ArrayList<>();
        for (Port p : src) out.add(p.copy());
        return out;
    }

    private boolean portsEqual(List<Port> a, List<Port> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Port x = a.get(i), y = b.get(i);
            if (x.x != y.x || x.y != y.y || x.kind != y.kind || x.side != y.side
                    || x.order != y.order || !x.label.equals(y.label)
                    || !Objects.equals(x.bus, y.bus) || x.bit != y.bit || x.noBus != y.noBus) return false;
        }
        return true;
    }

    // ============================================================
    // Inline-редактор подписей
    // ============================================================

    private TextField makeInlineField(String initial, int maxLen, double fontSize) {
        TextField f = new TextField(initial == null ? "" : initial);
        f.setAlignment(Pos.CENTER);
        f.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: " + fontSize + "px; -fx-font-weight: bold;"
                + "-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-text-fill: " + colors.getGrid() + ";"
                + "-fx-control-inner-background: " + colors.getBackground() + ";"
                + "-fx-highlight-fill: " + colors.getSignalOn() + ";"
                + "-fx-highlight-text-fill: " + colors.getBackground() + ";"
                + "-fx-border-color: " + colors.getSignalOn() + "; -fx-border-width: 2.5;"
                + "-fx-border-radius: 4; -fx-background-radius: 4;"
                + "-fx-padding: 2 4 2 4; -fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
        if (maxLen > 0) {
            UnaryOperator<TextFormatter.Change> filter = change ->
                    change.getControlNewText().length() <= maxLen ? change : null;
            f.setTextFormatter(new TextFormatter<>(filter));
        }
        return f;
    }

    private void openPortLabelEditor(int pi) {
        if (pi < 0 || pi >= editPorts.size() || liveDef == null) return;
        closeInlineEditor(true);
        refreshLiveDef();
        layoutPreview(liveDef);
        inlineIsPort = true;
        inlinePortIndex = pi;
        inlineOldState = captureState();
        Port p = editPorts.get(pi);
        String initial = p.isBusPort() ? p.bus : (p.label == null ? "" : p.label);
        TextField f = makeInlineField(initial, PORT_LABEL_MAX, 18);
        double cx = pvOffX + (liveDef.portBlockX(p) + 0.5) * pvCell;
        double cy = pvOffY + (liveDef.portBlockY(p) + 0.5) * pvCell;
        Point2D rootPt = overlayPane.sceneToLocal(previewCanvas.localToScene(cx, cy));
        double w = Math.max(62, Math.min(86, pvCell * 1.7 + 26));
        double h = 30;
        placeInlineEditor(f, rootPt.getX(), rootPt.getY(), w, h);
    }

    private void openCenterLabelEditor() {
        if (liveDef == null) return;
        closeInlineEditor(true);
        refreshLiveDef();
        layoutPreview(liveDef);
        inlineIsPort = false;
        inlinePortIndex = -1;
        inlineOldState = captureState();
        TextField f = makeInlineField(editLabel, BLOCK_LABEL_MAX, 16);
        double cx = pvOffX + pvBW * pvCell / 2.0;
        double cy = pvOffY + pvBH * pvCell / 2.0;
        Point2D rootPt = overlayPane.sceneToLocal(previewCanvas.localToScene(cx, cy));
        double w = Math.max(170, Math.min(260, pvBW * pvCell * 0.9));
        double h = 32;
        placeInlineEditor(f, rootPt.getX(), rootPt.getY(), w, h);
    }

    private void placeInlineEditor(TextField f, double centerX, double centerY, double w, double h) {
        double ow = overlayPane.getWidth() > 0 ? overlayPane.getWidth() : 1180;
        double oh = overlayPane.getHeight() > 0 ? overlayPane.getHeight() : 820;
        double x = Math.max(8, Math.min(ow - w - 8, centerX - w / 2.0));
        double y = Math.max(8, Math.min(oh - h - 8, centerY - h / 2.0));
        f.setPrefSize(w, h);
        f.resize(w, h);
        f.setLayoutX(x);
        f.setLayoutY(y);
        inlineEditor = f;
        overlayPane.getChildren().add(f);
        f.setOnAction(e -> closeInlineEditor(true));
        f.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                e.consume();
                closeInlineEditor(false);
            }
        });
        f.focusedProperty().addListener((o, was, now) -> {
            if (was && !now && inlineEditor == f) closeInlineEditor(true);
        });
        Platform.runLater(() -> {
            if (inlineEditor == f) {
                f.requestFocus();
                f.selectAll();
            }
        });
    }

    private void closeInlineEditor(boolean commit) {
        if (inlineEditor == null) return;
        TextField f = inlineEditor;
        boolean isPort = inlineIsPort;
        int pi = inlinePortIndex;
        EditSnapshot old = inlineOldState;
        inlineEditor = null;
        inlineIsPort = false;
        inlinePortIndex = -1;
        inlineOldState = null;
        overlayPane.getChildren().remove(f);

        if (commit) {
            String text = f.getText() == null ? "" : f.getText().trim();
            boolean changed = false;
            if (isPort) {
                if (pi >= 0 && pi < editPorts.size()) {
                    Port p = editPorts.get(pi);
                    if (p.isBusPort()) {
                        String oldBus = p.bus == null ? "" : p.bus;
                        if (text.isEmpty()) {
                            setStatus("Bus name cannot be empty.", true);
                        } else if (!text.equals(oldBus)) {
                            for (Port q : editPorts) {
                                if (q.isBusPort() && oldBus.equals(q.bus)) q.bus = text;
                            }
                            pushUndo(old);
                            changed = true;
                            setStatus("Bus name updated.", false);
                        }
                    } else {
                        String oldLabel = p.label == null ? "" : p.label;
                        if (!text.equals(oldLabel)) {
                            p.label = text;
                            pushUndo(old);
                            changed = true;
                            setStatus("Port label updated.", false);
                        }
                    }
                }
            } else if (mode == Mode.EDIT) {
                if (!text.equals(editLabel)) {
                    editLabel = text;
                    pushUndo(old);
                    changed = true;
                    setStatus("Block label updated.", false);
                }
            }
            if (changed && mode == Mode.EDIT) {
                refreshLiveDef();
                hoverPreviewPort = -1;
                hoverPreviewCenter = false;
                redrawPreview();
                redrawSchematic();
                redrawOverlay();
                updateSelectionUi();
            }
            Platform.runLater(() -> {
                Scene sc = rootScene();
                if (sc == null) return;
                Node cur = sc.getFocusOwner();
                if (cur == null || cur == f) schematicCanvas.requestFocus();
            });
        }
    }

    // ============================================================
    // Схема: отрисовка, зум/панорама, мышь
    // ============================================================

    private void updateSchTransform() {
        if (snapW <= 0 || snapH <= 0) return;
        double fit = Math.min((SW - 28.0) / snapW, (SH - 28.0) / snapH);
        if (fit > 110) fit = 110;
        if (fit < 0.5) fit = 0.5;
        schFitCell = fit;
        schCell = fit * schZoom;
        schOffX = SW / 2.0 + schPanX - snapW * schCell / 2.0;
        schOffY = SH / 2.0 + schPanY - snapH * schCell / 2.0;
    }

    private int[] cellAtSch(double x, double y) {
        if (snapW <= 0 || snapH <= 0 || schCell <= 0) return null;
        int cx = (int) Math.floor((x - schOffX) / schCell);
        int cy = (int) Math.floor((y - schOffY) / schCell);
        if (cx < 0 || cy < 0 || cx >= snapW || cy >= snapH) return null;
        return new int[]{cx, cy};
    }

    private void fitSchematicView() {
        schZoom = 1;
        schPanX = 0;
        schPanY = 0;
        updateSchTransform();
        redrawSchematic();
        redrawOverlay();
    }

    private void onSchematicScroll(ScrollEvent e) {
        if (mode != Mode.EDIT) return;
        if (e.getDeltaY() == 0) return;
        double factor = e.getDeltaY() > 0 ? 1.1 : 1.0 / 1.1;
        double oldCell = schCell > 0 ? schCell : schFitCell;
        double wx = (e.getX() - schOffX) / oldCell;
        double wy = (e.getY() - schOffY) / oldCell;
        double newZoom = Math.max(0.6, Math.min(8.0, schZoom * factor));
        if (Math.abs(newZoom - schZoom) < 0.0001) return;
        schZoom = newZoom;
        updateSchTransform();
        double newCell = schCell;
        double desiredOffX = e.getX() - wx * newCell;
        double desiredOffY = e.getY() - wy * newCell;
        schPanX = desiredOffX + snapW * newCell / 2.0 - SW / 2.0;
        schPanY = desiredOffY + snapH * newCell / 2.0 - SH / 2.0;
        updateSchTransform();
        redrawSchematic();
        redrawOverlay();
        e.consume();
    }

    private void redrawSchematic() {
        if (schematicCanvas == null) return;
        GraphicsContext gc = schematicCanvas.getGraphicsContext2D();
        gc.clearRect(0, 0, SW, SH);
        gc.setFill(Color.web(colors.getBackground()));
        gc.fillRect(0, 0, SW, SH);
        if (mode != Mode.EDIT || liveDef == null || baseBlocks == null) return;

        updateSchTransform();
        double cell = schCell, ox = schOffX, oy = schOffY;
        int w = snapW, h = snapH;
        double totalW = w * cell, totalH = h * cell;

        // Лёгкая сетка
        if (cell >= 6) {
            gc.setStroke(Color.web(colors.getGrid(), 0.09));
            gc.setLineWidth(1);
            gc.beginPath();
            for (int x = 0; x <= w; x++) {
                double px = ox + x * cell;
                if (px < -2 || px > SW + 2) continue;
                gc.moveTo(px, oy);
                gc.lineTo(px, oy + totalH);
            }
            for (int y = 0; y <= h; y++) {
                double py = oy + y * cell;
                if (py < -2 || py > SH + 2) continue;
                gc.moveTo(ox, py);
                gc.lineTo(ox + totalW, py);
            }
            gc.stroke();
        }

        // Блоки: спрайты текстурпака (блоки с портами — полным цветом, остальные приглушены)
        boolean sprites = cell >= 9;
        int px = sprites ? Math.max(8, (int) Math.round(cell)) : 0;
        for (SchCell c : schBlocks) {
            double x0 = ox + c.x * cell;
            double y0 = oy + c.y * cell;
            if (x0 + cell < -2 || y0 + cell < -2 || x0 > SW + 2 || y0 > SH + 2) continue;
            boolean routable = c.name.equals("arrow") || c.name.equals("bridge") || c.name.equals("getter");
            if (sprites) {
                WritableImage img = getSpriteImage(c.name, c.dir, px);
                if (img != null) {
                    gc.save();
                    gc.setImageSmoothing(false);
                    gc.setGlobalAlpha(routable ? 1.0 : 0.42);
                    double dx = x0 + (cell - px) / 2.0;
                    double dy = y0 + (cell - px) / 2.0;
                    gc.drawImage(img, dx, dy, px, px);
                    gc.restore();
                } else {
                    drawSimpleBlock(gc, c, x0, y0, cell, routable);
                }
            } else {
                drawSimpleBlock(gc, c, x0, y0, cell, routable);
            }
        }

        // Едва заметная рамка снимка
        gc.setStroke(Color.web(colors.getGrid(), 0.32));
        gc.setLineWidth(1.5);
        gc.strokeRect(ox + 0.75, oy + 0.75, Math.max(1, totalW - 1.5), Math.max(1, totalH - 1.5));

        // Подсветка выделенных клеток (цвет bridge, как выделение в редакторе)
        if (!selectedCells.isEmpty()) {
            gc.setFill(Color.web(colors.getBridge(), 0.16));
            gc.setStroke(Color.web(colors.getBridge(), 0.95));
            gc.setLineWidth(cell >= 8 ? 1.8 : 1.1);
            for (int idx : selectedCells) {
                int x = idx % w, y = idx / w;
                double x0 = ox + x * cell, y0 = oy + y * cell;
                if (x0 + cell < 0 || y0 + cell < 0 || x0 > SW || y0 > SH) continue;
                gc.fillRect(x0, y0, cell, cell);
                gc.strokeRect(x0 + 0.8, y0 + 0.8, cell - 1.6, cell - 1.6);
            }
        }

        int active = activePortIndex();
        Color bg = Color.web(colors.getBackground());
        {
            // Порты: цветная рамка типа + метка I/O (на главном слое)
            for (Port p : editPorts) {
                double x0 = ox + p.x * cell, y0 = oy + p.y * cell;
                if (x0 + cell < -4 || y0 + cell < -4 || x0 > SW + 4 || y0 > SH + 4) continue;
                Color kc = Color.web(p.kind == Port.Kind.IN ? colors.getBridge() : colors.getPower());
                double lw = Math.max(1.8, Math.min(4.5, cell * 0.06));
                gc.setStroke(kc);
                gc.setLineWidth(lw);
                gc.strokeRect(x0 + lw / 2, y0 + lw / 2, cell - lw, cell - lw);
                if (cell >= 15) {
                    double r = Math.min(cell * 0.2, 11);
                    double bx = x0 + cell - r - 1.5;
                    double by = y0 + r + 1.5;
                    gc.setFill(kc);
                    gc.fillOval(bx - r, by - r, 2 * r, 2 * r);
                    gc.setFill(bg);
                    gc.setFont(Font.font("Monospaced", FontWeight.BOLD, r * 1.5));
                    gc.setTextAlign(TextAlignment.CENTER);
                    gc.setTextBaseline(VPos.CENTER);
                    gc.fillText(p.kind == Port.Kind.IN ? "I" : "O", bx, by + r * 0.06);
                }
            }

            // Активная/связанная пара «превью ↔ схема»
            if (active >= 0 && active < editPorts.size()) {
                Port p = editPorts.get(active);
                double x0 = ox + p.x * cell, y0 = oy + p.y * cell;
                Color kc = Color.web(p.kind == Port.Kind.IN ? colors.getBridge() : colors.getPower());
                double lw = Math.max(3.0, Math.min(6.5, cell * 0.10));
                gc.setStroke(kc);
                gc.setLineWidth(lw);
                gc.strokeRect(x0 + lw / 2, y0 + lw / 2, cell - lw, cell - lw);
                gc.setStroke(Color.web(colors.getSignalOn()));
                gc.setLineWidth(Math.max(1.8, Math.min(3.2, cell * 0.045)));
                double o = Math.min(3.5, Math.max(2.0, cell * 0.12));
                gc.strokeRect(x0 - o, y0 - o, cell + 2 * o, cell + 2 * o);
            }
        }
        // Прямое наведение на подходящий блок в схеме (если это не активный порт)
        if (hoverSchX >= 0 && hoverSchY >= 0 && isPortCandidate(hoverSchX, hoverSchY) && !eHeld) {
            boolean isActivePort = active >= 0 && active < editPorts.size()
                    && editPorts.get(active).x == hoverSchX && editPorts.get(active).y == hoverSchY;
            if (!isActivePort) {
                double x0 = ox + hoverSchX * cell, y0 = oy + hoverSchY * cell;
                gc.setStroke(Color.web(colors.getSignalOn(), 0.95));
                gc.setLineWidth(Math.max(1.8, cell * 0.07));
                gc.strokeRect(x0 + 1.2, y0 + 1.2, cell - 2.4, cell - 2.4);
            }
        }

        // Рамка выделения (E удерживается)
        if (eHeld) {
            int x1 = Math.min(selStartX, selEndX), x2 = Math.max(selStartX, selEndX);
            int y1 = Math.min(selStartY, selEndY), y2 = Math.max(selStartY, selEndY);
            double rx = ox + x1 * cell, ry = oy + y1 * cell;
            double rw = (x2 - x1 + 1) * cell, rh = (y2 - y1 + 1) * cell;
            gc.setFill(Color.web(colors.getBridge(), 0.12));
            gc.fillRect(rx, ry, rw, rh);
            gc.setStroke(Color.web(colors.getBridge()));
            gc.setLineWidth(2);
            gc.strokeRect(rx + 1, ry + 1, rw - 2, rh - 2);
        }
    }

    private void drawSimpleBlock(GraphicsContext gc, SchCell c, double x0, double y0, double cell, boolean routable) {
        Color col;
        try {
            col = Color.web(colors.getColorForBlock(c.name));
        } catch (Exception ex) {
            col = Color.web(colors.getGrid());
        }
        gc.setFill(Color.color(col.getRed(), col.getGreen(), col.getBlue(), routable ? 1.0 : 0.42));
        double inset = Math.max(0.5, cell * 0.18);
        double s = Math.max(1, cell - 2 * inset);
        gc.fillRect(x0 + inset, y0 + inset, s, s);
    }

    private WritableImage getSpriteImage(String name, char dirChar, int size) {
        if (size <= 0) return null;
        String key = name + "|" + dirChar + "|" + size;
        WritableImage cached = spriteCache.get(key);
        if (cached != null) return cached;
        Direction dir;
        switch (dirChar) {
            case 'r': dir = Direction.RIGHT; break;
            case 'd': dir = Direction.DOWN; break;
            case 'l': dir = Direction.LEFT; break;
            default: dir = Direction.UP; break;
        }
        int[] sprite = SpriteManager.getInstance().getSpriteWithDirection(name, size, dir, false);
        if (sprite == null || sprite.length != size * size) return null;
        WritableImage img = new WritableImage(size, size);
        PixelWriter pw = img.getPixelWriter();
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int color = sprite[y * size + x];
                if ((color & 0xFF000000) != 0) pw.setArgb(x, y, color);
            }
        }
        if (spriteCache.size() > 500) spriteCache.clear();
        spriteCache.put(key, img);
        return img;
    }

    private void onSchematicMouseMoved(MouseEvent e) {
        if (mode != Mode.EDIT) return;
        int[] cell = cellAtSch(e.getX(), e.getY());
        int hx = cell == null ? -1 : cell[0];
        int hy = cell == null ? -1 : cell[1];
        if (hx != hoverSchX || hy != hoverSchY) {
            hoverSchX = hx;
            hoverSchY = hy;
            if (!eHeld) {
                boolean overArrow = hx >= 0 && isPortCandidate(hx, hy);
                schematicCanvas.setCursor(overArrow ? Cursor.HAND : Cursor.DEFAULT);
            }
            refreshHoverVisuals();
        }
    }

    private void restoreSchematicCursor() {
        boolean overArrow = hoverSchX >= 0 && isPortCandidate(hoverSchX, hoverSchY);
        if (eHeld) schematicCanvas.setCursor(Cursor.CROSSHAIR);
        else if (overArrow) schematicCanvas.setCursor(Cursor.HAND);
        else schematicCanvas.setCursor(Cursor.DEFAULT);
    }

    private void onSchematicMousePressed(MouseEvent e) {
        if (mode != Mode.EDIT) return;
        schematicCanvas.requestFocus();
        if (eHeld) return;
        if (e.getButton() == MouseButton.PRIMARY) {
            schPressCandidate = true;
            int[] cell = cellAtSch(e.getX(), e.getY());
            schPressX = cell == null ? -1 : cell[0];
            schPressY = cell == null ? -1 : cell[1];
        } else if (e.getButton() == MouseButton.SECONDARY) {
            // Как в основном редакторе: ПКМ — кандидат на панораму или на контекстное меню
            rmbCandidate = true;
            rmbStartCanvasX = e.getX();
            rmbStartCanvasY = e.getY();
            rmbLastCanvasX = e.getX();
            rmbLastCanvasY = e.getY();
        }
    }

    private void onSchematicMouseDragged(MouseEvent e) {
        if (mode != Mode.EDIT || eHeld) return;
        if ((e.getButton() == MouseButton.SECONDARY || e.isSecondaryButtonDown()) && rmbCandidate) {
            double dx = e.getX() - rmbStartCanvasX;
            double dy = e.getY() - rmbStartCanvasY;
            if (Math.hypot(dx, dy) > 4.0) {
                rmbCandidate = false;
                schPanning = true;
                schematicCanvas.setCursor(Cursor.CLOSED_HAND);
            }
        }
        if (schPanning) {
            double dx = e.getX() - rmbLastCanvasX;
            double dy = e.getY() - rmbLastCanvasY;
            rmbLastCanvasX = e.getX();
            rmbLastCanvasY = e.getY();
            schPanX += dx;
            schPanY += dy;
            updateSchTransform();
            redrawSchematic();
            redrawOverlay();
        }
    }

    private void onSchematicMouseReleased(MouseEvent e) {
        if (mode != Mode.EDIT) return;
        if (e.getButton() == MouseButton.SECONDARY) {
            if (rmbCandidate && !schPanning) {
                rmbCandidate = false;
                handleSchematicRightClick(e);
            }
            rmbCandidate = false;
            schPanning = false;
            restoreSchematicCursor();
            return;
        }
        if (e.getButton() == MouseButton.PRIMARY) {
            if (!schPanning && schPressCandidate && !eHeld) {
                int[] cell = cellAtSch(e.getX(), e.getY());
                if (cell != null && cell[0] == schPressX && cell[1] == schPressY && isPortCandidate(cell[0], cell[1])) {
                    cyclePortAtCell(cell[0], cell[1]);
                }
            }
            schPressCandidate = false;
            restoreSchematicCursor();
        }
    }

    private void handleSchematicRightClick(MouseEvent e) {
        int[] cell = cellAtSch(e.getX(), e.getY());
        if (cell == null) return;
        int cx = cell[0], cy = cell[1];
        if (!isPortCandidate(cx, cy)) return;
        int idx = cy * snapW + cx;
        int pi = findPortIndexAt(cx, cy);
        boolean inSelection = selectedCells.contains(idx);

        if (inSelection && !selectedCells.isEmpty()) {
            List<ContextMenuPopup.Item> items = new ArrayList<>();
            items.add(ContextMenuPopup.Item.info("SELECTED: " + selectedCells.size() + " BLOCK"
                    + (selectedCells.size() == 1 ? "" : "S")));
            items.add(new ContextMenuPopup.Item("SET AS IN  (I)", () -> assignSelection(Port.Kind.IN)));
            items.add(new ContextMenuPopup.Item("SET AS OUT  (O)", () -> assignSelection(Port.Kind.OUT)));
            items.add(ContextMenuPopup.Item.confirm("CLEAR PORTS  (R)", "CONFIRM CLEAR PORTS?",
                    this::clearSelectedPorts));
            Window ow = ownerWindow();
            if (ow != null) ContextMenuPopup.show(ow, e.getScreenX(), e.getScreenY(), items);
            return;
        }
        List<ContextMenuPopup.Item> items = new ArrayList<>();
        if (pi >= 0) {
            Port pp = editPorts.get(pi);
            items.add(ContextMenuPopup.Item.info("PORT · " + portDisplayName(pp)));
            items.add(new ContextMenuPopup.Item(pp.isBusPort() ? "EDIT BUS NAME" : "EDIT PORT LABEL",
                    () -> openPortLabelEditor(pi)));
            if (pp.isBusPort()) {
                items.add(new ContextMenuPopup.Item("SPLIT BUS", () -> splitBus(pp)));
            } else if (pp.noBus) {
                items.add(new ContextMenuPopup.Item("JOIN AUTO BUS", this::joinAutoBus));
            }
            items.add(new ContextMenuPopup.Item("SET AS IN", () -> applyKindToCells(java.util.Collections.singletonList(idx), Port.Kind.IN, false)));
            items.add(new ContextMenuPopup.Item("SET AS OUT", () -> applyKindToCells(java.util.Collections.singletonList(idx), Port.Kind.OUT, false)));
            items.add(ContextMenuPopup.Item.confirm("REMOVE PORT", "CONFIRM REMOVE PORT?", () -> removePortAt(cx, cy)));
        } else {
            items.add(new ContextMenuPopup.Item("SET AS IN", () -> applyKindToCells(java.util.Collections.singletonList(idx), Port.Kind.IN, false)));
            items.add(new ContextMenuPopup.Item("SET AS OUT", () -> applyKindToCells(java.util.Collections.singletonList(idx), Port.Kind.OUT, false)));
        }
        Window ow = ownerWindow();
        if (ow != null) ContextMenuPopup.show(ow, e.getScreenX(), e.getScreenY(), items);
    }

    // ============================================================
    // Связь «превью ↔ схема»: активный порт, подсказки, линии
    // ============================================================

    private int activePortIndex() {
        if (mode != Mode.EDIT) return -1;
        if (draggingPort) {
            int di = findPortIndexAt(dragCellX, dragCellY);
            if (di >= 0) return di;
        }
        if (hoverPreviewPort >= 0 && hoverPreviewPort < editPorts.size()) return hoverPreviewPort;
        if (hoverSchX >= 0 && hoverSchY >= 0) {
            int pi = findPortIndexAt(hoverSchX, hoverSchY);
            if (pi >= 0) return pi;
        }
        return -1;
    }

    private void refreshHoverVisuals() {
        if (mode != Mode.EDIT) return;
        redrawPreview();
        redrawSchematic();
        redrawOverlay();
    }

    private void redrawOverlay() {
        if (linkCanvas == null || overlayPane == null) return;
        double ow = linkCanvas.getWidth();
        double oh = linkCanvas.getHeight();
        GraphicsContext g = linkCanvas.getGraphicsContext2D();
        g.clearRect(0, 0, Math.max(ow, 1), Math.max(oh, 1));
        if (mode != Mode.EDIT || liveDef == null || editPorts.isEmpty()) return;
        if (ow <= 0 || oh <= 0) return;

        Point2D cur = overlayPane.sceneToLocal(lastSceneX, lastSceneY);
        if (cur == null) return;
        int active = activePortIndex();

        for (int i = 0; i < editPorts.size(); i++) {
            Port p = editPorts.get(i);
            int bx = liveDef.portBlockX(p), by = liveDef.portBlockY(p);

            double pcx = pvOffX + (bx + 0.5) * pvCell;
            double pcy = pvOffY + (by + 0.5) * pvCell;
            if (pcx < 0 || pcy < 0 || pcx > PW || pcy > PH) continue;

            double scx = schOffX + (p.x + 0.5) * schCell;
            double scy = schOffY + (p.y + 0.5) * schCell;
            if (scx < 0 || scy < 0 || scx > SW || scy > SH) continue;

            Point2D ps = overlayPane.sceneToLocal(previewCanvas.localToScene(pcx, pcy));
            Point2D ss = overlayPane.sceneToLocal(schematicCanvas.localToScene(scx, scy));
            if (ps == null || ss == null) continue;

            double d = Math.min(cur.distance(ps), cur.distance(ss));
            boolean isActive = (i == active);
            boolean near = d <= LINK_RADIUS;
            if (!isActive && !near) continue;

            // Цвет линии связи — как у самого порта: IN = bridge, OUT = power
            Color kc = Color.web(p.kind == Port.Kind.IN ? colors.getBridge() : colors.getPower());
            double alpha;
            if (isActive) {
                alpha = 0.95;
            } else {
                alpha = 0.16 + 0.34 * (1.0 - Math.min(1.0, d / LINK_RADIUS));
            }
            double lw = isActive ? 2.6 : 1.4;
            g.setStroke(Color.color(kc.getRed(), kc.getGreen(), kc.getBlue(), alpha));
            g.setLineWidth(lw);
            g.strokeLine(ps.getX(), ps.getY(), ss.getX(), ss.getY());

            double r = isActive ? 4.4 : 2.3;
            g.setFill(Color.color(kc.getRed(), kc.getGreen(), kc.getBlue(),
                    isActive ? 0.95 : Math.min(0.5, alpha + 0.14)));
            g.fillOval(ps.getX() - r, ps.getY() - r, 2 * r, 2 * r);
            g.fillOval(ss.getX() - r, ss.getY() - r, 2 * r, 2 * r);
        }
    }
}
