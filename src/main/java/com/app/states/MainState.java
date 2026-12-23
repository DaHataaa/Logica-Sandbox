package com.app.states;

import com.app.Config;
import com.app.audio.AudioManager;
import com.app.circuit.CircuitCompiler;
import com.app.circuit.CircuitDefinition;
import com.app.circuit.CircuitFactory;
import com.app.circuit.CircuitFastTable;
import com.app.circuit.CircuitInstance;
import com.app.circuit.CircuitPathTable;
import com.app.circuit.CircuitRenderer;
import com.app.core.*;
import com.app.graphics.Camera;
import com.app.graphics.CameraFollower;
import com.app.graphics.GridRenderer;
import com.app.graphics.SpriteManager;
import com.app.graphics.ColorConfig;
import com.app.ui.*;
import javafx.animation.AnimationTimer;
import javafx.geometry.Point2D;
import javafx.scene.Scene;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.TextInputDialog;
import javafx.scene.input.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.paint.Color;
import javafx.scene.canvas.GraphicsContext;
import javafx.stage.Stage;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;

import java.util.List;
import java.util.Optional;

public class MainState implements State {
    private BorderPane root;
    private State nextState;
    private World world;
    private Camera camera;
    private CameraFollower cameraFollower;
    private GridRenderer renderer;
    private BlockPalette palette;
    private SimulationEngine simulationEngine;
    private Selection selection;
    private UndoManager undoManager;
    private String currentMapName;

    private boolean panning = false;
    private double lastMouseX;
    private double lastMouseY;
    private double lastSceneMouseX = 0;
    private double lastSceneMouseY = 0;

    private boolean selecting = false;
    private int selectionStartX = 0;
    private int selectionStartY = 0;
    private boolean previewMode = false;

    private String powerColor;
    private String gridColor;
    private String bridgeColor;
    private boolean deleteMode = false;
    private AnimationTimer deleteTimer;
    private long lastDeleteTickNanos = 0;
    private static final long DELETE_INTERVAL_NANOS = 10_000_000L;

    private int lastPlacedCellX = -1;
    private int lastPlacedCellY = -1;

    private int lastSelectionSoundWidth = -1;
    private int lastSelectionSoundHeight = -1;
    private long lastSelectionSoundNanos = 0;

    private boolean keyboardCursorActive = false;
    private int keyboardCursorX = 0;
    private int keyboardCursorY = 0;

    private boolean fHandledOnPress = false;
    private boolean needsRender = true;
    private long lastFrameNanos = 0;
    private boolean cameraStateInit = false;
    private double lastCamX = 0, lastCamY = 0, lastCamZoom = 0;
    private boolean filterInstalled = false;

    // === DEBUG ===
    private boolean debugOverlay = false;
    private long lastDebugUpdateNanos = 0;
    private static final long DEBUG_UPDATE_INTERVAL_NANOS = 250_000_000L;
    private String[] debugLines = new String[5];
    private double debugBoxW = 640;
    private double debugBoxH = 240;

    private boolean fHeld = false;
    private boolean rHeld = false;
    private long lastSoundNanos = 0;
    private static final long MIN_SOUND_INTERVAL_NANOS = 45_000_000L;
    private static final long SELECTION_SOUND_MIN_INTERVAL = 60_000_000L;

    private boolean rmbCandidate = false;   // ПКМ нажат, ещё не поняли — пан или меню
    private double rmbStartX, rmbStartY;

    private ScriptInterpreter currentInterpreter;

    // === Размещение интегральной схемы из библиотеки ===
    private CircuitDefinition pendingCircuitDef = null;
    private int pendingCircuitRotation = 0;
    private boolean pendingCircuitMirrored = false;
    private int lastCircuitPlacedX = -1;
    private int lastCircuitPlacedY = -1;

    // Fast mode интегральных схем (сессионный кэш на CircuitInstance)
    private final java.util.HashSet<Integer> fastCompiling = new java.util.HashSet<>();
    private String fastToastText = null;
    private int fastToastCircuitId = -1;
    private long fastToastStartNanos = 0L;
    private long fastToastUntilNanos = 0L;

    // Всплывающее подтверждение сохранения карты (Ctrl+S) внизу экрана.
    private String saveToastText = null;
    private boolean saveToastError = false;
    private long saveToastStartNanos = 0L;
    private long saveToastUntilNanos = 0L;
    private boolean saveToastCleared = true;
    private static final long SAVE_TOAST_DURATION_NANOS = 2_500_000_000L;
    private static final long SAVE_TOAST_APPEAR_NANOS = 140_000_000L;
    private static final long SAVE_TOAST_FADE_NANOS = 350_000_000L;
    private volatile boolean stateExited = false;

    // === Countdown перед запуском скрипта ===
    private boolean scriptCountdownActive = false;
    private long scriptCountdownEndNanos = 0L;
    private String scriptCountdownCode = null;
    private javafx.animation.AnimationTimer countdownTimer;

    public static boolean isScriptsDialogOpen = false;

    public MainState() {
        this(null);
    }

    public MainState(String mapName) {
        Config config = Config.getInstance();
        this.currentMapName = mapName;
        this.world = new World();

        if (mapName != null && !mapName.isEmpty()) {
            System.out.println("Loading map: " + mapName);
            MapManager.loadMap(mapName, world);
        }

        this.camera = new Camera(
                config.getWorldSize(),
                SpriteManager.getInstance().getBaseSize(),
                config.getWindowWidth(),
                config.getWindowHeight()
        );
        this.cameraFollower = new CameraFollower(camera);
        this.renderer = new GridRenderer(world, camera);
        this.palette = new BlockPalette();
        this.simulationEngine = new SimulationEngine(world);
        this.selection = new Selection();
        this.undoManager = new UndoManager(world);
        renderer.setCircuitSignalsProvider(simulationEngine::getCircuitSignals);
        renderer.setCircuitSignalVersionProvider(simulationEngine::getCircuitSignalVersion);

        ColorConfig colors = SpriteManager.getInstance().getColors();
        this.powerColor = colors.getPower();
        this.gridColor = colors.getGrid();
        this.bridgeColor = colors.getBridge();

        simulationEngine.setOnTickComplete(null);

        this.root = new BorderPane();
        root.setCenter(renderer.getCanvas());
        root.setRight(palette);

        renderer.getCanvas().widthProperty().bind(
                root.widthProperty().subtract(palette.widthProperty())
        );
        renderer.getCanvas().heightProperty().bind(root.heightProperty());

        palette.setOnSelectionChange(this::onBlockSelected);
        palette.setOnSpeedChange(this::onSpeedChange);
        palette.setCurrentSpeed(simulationEngine.getSpeed());
        palette.updateSimulationStatus(simulationEngine.isRunning());

        renderer.getCanvas().setFocusTraversable(true);
        renderer.getCanvas().setOnMousePressed(e -> renderer.getCanvas().requestFocus());

        // УБРАЛИ слушатель sceneProperty, чтобы не вешать фильтры на общий Scene

        javafx.application.Platform.runLater(() -> {
            if (root.getScene() != null) {
                Stage stage = (Stage) root.getScene().getWindow();
                if (stage != null && currentMapName != null) {
                    stage.setTitle("Logica-Sandbox - " + currentMapName);
                }
                renderer.getCanvas().requestFocus();
            }
        });

        this.debugOverlay = Config.getInstance().isDebugOverlay();
        simulationEngine.setTickProfiling(debugOverlay);
        simulationEngine.setTickSampleEvery(Config.getInstance().getDebugSampleEvery());
        simulationEngine.setAvgWindow(Config.getInstance().getDebugAvgWindow());

        simulationEngine.start();
        initDeleteTimer();

        // Вешаем фильтр на root (он уникален для каждого MainState), а не на Scene
        installKeyboardFilter();
    }

    private void requestRender() { needsRender = true; }

    // ИЗМЕНЕНО: теперь фильтр вешается на root, а не на Scene
    private void installKeyboardFilter() {
        if (filterInstalled) return;
        filterInstalled = true;

        root.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getTarget() instanceof TextInputControl) return;

            KeyCode code = event.getCode();

            if (code == KeyCode.LEFT || code == KeyCode.RIGHT
                    || code == KeyCode.UP || code == KeyCode.DOWN) {
                handleKeyboardCursorMove(code);
                if (fHeld) {
                    handleFAction();
                }
                if (rHeld && keyboardCursorActive) {
                    removeBlockAtCell(keyboardCursorX, keyboardCursorY);
                }
                event.consume();
                return;
            }

            if (code == KeyCode.EQUALS || code == KeyCode.ADD
                    || code == KeyCode.MINUS || code == KeyCode.SUBTRACT) {
                boolean zoomIn = code == KeyCode.EQUALS || code == KeyCode.ADD;
                double zx, zy;

                if (keyboardCursorActive) {
                    zx = camera.worldToScreenX((keyboardCursorX + 0.5) * camera.getBaseCellSize());
                    zy = camera.worldToScreenY((keyboardCursorY + 0.5) * camera.getBaseCellSize());
                } else if (!isMouseOverPalette(lastSceneMouseX, lastSceneMouseY)) {
                    Point2D canvasCoords = getCanvasCoordinates(lastSceneMouseX, lastSceneMouseY);
                    zx = canvasCoords.getX();
                    zy = canvasCoords.getY();
                    if (zx < 0 || zx > renderer.getCanvas().getWidth()
                            || zy < 0 || zy > renderer.getCanvas().getHeight()) {
                        zx = renderer.getCanvas().getWidth() / 2.0;
                        zy = renderer.getCanvas().getHeight() / 2.0;
                    }
                } else {
                    zx = renderer.getCanvas().getWidth() / 2.0;
                    zy = renderer.getCanvas().getHeight() / 2.0;
                }

                camera.zoomAt(zoomIn ? 1.1 : 0.9, zx, zy);
                requestRender();
                event.consume();
                return;
            }

            if (code == KeyCode.F2) {
                openScriptsDialog();
                event.consume();
                return;
            }

            if (code == KeyCode.F3) {
                debugOverlay = !debugOverlay;
                simulationEngine.setTickProfiling(debugOverlay);
                Config.getInstance().setDebugOverlay(debugOverlay);
                Config.getInstance().save();
                requestRender();
                event.consume();
                return;
            }

            if (code == KeyCode.F4) {
                openCircuitLibrary(false);
                event.consume();
                return;
            }

            if (code == KeyCode.F && !event.isControlDown()) {
                if (!fHeld) {
                    fHeld = true;
                    handleFAction();
                }
                event.consume();
                return;
            }

            if (code == KeyCode.R && !event.isControlDown()) {
                if (!rHeld) {
                    rHeld = true;
                    handleRAction();
                }
                event.consume();
                return;
            }
        });

        root.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if (event.getTarget() instanceof TextInputControl) return;

            KeyCode code = event.getCode();
            if (code == KeyCode.F) {
                fHeld = false;
                event.consume();
            } else if (code == KeyCode.R) {
                rHeld = false;
                if (deleteMode) {
                    deleteMode = false;
                    deleteTimer.stop();
                }
                event.consume();
            }
        });
    }

    private void openScriptsDialog() {
        if (isScriptsDialogOpen) {
            System.out.println("[SCRIPT] Dialog already open, ignoring F2");
            return;
        }
        isScriptsDialogOpen = true;

        Stage owner = null;
        if (root.getScene() != null && root.getScene().getWindow() instanceof Stage) {
            owner = (Stage) root.getScene().getWindow();
        }

        ScriptsDialog.show(owner, (code, delaySeconds) -> {
            isScriptsDialogOpen = false;
            startScriptWithCountdown(code, delaySeconds);
        });
    }

    /** Устанавливает клавиатурный курсор в клетку под текущей позицией мыши. */
    private void beginKeyboardCursorAtMouse() {
        int[] cell = getCellUnderSceneCoords(lastSceneMouseX, lastSceneMouseY);
        keyboardCursorX = Math.max(0, Math.min(world.getSize() - 1, cell[0]));
        keyboardCursorY = Math.max(0, Math.min(world.getSize() - 1, cell[1]));
        keyboardCursorActive = true;
        requestRender();
    }

    private void executeScript(String code) {
        if (currentInterpreter != null) {
            currentInterpreter.stop();
            System.out.println("[SCRIPT] Previous script interrupted.");
        }

        currentInterpreter = new ScriptInterpreter(code, this::handleScriptCommand, simulationEngine);

        // Динамический GET — всегда актуальное значение под курсором
        currentInterpreter.setGetProvider(() -> {
            if (keyboardCursorActive && isValidCell(keyboardCursorX, keyboardCursorY)) {
                int layer = world.getCurrentLayer();
                int idx = world.getIdx(layer, keyboardCursorX, keyboardCursorY);
                return worldTypeToScriptId(world.blockTypes[idx]);
            }
            return -1;
        });

        currentInterpreter.setOnComplete(() -> {
            System.out.println("[SCRIPT] Execution finished.");
            currentInterpreter = null;
            javafx.application.Platform.runLater(() -> renderer.getCanvas().requestFocus());
        });

        System.out.println("[SCRIPT] Starting execution...");
        currentInterpreter.start();
    }

    private int worldTypeToScriptId(int worldType) {
        switch (worldType) {
            case World.TYPE_EMPTY:  return 0;
            case World.TYPE_ARROW:  return 1;
            case World.TYPE_GETTER: return 2;
            case World.TYPE_BRIDGE: return 3;
            case World.TYPE_PEG:    return 4;
            case World.TYPE_POWER:  return 5;
            case World.TYPE_NOT:    return 6;
            case World.TYPE_OR:     return 7;
            case World.TYPE_AND:    return 8;
            case World.TYPE_XOR:    return 9;
            case World.TYPE_TEXT:   return 10;
            default:                return -1;
        }
    }

    /** Обработчик "мировых" команд скрипта. */
    private void handleScriptCommand(String command, String[] args) {
        int layer = world.getCurrentLayer();

        // Обновляем lastGetValue перед выполнением любой команды,
        // чтобы GET всегда актуален
        if (currentInterpreter != null) {
            if (isValidCell(keyboardCursorX, keyboardCursorY)) {
                int idx = world.getIdx(layer, keyboardCursorX, keyboardCursorY);
            }
        }

        switch (command) {
            case "RIGHT":
            case "LEFT":
            case "UP":
            case "DOWN": {
                int steps = 1;
                if (args.length > 0) {
                    try { steps = Integer.parseInt(args[0]); } catch (Exception ignored) {}
                }
                ensureKeyboardCursor();
                switch (command) {
                    case "RIGHT": keyboardCursorX += steps; break;
                    case "LEFT":  keyboardCursorX -= steps; break;
                    case "UP":    keyboardCursorY -= steps; break;
                    case "DOWN":  keyboardCursorY += steps; break;
                }
                // Clamp coordinates
                keyboardCursorX = Math.max(0, Math.min(world.getSize() - 1, keyboardCursorX));
                keyboardCursorY = Math.max(0, Math.min(world.getSize() - 1, keyboardCursorY));
                requestRender();
                break;
            }
            case "SET": {
                if (args.length < 1) return;
                int blockId;
                try { blockId = Integer.parseInt(args[0]); } catch (Exception e) { return; }

                String blockName = "";
                // Твоя новая нумерация
                switch (blockId) {
                    case 0: blockName = "0"; break;
                    case 1: blockName = "arrow"; break;
                    case 2: blockName = "getter"; break;
                    case 3: blockName = "bridge"; break;
                    case 4: blockName = "peg"; break;
                    case 5: blockName = "power"; break;
                    case 6: blockName = "not"; break;
                    case 7: blockName = "or"; break;
                    case 8: blockName = "and"; break;
                    case 9: blockName = "xor"; break;
                    case 10: blockName = "text"; break;
                    default: return;
                }

                if (blockName.equals("0")) {
                    removeBlockAtCell(keyboardCursorX, keyboardCursorY);
                } else {
                    BlockType type = findBlockType(blockName);
                    String blockStr = blockName;
                    if (type != null && type.hasDirection()) {
                        Direction dir = palette.getCurrentDirection();
                        blockStr += "_f" + dir.getCode();
                    }
                    if (changeCellWithUndo(layer, keyboardCursorX, keyboardCursorY, blockStr, "script-set")) {
                        simulationEngine.markCellChanged(layer, keyboardCursorX, keyboardCursorY);
                        requestRender();
                    }
                }
                break;
            }
            case "REMOVE": {
                int savedX = keyboardCursorX;
                int savedY = keyboardCursorY;
                if (args.length == 0) {
                    removeBlockAtCell(keyboardCursorX, keyboardCursorY);
                } else if (args.length >= 2) {
                    int w, h;
                    try {
                        w = Integer.parseInt(args[0]);
                        h = Integer.parseInt(args[1]);
                    } catch (Exception e) { return; }

                    undoManager.beginStep("script-remove-area");
                    // ИЗМЕНЕНО: идем ВНИЗ и ВПРАВО
                    for (int dy = 0; dy < h; dy++) {
                        for (int dx = 0; dx < w; dx++) {
                            int cx = savedX + dx;
                            int cy = savedY + dy;
                            if (isValidCell(cx, cy)) {
                                String old = world.getBlock(layer, cx, cy);
                                if (old != null && !old.equals("0")) {
                                    boolean os = world.getSignal(layer, cx, cy);
                                    world.removeBlock(layer, cx, cy);
                                    undoManager.recordChange(layer, cx, cy, old, "0", os, false);
                                }
                            }
                        }
                    }
                    undoManager.commitStep();
                    simulationEngine.markWorldChanged();
                    requestRender();
                }
                // Возврат курсора
                keyboardCursorX = savedX;
                keyboardCursorY = savedY;
                requestRender();
                break;
            }
            case "COPY": {
                if (args.length >= 2) {
                    int savedX = keyboardCursorX;
                    int savedY = keyboardCursorY;
                    int w, h;
                    try {
                        w = Integer.parseInt(args[0]);
                        h = Integer.parseInt(args[1]);
                    } catch (Exception e) { return; }

                    // ИЗМЕНЕНО: выделение идет ВНИЗ и ВПРАВО
                    selection.startSelection(savedX, savedY, layer);
                    selection.updateSelection(savedX + w + 1, savedY + h - 1);
                    selection.finishSelection(world);
                    copySelectionToClipboard();

                    previewMode = true;
                    keyboardCursorX = savedX;
                    keyboardCursorY = savedY;
                    requestRender();
                }
                break;
            }
            case "CUT": {
                if (args.length >= 2) {
                    int savedX = keyboardCursorX;
                    int savedY = keyboardCursorY;
                    int w, h;
                    try {
                        w = Integer.parseInt(args[0]);
                        h = Integer.parseInt(args[1]);
                    } catch (Exception e) { return; }

                    // ИЗМЕНЕНО: выделение идет ВНИЗ и ВПРАВО
                    selection.startSelection(savedX, savedY, layer);
                    selection.updateSelection(savedX + w - 1, savedY + h - 1);
                    selection.finishSelection(world);
                    cutSelectionWithUndo();

                    previewMode = true;
                    simulationEngine.markWorldChanged();
                    keyboardCursorX = savedX;
                    keyboardCursorY = savedY;
                    requestRender();
                }
                break;
            }
            case "PASTE": {
                if (Selection.hasClipboard()) {
                    pasteWithUndo(keyboardCursorX, keyboardCursorY);
                    simulationEngine.markWorldChanged();
                    requestRender();
                }
                break;
            }
            case "DESELECT": {
                previewMode = false;
                selection.clear();
                Selection.resetClipboard();
                requestRender();
                break;
            }
            case "GET": {
                // Значение уже обновлено в начале метода
                break;
            }
            case "OPENFILE": {
                // Обработка файла происходит внутри ScriptInterpreter
                break;
            }
            default:
                System.err.println("[SCRIPT] Unknown command: " + command);
                break;
        }
    }

    /** Поиск BlockType по имени (без учёта регистра). */
    private BlockType findBlockType(String name) {
        for (BlockType t : BlockType.values()) {
            if (t.getName().equalsIgnoreCase(name)) return t;
        }
        return null;
    }

    private boolean changeCellWithUndo(int layer, int x, int y,
                                       String newBlock,
                                       String stepLabel) {
        if (!isValidCell(x, y)) return false;

        String oldBlock = world.getBlock(layer, x, y);
        boolean oldSignal = world.getSignal(layer, x, y);

        if (oldBlock == null) oldBlock = "0";
        if (newBlock == null || newBlock.isEmpty()) newBlock = "0";
        if (oldBlock.equals(newBlock)) return false;

        world.setBlock(layer, x, y, newBlock);
        boolean newSignal = world.getSignal(layer, x, y);

        String actualNew = world.getBlock(layer, x, y);
        if (actualNew == null) actualNew = "0";

        undoManager.beginStep(stepLabel);
        undoManager.recordChange(layer, x, y, oldBlock, actualNew, oldSignal, newSignal);
        undoManager.commitStep();
        return true;
    }

    private void handleRAction() {
        if (selecting || previewMode || panning) return;

        if (keyboardCursorActive) {
            removeBlockAtCell(keyboardCursorX, keyboardCursorY);
            return;
        }

        if (selection.hasSelection()) {
            deleteSelectionWithUndo();
            selection.clear();
            simulationEngine.markWorldChanged();
            AudioManager.getInstance().playCopy();
            requestRender();
            System.out.println("Deleted selected area");
            return;
        }

        deleteMode = true;
        lastDeleteTickNanos = 0;
        deleteTimer.start();
        removeBlockAtSceneCoords(lastSceneMouseX, lastSceneMouseY);
    }

    private void deleteSelectionWithUndo() {
        applyExpandedSelectionBounds();
        int layer = world.getCurrentLayer();
        int minX = Math.min(selection.getStartX(), selection.getEndX());
        int maxX = Math.max(selection.getStartX(), selection.getEndX());
        int minY = Math.min(selection.getStartY(), selection.getEndY());
        int maxY = Math.max(selection.getStartY(), selection.getEndY());

        undoManager.beginStep("delete-selection");
        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                if (!isValidCell(x, y)) continue;
                String oldBlock = world.getBlock(layer, x, y);
                if (oldBlock == null || oldBlock.equals("0")) continue;
                boolean oldSignal = world.getSignal(layer, x, y);
                world.removeBlock(layer, x, y);
                world.setSignal(layer, x, y, false);
                undoManager.recordChange(layer, x, y, oldBlock, "0", oldSignal, false);
            }
        }
        // Схемы, попавшие в область, удаляются целиком
        for (Selection.ClipCircuit cc : collectClipCircuits(minX, minY, maxX, maxY, layer)) {
            int ax = minX + cc.relX;
            int ay = minY + cc.relY;
            CircuitInstance inst = world.getCircuitAt(layer, ax, ay);
            if (inst != null) {
                CircuitInstance removed = world.unregisterCircuit(inst.id);
                undoManager.recordCircuitRemove(removed);
            }
        }
        undoManager.commitStep();
    }

    private void cutSelectionWithUndo() {
        applyExpandedSelectionBounds();
        selection.copyToClipboard();
        int layer = world.getCurrentLayer();
        int minX = Math.min(selection.getStartX(), selection.getEndX());
        int maxX = Math.max(selection.getStartX(), selection.getEndX());
        int minY = Math.min(selection.getStartY(), selection.getEndY());
        int maxY = Math.max(selection.getStartY(), selection.getEndY());
        Selection.setClipboardCircuits(collectClipCircuits(minX, minY, maxX, maxY, layer));

        undoManager.beginStep("cut");
        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                if (!isValidCell(x, y)) continue;
                String oldBlock = world.getBlock(layer, x, y);
                if (oldBlock == null || oldBlock.equals("0")) continue;
                boolean oldSignal = world.getSignal(layer, x, y);
                world.removeBlock(layer, x, y);
                world.setSignal(layer, x, y, false);
                undoManager.recordChange(layer, x, y, oldBlock, "0", oldSignal, false);
            }
        }
        for (Selection.ClipCircuit cc : collectClipCircuits(minX, minY, maxX, maxY, layer)) {
            int ax = minX + cc.relX;
            int ay = minY + cc.relY;
            CircuitInstance inst = world.getCircuitAt(layer, ax, ay);
            if (inst != null) {
                CircuitInstance removed = world.unregisterCircuit(inst.id);
                undoManager.recordCircuitRemove(removed);
            }
        }
        undoManager.commitStep();
    }

    private void handleKeyboardCursorMove(KeyCode code) {
        ensureKeyboardCursor();
        switch (code) {
            case LEFT:  keyboardCursorX--; break;
            case RIGHT: keyboardCursorX++; break;
            case UP:    keyboardCursorY--; break;
            case DOWN:  keyboardCursorY++; break;
            default: return;
        }
        if (keyboardCursorX < 0) keyboardCursorX = 0;
        if (keyboardCursorY < 0) keyboardCursorY = 0;
        if (keyboardCursorX >= world.getSize()) keyboardCursorX = world.getSize() - 1;
        if (keyboardCursorY >= world.getSize()) keyboardCursorY = world.getSize() - 1;
        requestRender();
    }

    private void ensureKeyboardCursor() {
        if (!keyboardCursorActive) {
            int[] cell = getCellUnderSceneCoords(lastSceneMouseX, lastSceneMouseY);
            if (!isValidCell(cell[0], cell[1])) {
                cell[0] = Math.max(0, Math.min(world.getSize() - 1, cell[0]));
                cell[1] = Math.max(0, Math.min(world.getSize() - 1, cell[1]));
            }
            keyboardCursorX = cell[0];
            keyboardCursorY = cell[1];
            keyboardCursorActive = true;
        }
    }

    private int[] getActiveCursorCell() {
        if (keyboardCursorActive) {
            return new int[]{keyboardCursorX, keyboardCursorY};
        }
        return getCellUnderSceneCoords(lastSceneMouseX, lastSceneMouseY);
    }

    private int[] getCellUnderSceneCoords(double sceneX, double sceneY) {
        Point2D canvasCoords = getCanvasCoordinates(sceneX, sceneY);
        double worldX = camera.screenToWorldX(canvasCoords.getX());
        double worldY = camera.screenToWorldY(canvasCoords.getY());
        int base = camera.getBaseCellSize();
        return new int[]{
                (int) Math.floor(worldX / base),
                (int) Math.floor(worldY / base)
        };
    }

    private boolean isValidCell(int cx, int cy) {
        return cx >= 0 && cx < world.getSize() && cy >= 0 && cy < world.getSize();
    }

    private void handleFAction() {
        int[] cell = getActiveCursorCell();
        int cx = cell[0];
        int cy = cell[1];
        if (!isValidCell(cx, cy)) return;

        int layer = world.getCurrentLayer();
        if (pendingCircuitDef != null) {
            placePendingCircuitAt(layer, cx, cy);
            return;
        }
        if (previewMode && Selection.hasClipboard()) {
            pasteWithUndo(cx, cy);
            simulationEngine.markWorldChanged();
            if (canPlaySound()) AudioManager.getInstance().playInsert();
            requestRender();
            return;
        }
        int idx = world.getIdx(layer, cx, cy);

        if (world.blockTypes[idx] == World.TYPE_TEXT) {
            openTextEditor(cx, cy);
        } else if (world.blockTypes[idx] == World.TYPE_CIRCUIT) {
            // схема не редактируется по клеткам
        } else {
            placeBlockAtCell(cx, cy);
        }
    }

    private void openTextEditor(int cellX, int cellY) {
        int layer = world.getCurrentLayer();
        String raw = world.getBlockTexts(layer, cellX, cellY);
        String currentTrue = "";
        String currentFalse = "";

        if (raw != null) {
            int pipe = raw.indexOf('|');
            if (pipe >= 0) {
                currentTrue = raw.substring(0, pipe);
                currentFalse = raw.substring(pipe + 1);
            } else {
                currentTrue = raw;
            }
        } else {
            currentTrue = World.DEFAULT_TEXT_TRUE;
            currentFalse = World.DEFAULT_TEXT_FALSE;
        }

        Stage owner = null;
        if (root.getScene() != null && root.getScene().getWindow() instanceof Stage) {
            owner = (Stage) root.getScene().getWindow();
        }

        TextEditorDialog.Result result =
                TextEditorDialog.show(owner, currentTrue, currentFalse);

        if (result != null) {
            String oldBlock = world.getBlock(layer, cellX, cellY);
            boolean oldSignal = world.getSignal(layer, cellX, cellY);

            world.setBlockTexts(layer, cellX, cellY, result.trueText, result.falseText);

            String newBlock = world.getBlock(layer, cellX, cellY);
            boolean newSignal = world.getSignal(layer, cellX, cellY);

            undoManager.beginStep("edit-text");
            undoManager.recordChange(layer, cellX, cellY, oldBlock, newBlock, oldSignal, newSignal);
            undoManager.commitStep();
            requestRender();

            System.out.println("Text block updated at (" + cellX + ", " + cellY
                    + "): TRUE=\"" + result.trueText + "\" FALSE=\"" + result.falseText + "\"");
        }
        javafx.application.Platform.runLater(() -> renderer.getCanvas().requestFocus());
    }

    private void placeBlockAtCell(int cellX, int cellY) {
        if (!isValidCell(cellX, cellY)) return;

        int layer = world.getCurrentLayer();
        int typeAtCell = world.blockTypes[world.getIdx(layer, cellX, cellY)];
        if (typeAtCell == World.TYPE_TEXT || typeAtCell == World.TYPE_CIRCUIT) return;

        BlockType type = palette.getSelectedBlock();
        Direction dir = palette.getCurrentDirection();
        String blockStr = type.getName();
        if (type.hasDirection()) {
            blockStr += "_f" + dir.getCode();
        }

        if (changeCellWithUndo(layer, cellX, cellY, blockStr, "place")) {
            simulationEngine.markCellChanged(layer, cellX, cellY);
            AudioManager.getInstance().playPlacement();
            requestRender();
        }
    }

    private void removeBlockAtCell(int cellX, int cellY) {
        if (!isValidCell(cellX, cellY)) return;
        int layer = world.getCurrentLayer();
        if (world.blockTypes[world.getIdx(layer, cellX, cellY)] == World.TYPE_CIRCUIT) {
            removeCircuitAtCell(layer, cellX, cellY);
            return;
        }
        if (changeCellWithUndo(layer, cellX, cellY, "0", "remove")) {
            simulationEngine.markCellChanged(layer, cellX, cellY);
            AudioManager.getInstance().playRemove();
            requestRender();
        }
    }

    // ============================================================
    // ИНТЕГРАЛЬНЫЕ СХЕМЫ В РЕДАКТОРЕ
    // ============================================================

    private void rotatePendingCircuit(boolean cw) {
        pendingCircuitRotation = (pendingCircuitRotation + (cw ? 1 : 3)) & 3;
        requestRender();
    }

    private void flipPendingCircuit(boolean horizontal) {
        if (horizontal) pendingCircuitRotation = (-pendingCircuitRotation) & 3;
        else pendingCircuitRotation = (2 - pendingCircuitRotation) & 3;
        pendingCircuitMirrored = !pendingCircuitMirrored;
        requestRender();
    }

    private void cancelCircuitPlacement() {
        pendingCircuitDef = null;
        pendingCircuitRotation = 0;
        pendingCircuitMirrored = false;
        lastCircuitPlacedX = -1;
        lastCircuitPlacedY = -1;
        requestRender();
    }

    private void removeCircuitAtCell(int layer, int cellX, int cellY) {
        CircuitInstance inst = world.getCircuitAt(layer, cellX, cellY);
        if (inst == null) return;
        undoManager.beginStep("remove-circuit");
        CircuitInstance removed = world.unregisterCircuit(inst.id);
        if (removed != null) undoManager.recordCircuitRemove(removed);
        undoManager.commitStep();
        simulationEngine.markWorldChanged();
        if (canPlaySound()) AudioManager.getInstance().playRemove();
        requestRender();
    }

    private void placeCircuitAtScene(double sceneX, double sceneY) {
        if (pendingCircuitDef == null || isMouseOverPalette(sceneX, sceneY)) return;

        Point2D canvasCoords = getCanvasCoordinates(sceneX, sceneY);
        double canvasX = canvasCoords.getX();
        double canvasY = canvasCoords.getY();
        if (canvasX < 0 || canvasX > renderer.getCanvas().getWidth()
                || canvasY < 0 || canvasY > renderer.getCanvas().getHeight()) {
            lastCircuitPlacedX = -1;
            lastCircuitPlacedY = -1;
            return;
        }

        double worldX = camera.screenToWorldX(canvasX);
        double worldY = camera.screenToWorldY(canvasY);
        int baseCellSize = SpriteManager.getInstance().getBaseSize();
        int cellX = (int) Math.floor(worldX / baseCellSize);
        int cellY = (int) Math.floor(worldY / baseCellSize);

        if (!isValidCell(cellX, cellY)) {
            lastCircuitPlacedX = -1;
            lastCircuitPlacedY = -1;
            return;
        }
        if (cellX == lastCircuitPlacedX && cellY == lastCircuitPlacedY) return;
        lastCircuitPlacedX = cellX;
        lastCircuitPlacedY = cellY;

        placePendingCircuitAt(world.getCurrentLayer(), cellX, cellY);
    }

    private boolean placePendingCircuitAt(int layer, int cellX, int cellY) {
        if (pendingCircuitDef == null) return false;
        int rotation = pendingCircuitRotation;
        boolean mirrored = pendingCircuitMirrored;
        if (!world.canPlaceCircuit(pendingCircuitDef, rotation, mirrored, layer, cellX, cellY)) return false;

        undoManager.beginStep("place-circuit");
        CircuitInstance inst = world.registerCircuit(
                new CircuitInstance(0, pendingCircuitDef, cellX, cellY, layer, rotation, mirrored));
        if (inst == null) {
            undoManager.cancelStep();
            return false;
        }
        undoManager.recordCircuitAdd(inst);
        undoManager.commitStep();
        simulationEngine.markWorldChanged();
        if (canPlaySound()) AudioManager.getInstance().playPlacement();
        requestRender();
        return true;
    }

    /** Постановка содержимого буфера обмена (режим «в руках») по ЛКМ, как штамп. */
    private void placeClipboardAtScene(double sceneX, double sceneY) {
        if (!previewMode || !Selection.hasClipboard()) return;
        if (isMouseOverPalette(sceneX, sceneY)) return;

        Point2D canvasCoords = getCanvasCoordinates(sceneX, sceneY);
        double canvasX = canvasCoords.getX();
        double canvasY = canvasCoords.getY();
        if (canvasX < 0 || canvasX > renderer.getCanvas().getWidth()
                || canvasY < 0 || canvasY > renderer.getCanvas().getHeight()) {
            lastPlacedCellX = -1;
            lastPlacedCellY = -1;
            return;
        }

        double worldX = camera.screenToWorldX(canvasX);
        double worldY = camera.screenToWorldY(canvasY);
        int baseCellSize = SpriteManager.getInstance().getBaseSize();
        int cellX = (int) Math.floor(worldX / baseCellSize);
        int cellY = (int) Math.floor(worldY / baseCellSize);
        if (!isValidCell(cellX, cellY)) {
            lastPlacedCellX = -1;
            lastPlacedCellY = -1;
            return;
        }
        if (cellX == lastPlacedCellX && cellY == lastPlacedCellY) return;
        lastPlacedCellX = cellX;
        lastPlacedCellY = cellY;

        pasteWithUndo(cellX, cellY);
        simulationEngine.markWorldChanged();
        if (canPlaySound()) AudioManager.getInstance().playInsert();
        requestRender();
    }

    private List<Selection.ClipCircuit> collectClipCircuits(int minX, int minY, int maxX, int maxY, int layer) {
        List<Selection.ClipCircuit> list = new java.util.ArrayList<>();
        for (CircuitInstance inst : world.getCircuitsSnapshot()) {
            if (inst.layer != layer) continue;
            int ix1 = inst.x;
            int iy1 = inst.y;
            int ix2 = inst.x + inst.getWidth() - 1;
            int iy2 = inst.y + inst.getHeight() - 1;
            if (ix1 >= minX && iy1 >= minY && ix2 <= maxX && iy2 <= maxY) {
                list.add(new Selection.ClipCircuit(inst.def, ix1 - minX, iy1 - minY, inst.rotation, inst.mirrored));
            }
        }
        return list;
    }

    /** Расширяет прямоугольник так, чтобы пересечённые схемы попали в него целиком. */
    private int[] expandBoundsToCircuits(int minX, int minY, int maxX, int maxY, int layer) {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (CircuitInstance inst : world.getCircuitsSnapshot()) {
                if (inst.layer != layer) continue;
                int ix1 = inst.x;
                int iy1 = inst.y;
                int ix2 = inst.x + inst.getWidth() - 1;
                int iy2 = inst.y + inst.getHeight() - 1;
                boolean intersects = !(ix2 < minX || ix1 > maxX || iy2 < minY || iy1 > maxY);
                if (!intersects) continue;
                if (ix1 < minX) { minX = ix1; changed = true; }
                if (iy1 < minY) { minY = iy1; changed = true; }
                if (ix2 > maxX) { maxX = ix2; changed = true; }
                if (iy2 > maxY) { maxY = iy2; changed = true; }
            }
        }
        return new int[]{minX, minY, maxX, maxY};
    }

    /** Расширяет текущее выделение до целых схем и перестраивает его содержимое. */
    private void applyExpandedSelectionBounds() {
        if (!selection.hasSelection()) return;
        int layer = world.getCurrentLayer();
        int minX = Math.min(selection.getStartX(), selection.getEndX());
        int maxX = Math.max(selection.getStartX(), selection.getEndX());
        int minY = Math.min(selection.getStartY(), selection.getEndY());
        int maxY = Math.max(selection.getStartY(), selection.getEndY());
        int[] b = expandBoundsToCircuits(minX, minY, maxX, maxY, layer);
        if (b[0] != minX || b[1] != minY || b[2] != maxX || b[3] != maxY) {
            selection.startSelection(b[0], b[1], layer);
            selection.updateSelection(b[2], b[3]);
            selection.finishSelection(world);
        }
    }

    private void copySelectionToClipboard() {
        if (!selection.hasSelection()) return;
        applyExpandedSelectionBounds();
        selection.copyToClipboard();
        int layer = world.getCurrentLayer();
        int minX = Math.min(selection.getStartX(), selection.getEndX());
        int maxX = Math.max(selection.getStartX(), selection.getEndX());
        int minY = Math.min(selection.getStartY(), selection.getEndY());
        int maxY = Math.max(selection.getStartY(), selection.getEndY());
        Selection.setClipboardCircuits(collectClipCircuits(minX, minY, maxX, maxY, layer));
    }

    private void openCircuitLibrary(boolean createMode) {
        Stage owner = null;
        if (root.getScene() != null && root.getScene().getWindow() instanceof Stage) {
            owner = (Stage) root.getScene().getWindow();
        }

        CircuitDefinition draft = null;
        String message = null;
        boolean messageError = false;

        if (selection.hasSelection() && !previewMode && !selecting) {
            int minX = Math.min(selection.getStartX(), selection.getEndX());
            int maxX = Math.max(selection.getStartX(), selection.getEndX());
            int minY = Math.min(selection.getStartY(), selection.getEndY());
            int maxY = Math.max(selection.getStartY(), selection.getEndY());
            CircuitFactory.BuildResult res = CircuitFactory.fromWorld(
                    world, world.getCurrentLayer(), minX, minY, maxX, maxY);
            if (res.isOk()) {
                draft = res.definition;
            } else {
                message = res.error;
                messageError = true;
            }
        } else if (createMode) {
            message = "Select an area in the editor first (hold E and drag), then press Ctrl+I.";
            messageError = true;
        }

        boolean startCreate = createMode && draft != null;
        CircuitLibraryDialog.Result res = CircuitLibraryDialog.show(owner, draft, startCreate, message, messageError);
        if (res != null && res.placed != null) {
            pendingCircuitDef = res.placed;
            pendingCircuitRotation = 0;
            pendingCircuitMirrored = false;
            lastCircuitPlacedX = -1;
            lastCircuitPlacedY = -1;
            previewMode = false;
            selection.clear();
            Selection.resetClipboard();
            requestRender();
        }
        javafx.application.Platform.runLater(() -> renderer.getCanvas().requestFocus());
    }

    private void drawCircuitPlacementGhost(GraphicsContext gc) {
        if (pendingCircuitDef == null) return;
        int cellX, cellY;
        if (keyboardCursorActive) {
            cellX = keyboardCursorX;
            cellY = keyboardCursorY;
        } else {
            if (isMouseOverPalette(lastSceneMouseX, lastSceneMouseY)) return;
            int[] cell = getCellUnderSceneCoords(lastSceneMouseX, lastSceneMouseY);
            cellX = cell[0];
            cellY = cell[1];
        }
        if (!isValidCell(cellX, cellY)) return;

        int layer = world.getCurrentLayer();
        int rotation = pendingCircuitRotation;
        boolean mirrored = pendingCircuitMirrored;
        boolean valid = world.canPlaceCircuit(pendingCircuitDef, rotation, mirrored, layer, cellX, cellY);

        int baseCell = camera.getBaseCellSize();
        double sx1 = camera.worldToScreenX(cellX * baseCell);
        double sy1 = camera.worldToScreenY(cellY * baseCell);
        double sx2 = camera.worldToScreenX((cellX + 1) * baseCell);
        double cellPx = sx2 - sx1;
        int fw = CircuitInstance.footprintWidth(pendingCircuitDef, rotation);
        int fh = CircuitInstance.footprintHeight(pendingCircuitDef, rotation);

        gc.save();
        try {
            gc.setGlobalAlpha(valid ? 0.92 : 0.5);
            CircuitRenderer.render(gc, pendingCircuitDef, rotation, mirrored, sx1, sy1, cellPx,
                    null, null, 0, false);
        } finally {
            gc.restore();
        }
        gc.setStroke(Color.web(valid ? gridColor : powerColor));
        gc.setLineWidth(3);
        gc.strokeRect(sx1 + 1.5, sy1 + 1.5, fw * cellPx - 3, fh * cellPx - 3);
    }

    private void initDeleteTimer() {
        deleteTimer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                if (!deleteMode) return;
                if (now - lastDeleteTickNanos < DELETE_INTERVAL_NANOS) return;
                lastDeleteTickNanos = now;
                removeBlockAtSceneCoords(lastSceneMouseX, lastSceneMouseY);
            }
        };
    }

    private Point2D getCanvasCoordinates(double sceneX, double sceneY) {
        double canvasX = sceneX - renderer.getCanvas().localToScene(0, 0).getX();
        double canvasY = sceneY - renderer.getCanvas().localToScene(0, 0).getY();
        return new Point2D(canvasX, canvasY);
    }

    private void onSpeedChange() {
        int speed = palette.getCurrentSpeed();
        if (palette.isMaxSpeed()) {
            boolean wasPaused = simulationEngine.isPaused();
            simulationEngine.setUnlimitedSpeed(true);
            if (!wasPaused && !simulationEngine.isRunning()) {
                simulationEngine.start();
                palette.updateSimulationStatus(true);
            } else if (wasPaused) {
                palette.updateSimulationStatus(false);
            }
        } else if (speed == 0) {
            simulationEngine.pause();
            palette.updateSimulationStatus(false);
        } else {
            boolean wasPaused = simulationEngine.isPaused();
            simulationEngine.setUnlimitedSpeed(false);
            simulationEngine.setSpeed(speed);
            if (!wasPaused) {
                if (!simulationEngine.isRunning()) {
                    simulationEngine.start();
                }
                palette.updateSimulationStatus(true);
            } else {
                palette.updateSimulationStatus(false);
            }
        }
        javafx.application.Platform.runLater(() -> renderer.getCanvas().requestFocus());
    }

    private void onBlockSelected() {
        BlockType type = palette.getSelectedBlock();
        System.out.println("Selected: " + type.getName());
    }

    private boolean isMouseOverPalette(double sceneX, double sceneY) {
        double paletteSceneX = palette.localToScene(0, 0).getX();
        double paletteSceneY = palette.localToScene(0, 0).getY();
        double paletteWidth = palette.getWidth();
        double paletteHeight = palette.getHeight();
        return (sceneX >= paletteSceneX && sceneX <= paletteSceneX + paletteWidth &&
                sceneY >= paletteSceneY && sceneY <= paletteSceneY + paletteHeight);
    }

    private void placeBlock(double sceneX, double sceneY) {
        if (isMouseOverPalette(sceneX, sceneY)) return;

        Point2D canvasCoords = getCanvasCoordinates(sceneX, sceneY);
        double canvasX = canvasCoords.getX();
        double canvasY = canvasCoords.getY();

        if (canvasX < 0 || canvasX > renderer.getCanvas().getWidth() ||
                canvasY < 0 || canvasY > renderer.getCanvas().getHeight()) {
            lastPlacedCellX = -1;
            lastPlacedCellY = -1;
            return;
        }

        double worldX = camera.screenToWorldX(canvasX);
        double worldY = camera.screenToWorldY(canvasY);
        int baseCellSize = SpriteManager.getInstance().getBaseSize();
        int cellX = (int) Math.floor(worldX / baseCellSize);
        int cellY = (int) Math.floor(worldY / baseCellSize);

        if (cellX >= 0 && cellX < world.getSize() && cellY >= 0 && cellY < world.getSize()) {
            if (cellX == lastPlacedCellX && cellY == lastPlacedCellY) return;
            lastPlacedCellX = cellX;
            lastPlacedCellY = cellY;

            int layer = world.getCurrentLayer();
            int idx = world.getIdx(layer, cellX, cellY);
            if (world.blockTypes[idx] == World.TYPE_TEXT || world.blockTypes[idx] == World.TYPE_CIRCUIT) return;

            BlockType type = palette.getSelectedBlock();
            Direction dir = palette.getCurrentDirection();
            String blockStr = type.getName();
            if (type.hasDirection()) blockStr += "_f" + dir.getCode();

            if (changeCellWithUndo(layer, cellX, cellY, blockStr, "place")) {
                simulationEngine.markCellChanged(layer, cellX, cellY);
                if (canPlaySound()) {
                    AudioManager.getInstance().playPlacement();
                }
                requestRender();
            }
        } else {
            lastPlacedCellX = -1;
            lastPlacedCellY = -1;
        }
    }

    private void removeBlockAtSceneCoords(double sceneX, double sceneY) {
        if (isMouseOverPalette(sceneX, sceneY)) return;

        Point2D canvasCoords = getCanvasCoordinates(sceneX, sceneY);
        double canvasX = canvasCoords.getX();
        double canvasY = canvasCoords.getY();

        if (canvasX < 0 || canvasX > renderer.getCanvas().getWidth() ||
                canvasY < 0 || canvasY > renderer.getCanvas().getHeight()) {
            return;
        }

        double worldX = camera.screenToWorldX(canvasX);
        double worldY = camera.screenToWorldY(canvasY);
        int baseCellSize = SpriteManager.getInstance().getBaseSize();
        int cellX = (int) Math.floor(worldX / baseCellSize);
        int cellY = (int) Math.floor(worldY / baseCellSize);

        if (cellX >= 0 && cellX < world.getSize() && cellY >= 0 && cellY < world.getSize()) {
            int layer = world.getCurrentLayer();
            if (world.blockTypes[world.getIdx(layer, cellX, cellY)] == World.TYPE_CIRCUIT) {
                removeCircuitAtCell(layer, cellX, cellY);
                return;
            }
            if (changeCellWithUndo(layer, cellX, cellY, "0", "remove")) {
                simulationEngine.markCellChanged(layer, cellX, cellY);
                if (canPlaySound()) {
                    AudioManager.getInstance().playRemove();
                }
                requestRender();
            }
        }
    }

    private void rebuildDebugLines() {
        int dirty   = simulationEngine.getDirtyCount();
        int active  = simulationEngine.getActiveCellsCount();
        int changes = simulationEngine.getPendingChangesCount();
        int props   = simulationEngine.getLastPropagateCalls();
        double lastNs = simulationEngine.getLastTickNs();
        double rbNs   = simulationEngine.getRebuildNs();
        double p1Ns   = simulationEngine.getPhase1Ns();
        double p2Ns   = simulationEngine.getPhase2Ns();
        double propNs = simulationEngine.getPropagateNs();

        double avgTick = simulationEngine.getSnapAvgTickNs();
        double minTick = simulationEngine.getSnapMinTickNs();
        double maxTick = simulationEngine.getSnapMaxTickNs();

        double avgRb   = simulationEngine.getSnapAvgRebuildNs();
        double avgP1   = simulationEngine.getSnapAvgPhase1Ns();
        double avgP2   = simulationEngine.getSnapAvgPhase2Ns();
        double avgProp = simulationEngine.getSnapAvgPropagateNs();

        int avgDirty   = simulationEngine.getSnapAvgDirty();
        int avgActive  = simulationEngine.getSnapAvgActive();
        int avgChanges = simulationEngine.getSnapAvgChanges();
        int avgProps   = simulationEngine.getSnapAvgProps();

        int maxCells   = simulationEngine.getSnapRebuildCellsMax();

        int done  = simulationEngine.getSnapProgressDone();
        int total = simulationEngine.getSnapProgressTotal();
        int every = simulationEngine.getTickSampleEvery();

        debugLines[0] = String.format(
                "profiling: sample every %d ticks | avg window %d samples (%d/%d done)",
                every, total, done, total);
        debugLines[1] = String.format(
                "dirty %6d   active %6d   changes %5d   props %5d   rebuild cells max %d",
                avgDirty, avgActive, avgChanges, avgProps, maxCells);
        debugLines[2] = String.format(
                "tick %8.0f ns   min %8.0f ns   max %8.0f ns",
                avgTick, minTick, maxTick);
        debugLines[3] = String.format(
                "rebuild %8.0f ns   phase1 %8.0f ns   phase2 %8.0f ns",
                avgRb, avgP1, avgP2);
        debugLines[4] = String.format(
                "propagate %8.0f ns", avgProp);

        int maxLen = 0;
        for (String s : debugLines) {
            if (s != null && s.length() > maxLen) maxLen = s.length();
        }
        debugBoxW = maxLen * 8.4 + 24;
        debugBoxH = 5 * 18 + 10 + 6 + 26 + 8 + 6 * 16 + 12;
    }

    private void drawDebugOverlay(GraphicsContext gc) {
        if (debugLines[0] == null) return;

        ColorConfig colors = SpriteManager.getInstance().getColors();
        Font font = Font.font("Monospaced", FontWeight.BOLD, 13);
        gc.setFont(font);

        double x0 = 12;
        double y0 = 12;

        gc.setFill(Color.web(colors.getBackground(), 0.92));
        gc.fillRect(x0, y0, debugBoxW, debugBoxH);

        gc.setStroke(Color.web(colors.getGrid(), 0.6));
        gc.setLineWidth(1);
        gc.strokeRect(x0 + 0.5, y0 + 0.5, debugBoxW - 1, debugBoxH - 1);

        gc.setFill(Color.web(colors.getGrid()));
        gc.setTextAlign(javafx.scene.text.TextAlignment.LEFT);
        gc.setTextBaseline(javafx.geometry.VPos.TOP);

        double ty = y0 + 10;
        int textRows = 5;
        for (int i = 0; i < textRows; i++) {
            if (debugLines[i] != null) gc.fillText(debugLines[i], x0 + 12, ty);
            ty += 18;
        }

        double diagX = x0 + 12;
        double diagY = y0 + 10 + textRows * 18 + 6;
        double diagW = debugBoxW - 24;
        double diagH = 26;
        drawPhaseDiagram(gc, colors, diagX, diagY, diagW, diagH);

        gc.setTextBaseline(javafx.geometry.VPos.BASELINE);
    }

    private void drawPhaseDiagram(GraphicsContext gc, ColorConfig colors,
                                  double x, double y, double w, double h) {
        double avgTick = simulationEngine.getSnapAvgTickNs();
        if (avgTick <= 0) return;

        double rb   = simulationEngine.getSnapAvgRebuildNs();
        double p1   = simulationEngine.getSnapAvgPhase1Ns();
        double p2   = simulationEngine.getSnapAvgPhase2Ns();
        double prop = simulationEngine.getSnapAvgPropagateNs();

        double p2_prop = Math.min(prop, p2);
        double p2_rest = Math.max(0, p2 - p2_prop);

        double sumPhases = rb + p1 + p2;
        double other = Math.max(0, avgTick - sumPhases);
        double total = Math.max(1.0, sumPhases + other);

        double[] parts = { rb, p1, p2_prop, p2_rest, other };
        String[] labels = { "rebuild", "phase1 (compute)", "propagate", "phase2-rest", "other/overhead" };
        Color[] colorsArr = {
                Color.web(colors.getArrow()),
                Color.web(colors.getBridge()),
                Color.web(colors.getOr()),
                Color.web(colors.getAnd()),
                Color.web(colors.getGrid()).interpolate(Color.web(colors.getBackground()), 0.5)
        };

        gc.setFill(Color.web(colors.getBackground(), 0.6));
        gc.fillRect(x, y, w, h);

        int visibleCount = 0;
        for (double p : parts) {
            if (p > 0) visibleCount++;
        }

        double totalGaps = Math.max(0, visibleCount - 1) * 2.0;
        double availW = Math.max(0, w - totalGaps);

        double px = x;
        int drawn = 0;
        for (int i = 0; i < parts.length; i++) {
            double frac = parts[i] / total;
            double segW = frac * availW;
            if (segW <= 0) continue;
            if (segW < 1.0) segW = 1.0;

            gc.setFill(colorsArr[i]);
            gc.fillRect(px, y, segW, h);
            px += segW;
            drawn++;

            if (drawn < visibleCount) {
                gc.setFill(Color.web(colors.getGrid()));
                gc.fillRect(px, y, 2.0, h);
                px += 2.0;
            }
        }

        gc.setStroke(Color.web(colors.getGrid()));
        gc.setLineWidth(1);
        gc.strokeRect(x, y, w, h);

        gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
        gc.setTextBaseline(javafx.geometry.VPos.CENTER);
        gc.setFont(Font.font("Monospaced", FontWeight.BOLD, 11));

        px = x;
        drawn = 0;
        for (int i = 0; i < parts.length; i++) {
            double frac = parts[i] / total;
            double segW = frac * availW;
            if (segW <= 0) continue;
            if (segW < 1.0) segW = 1.0;

            if (segW >= 44) {
                gc.setFill(Color.web(colors.getBackground()));
                gc.fillText(String.format("%.0f%%", frac * 100.0), px + segW / 2, y + h / 2);
            }
            px += segW;
            drawn++;
            if (drawn < visibleCount) {
                px += 2.0;
            }
        }

        gc.setTextAlign(javafx.scene.text.TextAlignment.LEFT);
        gc.setTextBaseline(javafx.geometry.VPos.TOP);
        gc.setFont(Font.font("Monospaced", FontWeight.BOLD, 11));

        double lx = x;
        double ly = y + h + 8;
        for (int i = 0; i < parts.length; i++) {
            double pct = (parts[i] / total) * 100.0;
            gc.setFill(colorsArr[i]);
            gc.fillRect(lx, ly + 2, 10, 10);
            gc.setFill(Color.web(colors.getGrid()));
            gc.fillText(String.format("%s: %.1f%%", labels[i], pct), lx + 16, ly);
            ly += 16;
        }
    }

    private void renderPreview(GraphicsContext gc, int mouseCellX, int mouseCellY) {
        if (!previewMode || !Selection.hasClipboard()) return;

        List<List<String>> clip = Selection.getClipboardBlocks();
        int height = clip.size();
        if (height == 0) return;
        int width = clip.get(0).size();

        int cellScreenSize = camera.getCellScreenSize();
        int baseCell = camera.getBaseCellSize();

        for (int dy = 0; dy < height; dy++) {
            for (int dx = 0; dx < width; dx++) {
                String block = clip.get(dy).get(dx);
                if (block == null || block.equals("0")) continue;

                String spritePart = block;
                int pipe = block.indexOf('|');
                if (pipe >= 0) spritePart = block.substring(0, pipe);

                String[] parts = spritePart.split("_");
                String blockName = parts[0];
                Direction dir = Direction.UP;
                if (parts.length > 1 && parts[1].length() == 2) {
                    dir = Direction.fromChar(parts[1].charAt(1));
                }

                int[] sprite = SpriteManager.getInstance()
                        .getSpriteWithDirection(blockName, cellScreenSize, dir, false);

                if (sprite != null) {
                    int cellX = mouseCellX + dx;
                    int cellY = mouseCellY + dy;
                    double cellScreenX = camera.worldToScreenX(cellX * baseCell);
                    double cellScreenY = camera.worldToScreenY(cellY * baseCell);
                    int ix = (int) Math.round(cellScreenX);
                    int iy = (int) Math.round(cellScreenY);
                    renderer.drawSprite(gc, sprite, cellScreenSize, ix, iy);
                }
            }
        }

        // Призраки схем из буфера обмена
        for (Selection.ClipCircuit cc : Selection.getClipboardCircuits()) {
            int bx = mouseCellX + cc.relX;
            int by = mouseCellY + cc.relY;
            double gx = camera.worldToScreenX(bx * baseCell);
            double gy = camera.worldToScreenY(by * baseCell);
            gc.save();
            try {
                gc.setGlobalAlpha(0.9);
                CircuitRenderer.render(gc, cc.def, cc.rotation, cc.mirrored, gx, gy, cellScreenSize, null, null, 0, false);
            } finally {
                gc.restore();
            }
        }

        double screenX1 = camera.worldToScreenX(mouseCellX * baseCell);
        double screenY1 = camera.worldToScreenY(mouseCellY * baseCell);
        double screenX2 = camera.worldToScreenX((mouseCellX + width) * baseCell);
        double screenY2 = camera.worldToScreenY((mouseCellY + height) * baseCell);

        gc.setStroke(Color.web(gridColor));
        gc.setLineWidth(3);
        gc.strokeRect(screenX1, screenY1, screenX2 - screenX1, screenY2 - screenY1);
    }

    private void saveMap() {
        if (currentMapName == null || currentMapName.isEmpty()) {
            saveAsMap();
        } else {
            performSave(currentMapName);
        }
    }

    private void saveAsMap() {
        TextInputDialog dialog = new TextInputDialog();
        dialog.setTitle("Save Map");
        dialog.setHeaderText("Save current map");
        dialog.setContentText("Map name:");

        Optional<String> result = dialog.showAndWait();
        result.ifPresent(name -> {
            if (!name.trim().isEmpty()) {
                currentMapName = name;
                performSave(currentMapName);
            }
        });
        javafx.application.Platform.runLater(() -> renderer.getCanvas().requestFocus());
    }

    private void performSave(String mapName) {
        if (MapManager.saveMap(mapName, world)) {
            System.out.println("Map saved: " + mapName);
            showSaveToast(true);
            javafx.application.Platform.runLater(() -> {
                if (root.getScene() != null) {
                    Stage stage = (Stage) root.getScene().getWindow();
                    if (stage != null) stage.setTitle("Logica-Sandbox - " + currentMapName);
                }
            });
        } else {
            System.err.println("Failed to save map: " + mapName);
            showSaveToast(false);
        }
    }

    /** Показывает заметное подтверждение сохранения внизу экрана на пару секунд. */
    private void showSaveToast(boolean ok) {
        long now = System.nanoTime();
        saveToastText = ok ? "MAP SAVED" : "SAVE FAILED";
        saveToastError = !ok;
        saveToastCleared = false;
        saveToastStartNanos = now;
        saveToastUntilNanos = now + SAVE_TOAST_DURATION_NANOS;
        requestRender();
    }

    /** Текст последнего подтверждения сохранения (для тестов). */
    public String getSaveToastText() {
        return saveToastText;
    }

    /** Видимо ли сейчас подтверждение сохранения (для тестов). */
    public boolean isSaveToastVisible() {
        return saveToastText != null && System.nanoTime() < saveToastUntilNanos;
    }

    @Override
    public void enter() {
        System.out.println("Entering MainState" + (currentMapName != null ? " - " + currentMapName : ""));
        nextState = this;
        stateExited = false;
        fastCompiling.clear();
        fastToastText = null;
        saveToastText = null;
        saveToastCleared = true;
        saveToastStartNanos = 0L;
        saveToastUntilNanos = 0L;

        previewMode = Selection.hasClipboard();
        if (previewMode) {
            System.out.println("Clipboard has data — preview mode enabled");
        }

        // УБРАЛИ вызов installKeyboardFilter отсюда, он теперь в конструкторе

        palette.updateLayer(world.getCurrentLayer());
        requestRender();
        javafx.application.Platform.runLater(() -> renderer.getCanvas().requestFocus());
    }

    @Override
    public void exit() {
        System.out.println("Exiting MainState");
        stateExited = true;
        fastCompiling.clear();
        fastToastText = null;
        saveToastText = null;
        saveToastCleared = true;
        saveToastStartNanos = 0L;
        saveToastUntilNanos = 0L;
        cancelScriptCountdown(true);
        simulationEngine.forceStop();

        if (deleteTimer != null) deleteTimer.stop();
        if (camera != null) camera.stop();
        if (selection != null) selection.clear();

        previewMode = false;
        keyboardCursorActive = false;
        panning = false;
        deleteMode = false;
        fHeld = false;
        rHeld = false;
        lastPlacedCellX = -1;
        lastPlacedCellY = -1;
        pendingCircuitDef = null;
        pendingCircuitRotation = 0;
        pendingCircuitMirrored = false;
        lastCircuitPlacedX = -1;
        lastCircuitPlacedY = -1;

        // Сбрасываем флаг, чтобы новый MainState мог установить фильтр
        filterInstalled = false;
    }

    @Override
    public void update() {
        long now = System.nanoTime();
        double deltaSeconds = 0;
        if (lastFrameNanos != 0) {
            deltaSeconds = (now - lastFrameNanos) / 1_000_000_000.0;
            if (deltaSeconds > 0.1) deltaSeconds = 0.1;
        }
        lastFrameNanos = now;

        // Пока плашка сохранения видна, она плавно появляется и гаснет — нужен кадр каждый тик.
        // После исчезновения просим ещё один кадр, чтобы стереть её с холста.
        if (saveToastText != null) {
            if (now < saveToastUntilNanos) {
                needsRender = true;
            } else if (!saveToastCleared) {
                saveToastCleared = true;
                needsRender = true;
            }
        }
        // Плавный зум/панорама меняют камеру вне обработчиков ввода — просим кадр сразу
        double camX = camera.getX(), camY = camera.getY(), camZoom = camera.getZoom();
        if (!cameraStateInit || camX != lastCamX || camY != lastCamY || camZoom != lastCamZoom) {
            cameraStateInit = true;
            lastCamX = camX;
            lastCamY = camY;
            lastCamZoom = camZoom;
            needsRender = true;
        }

        if (keyboardCursorActive) {
            double cursorScreenX = camera.worldToScreenX(
                    (keyboardCursorX + 0.5) * camera.getBaseCellSize()
            );
            double cursorScreenY = camera.worldToScreenY(
                    (keyboardCursorY + 0.5) * camera.getBaseCellSize()
            );
            cameraFollower.update(
                    deltaSeconds,
                    cursorScreenX, cursorScreenY,
                    true,
                    CameraFollower.DEAD_ZONE_KEYBOARD,
                    CameraFollower.SMOOTHING_KEYBOARD
            );
            requestRender();
        } else {
            cameraFollower.reset();
        }

        boolean simRunning = simulationEngine.isRunning();
        if (needsRender || simRunning) {
            renderer.render();
            needsRender = false;
        }

        GraphicsContext gc = renderer.getCanvas().getGraphicsContext2D();

        drawFastCircuitHighlights(gc);

        if (pendingCircuitDef != null) {
            drawCircuitPlacementGhost(gc);
        }

        if (previewMode && Selection.hasClipboard()) {
            int previewCellX, previewCellY;
            if (keyboardCursorActive) {
                previewCellX = keyboardCursorX;
                previewCellY = keyboardCursorY;
            } else {
                double worldX = camera.screenToWorldX(lastSceneMouseX);
                double worldY = camera.screenToWorldY(lastSceneMouseY);
                previewCellX = (int) Math.floor(worldX / camera.getBaseCellSize());
                previewCellY = (int) Math.floor(worldY / camera.getBaseCellSize());
            }
            renderPreview(gc, previewCellX, previewCellY);
        }

        if (selecting || selection.hasSelection()) {
            // Оформление как в мастере схем: полупрозрачная заливка bridge + рамка 2 px
            Color selFill = Color.web(bridgeColor, 0.12);
            Color selStroke = Color.web(bridgeColor);

            if (selecting) {
                int endX, endY;
                if (keyboardCursorActive) {
                    endX = keyboardCursorX;
                    endY = keyboardCursorY;
                } else {
                    double worldX = camera.screenToWorldX(lastSceneMouseX);
                    double worldY = camera.screenToWorldY(lastSceneMouseY);
                    endX = (int) Math.floor(worldX / camera.getBaseCellSize());
                    endY = (int) Math.floor(worldY / camera.getBaseCellSize());
                }

                int minX = Math.min(selectionStartX, endX);
                int maxX = Math.max(selectionStartX, endX);
                int minY = Math.min(selectionStartY, endY);
                int maxY = Math.max(selectionStartY, endY);

                int selW = maxX - minX + 1;
                int selH = maxY - minY + 1;

                long nowNs = System.nanoTime();
                boolean sizeChanged = (selW != lastSelectionSoundWidth
                        || selH != lastSelectionSoundHeight);

                if (sizeChanged && nowNs - lastSelectionSoundNanos >= SELECTION_SOUND_MIN_INTERVAL) {
                    lastSelectionSoundWidth = selW;
                    lastSelectionSoundHeight = selH;
                    lastSelectionSoundNanos = nowNs;
                    AudioManager.getInstance().playSelectingTick(selW, selH);
                }

                double screenX1 = camera.worldToScreenX(minX * camera.getBaseCellSize());
                double screenY1 = camera.worldToScreenY(minY * camera.getBaseCellSize());
                double screenX2 = camera.worldToScreenX((maxX + 1) * camera.getBaseCellSize());
                double screenY2 = camera.worldToScreenY((maxY + 1) * camera.getBaseCellSize());

                double rw = screenX2 - screenX1;
                double rh = screenY2 - screenY1;
                if (rw > 2 && rh > 2) {
                    gc.setFill(selFill);
                    gc.fillRect(screenX1, screenY1, rw, rh);
                    gc.setStroke(selStroke);
                    gc.setLineWidth(2);
                    gc.strokeRect(screenX1 + 1, screenY1 + 1, rw - 2, rh - 2);
                }

            } else if (selection.hasSelection() && !previewMode) {
                int minX = Math.min(selection.getStartX(), selection.getEndX());
                int maxX = Math.max(selection.getStartX(), selection.getEndX());
                int minY = Math.min(selection.getStartY(), selection.getEndY());
                int maxY = Math.max(selection.getStartY(), selection.getEndY());

                double screenX1 = camera.worldToScreenX(minX * camera.getBaseCellSize());
                double screenY1 = camera.worldToScreenY(minY * camera.getBaseCellSize());
                double screenX2 = camera.worldToScreenX((maxX + 1) * camera.getBaseCellSize());
                double screenY2 = camera.worldToScreenY((maxY + 1) * camera.getBaseCellSize());

                double rw = screenX2 - screenX1;
                double rh = screenY2 - screenY1;
                if (rw > 2 && rh > 2) {
                    gc.setFill(selFill);
                    gc.fillRect(screenX1, screenY1, rw, rh);
                    gc.setStroke(selStroke);
                    gc.setLineWidth(2);
                    gc.strokeRect(screenX1 + 1, screenY1 + 1, rw - 2, rh - 2);
                }
            }
        }

        if (keyboardCursorActive) {
            double screenX = camera.worldToScreenX(keyboardCursorX * camera.getBaseCellSize());
            double screenY = camera.worldToScreenY(keyboardCursorY * camera.getBaseCellSize());
            double cellSize = camera.getZoom() * camera.getBaseCellSize();

            gc.setStroke(Color.web(gridColor));
            gc.setLineWidth(3);
            gc.strokeRect(screenX + 1, screenY + 1, cellSize - 2, cellSize - 2);
        }

        palette.setActualTps(simulationEngine.getActualTps());

        if (now - lastDebugUpdateNanos >= DEBUG_UPDATE_INTERVAL_NANOS) {
            lastDebugUpdateNanos = now;
            if (debugOverlay) {
                rebuildDebugLines();
            }
        }

        if (debugOverlay) {
            drawDebugOverlay(gc);
        }

        if (scriptCountdownActive) {
            drawScriptCountdown(gc, now);
        }

        if (!fastCompiling.isEmpty()) {
            requestRender();
        }
        drawCircuitFastButtons(gc, now);
        drawFastToast(gc, now);
        drawSaveToast(gc, now);
    }

    // ============================================================
    // Fast mode интегральных схем: кнопка-молния на блоке
    // ============================================================

    private double[] circuitScreenBounds(CircuitInstance inst) {
        if (inst == null) return null;
        inst.initGeometry();
        int base = camera.getBaseCellSize();
        double cellPx = camera.getZoom() * base;
        double sx1 = Math.round(camera.worldToScreenX(inst.x * base));
        double sy1 = Math.round(camera.worldToScreenY(inst.y * base));
        double sx2 = sx1 + inst.getWidth() * cellPx;
        double sy2 = sy1 + inst.getHeight() * cellPx;
        return new double[]{sx1, sy1, sx2, sy2};
    }

    private double[] fastButtonBounds(CircuitInstance inst) {
        if (inst == null || inst.layer != world.getCurrentLayer()) return null;
        double[] b = circuitScreenBounds(inst);
        if (b == null) return null;
        double cellPx = camera.getZoom() * camera.getBaseCellSize();
        if (cellPx < 6) return null;
        double r = cellPx * 0.35;
        double cx = b[2] - cellPx * 0.5;
        double cy = b[1] + cellPx * 0.5;
        double cw = renderer.getCanvas().getWidth();
        double ch = renderer.getCanvas().getHeight();
        if (cx + r < 0 || cy + r < 0 || cx - r > cw || cy - r > ch) return null;
        return new double[]{cx, cy, r, b[0], b[1], b[2], b[3]};
    }

    private CircuitInstance findFastButtonAt(double sceneX, double sceneY) {
        Point2D p = getCanvasCoordinates(sceneX, sceneY);
        List<CircuitInstance> list = world.getCircuitsSnapshot();
        int layer = world.getCurrentLayer();
        for (CircuitInstance inst : list) {
            if (inst.layer != layer) continue;
            double[] b = fastButtonBounds(inst);
            if (b == null) continue;
            double dx = p.getX() - b[0];
            double dy = p.getY() - b[1];
            double rr = b[2] + camera.getZoom() * camera.getBaseCellSize() * 0.08;
            if (dx * dx + dy * dy <= rr * rr) return inst;
        }
        return null;
    }

    private void onFastButtonClicked(CircuitInstance inst) {
        if (inst == null || stateExited || fastCompiling.contains(inst.id)) return;
        if (inst.hasFastTable() || inst.hasFastPath()) {
            inst.fastEnabled = !inst.fastEnabled;
            inst.fastSignalVersion++;
            if (inst.hasFastPath()) {
                showFastToast(inst, inst.fastEnabled ? "PATH MODE ON" : "PATH MODE OFF");
            }
            renderer.invalidateCircuitPreviews();
            simulationEngine.markWorldChanged();
            world.bumpRenderRevision();
            requestRender();
            return;
        }
        final CircuitDefinition def = inst.def;
        fastCompiling.add(inst.id);
        requestRender();
        Thread t = new Thread(() -> {
            CircuitCompiler.Result result = null;
            String err = null;
            try {
                result = CircuitCompiler.compile(def);
            } catch (Throwable ex) {
                err = ex.getClass().getSimpleName() + (ex.getMessage() != null ? ": " + ex.getMessage() : "");
            }
            final CircuitCompiler.Result fr = result;
            final String fe = err;
            javafx.application.Platform.runLater(() -> applyFastCompileResult(inst, def, fr, fe));
        }, "circuit-fast-compile-" + inst.id);
        t.setDaemon(true);
        t.start();
    }

    private void applyFastCompileResult(CircuitInstance inst, CircuitDefinition def,
                                        CircuitCompiler.Result res, String err) {
        fastCompiling.remove(inst.id);
        if (stateExited) return;
        if (world.getCircuitById(inst.id) != inst || inst.def != def) {
            requestRender();
            return;
        }
        if (res == null || !res.ok()) {
            showFastToast(inst, res != null && res.error != null ? res.error : (err != null ? err : "Compile failed"));
            requestRender();
            return;
        }
        if (res.pathMode()) {
            inst.fastTable = null;
            inst.fastPath = res.path;
            inst.fastEnabled = true;
            inst.fastInputMask = 0L;
            inst.fastSignalVersion++;
            renderer.invalidateCircuitPreviews();
            simulationEngine.markWorldChanged();
            world.bumpRenderRevision();
            requestRender();
            showFastToast(inst, "PATH MODE: " + res.path.summary() + " (CYCLE)");
            return;
        }
        inst.fastPath = null;
        inst.fastTable = res.table;
        inst.fastEnabled = true;
        inst.fastInputMask = 0L;
        inst.fastSignalVersion++;
        renderer.invalidateCircuitPreviews();
        simulationEngine.markWorldChanged();
        world.bumpRenderRevision();
        requestRender();
    }

    private void showFastToast(CircuitInstance inst, String message) {
        long now = System.nanoTime();
        String text = "FAST: " + message;
        if (text.length() > 64) text = text.substring(0, 61) + "...";
        fastToastCircuitId = inst.id;
        fastToastText = text.toUpperCase();
        fastToastStartNanos = now;
        fastToastUntilNanos = now + 2_500_000_000L;
    }

    private void drawFastCircuitHighlights(GraphicsContext gc) {
        List<CircuitInstance> list = world.getCircuitsSnapshot();
        if (list.isEmpty()) return;
        int layer = world.getCurrentLayer();
        ColorConfig colors = SpriteManager.getInstance().getColors();
        double cellPx = camera.getZoom() * camera.getBaseCellSize();
        double cw = renderer.getCanvas().getWidth();
        double ch = renderer.getCanvas().getHeight();
        for (CircuitInstance inst : list) {
            if (inst.layer != layer) continue;
            if (!inst.fastEnabled) continue;
            boolean hasTable = inst.fastTable != null && inst.fastTable.def == inst.def;
            boolean hasPath = inst.fastPath != null && inst.fastPath.def == inst.def;
            if (!hasTable && !hasPath) continue;
            Color accent = hasPath ? Color.web(colors.getBridge()) : Color.web(colors.getSignalOn());
            double[] b = circuitScreenBounds(inst);
            if (b == null) continue;
            double x1 = b[0], y1 = b[1], x2 = b[2], y2 = b[3];
            double w = x2 - x1, h = y2 - y1;
            if (cellPx < 4 || w < 12 || h < 12) continue;
            if (x2 < -4 || y2 < -4 || x1 > cw + 4 || y1 > ch + 4) continue;
            double step = cellPx * 0.5;
            double lw = Math.max(0.8, cellPx * 0.055);
            gc.save();
            try {
                gc.beginPath();
                gc.rect(x1, y1, w, h);
                gc.clip();
                gc.setFill(Color.color(accent.getRed(), accent.getGreen(), accent.getBlue(), 0.055));
                gc.fillRect(x1, y1, w, h);
                gc.setStroke(Color.color(accent.getRed(), accent.getGreen(), accent.getBlue(), 0.26));
                gc.setLineWidth(lw);
                for (double off = -h; off <= w + h; off += step) {
                    gc.strokeLine(x1 + off, y1, x1 + off + h, y2);
                }
                for (double off = -h; off <= w + h; off += step) {
                    gc.strokeLine(x1 + off, y2, x1 + off + h, y1);
                }
            } finally {
                gc.restore();
            }
            gc.save();
            try {
                double bw = Math.max(0.8, cellPx * 0.07);
                gc.setStroke(Color.color(accent.getRed(), accent.getGreen(), accent.getBlue(), 0.75));
                gc.setLineWidth(bw);
                // Путевой режим (схема с циклом) — пунктирная рамка, чтобы отличать от табличной предкомпиляции.
                if (hasPath) gc.setLineDashes(Math.max(4.0, cellPx * 0.45), Math.max(2.5, cellPx * 0.28));
                gc.strokeRect(x1 + bw / 2, y1 + bw / 2, Math.max(0.0, w - bw), Math.max(0.0, h - bw));
                if (hasPath) gc.setLineDashes();
            } finally {
                gc.restore();
            }
            if (hasPath && cellPx >= 5 && w >= 44 && h >= 22) {
                gc.save();
                try {
                    double fs = Math.max(8.0, Math.min(11.0, cellPx * 0.40));
                    String tag = "PATH";
                    double tw = tag.length() * fs * 0.68 + 10;
                    double th = fs + 6;
                    double tx = Math.max(x1 + 3, x2 - tw - 3);
                    double ty = y1 + 3;
                    gc.setFill(Color.color(accent.getRed(), accent.getGreen(), accent.getBlue(), 0.94));
                    gc.fillRoundRect(tx, ty, tw, th, 4, 4);
                    gc.setFill(UiKit.contrastOn(accent));
                    gc.setFont(Font.font("Monospaced", FontWeight.BOLD, fs));
                    gc.setTextAlign(javafx.scene.text.TextAlignment.LEFT);
                    gc.setTextBaseline(javafx.geometry.VPos.CENTER);
                    gc.fillText(tag, tx + 5, ty + th / 2.0 + 0.5);
                } finally {
                    gc.restore();
                }
            }
        }
    }

    private void drawCircuitFastButtons(GraphicsContext gc, long now) {
        List<CircuitInstance> list = world.getCircuitsSnapshot();
        if (list.isEmpty()) return;
        ColorConfig colors = SpriteManager.getInstance().getColors();
        int layer = world.getCurrentLayer();
        double cellPx = camera.getZoom() * camera.getBaseCellSize();
        double baseLw = Math.max(1.0, cellPx * 0.065);
        for (CircuitInstance inst : list) {
            if (inst.layer != layer) continue;
            double[] b = fastButtonBounds(inst);
            if (b == null) continue;
            double cx = b[0], cy = b[1], r = b[2];
            boolean hasTable = inst.fastTable != null && inst.fastTable.def == inst.def;
            boolean hasPath = inst.fastPath != null && inst.fastPath.def == inst.def;
            boolean hasPlan = hasTable || hasPath;
            boolean on = hasPlan && inst.fastEnabled;
            boolean compiling = fastCompiling.contains(inst.id);
            boolean errorFlash = !on && fastToastText != null && fastToastCircuitId == inst.id && now < fastToastUntilNanos;
            gc.save();
            try {
                Color boltColor;
                if (errorFlash) {
                    Color warn = Color.web(colors.getPower());
                    gc.setFill(Color.web(colors.getPower(), 0.25));
                    gc.fillOval(cx - r, cy - r, r * 2, r * 2);
                    gc.setStroke(warn);
                    gc.setLineWidth(baseLw * 1.25);
                    gc.strokeOval(cx - r, cy - r, r * 2, r * 2);
                    boltColor = warn;
                } else if (compiling) {
                    double pulse = 0.55 + 0.35 * Math.sin(now / 120_000_000.0);
                    gc.setFill(Color.web(colors.getBackground(), 0.88));
                    gc.fillOval(cx - r, cy - r, r * 2, r * 2);
                    gc.setStroke(Color.web(colors.getArrow(), pulse));
                    gc.setLineWidth(baseLw * 1.1);
                    gc.strokeOval(cx - r, cy - r, r * 2, r * 2);
                    boltColor = Color.web(colors.getArrow(), pulse);
                } else if (on) {
                    Color sig = hasPath ? Color.web(colors.getBridge()) : Color.web(colors.getSignalOn());
                    gc.setFill(sig);
                    gc.fillOval(cx - r, cy - r, r * 2, r * 2);
                    gc.setStroke(Color.web(colors.getBackground(), 0.9));
                    gc.setLineWidth(baseLw);
                    gc.strokeOval(cx - r, cy - r, r * 2, r * 2);
                    if (hasPath) {
                        // Путевой режим: дополнительное кольцо вокруг кнопки.
                        gc.setStroke(UiKit.contrastOn(sig));
                        gc.setLineWidth(Math.max(1.0, baseLw * 0.55));
                        gc.strokeOval(cx - r * 0.68, cy - r * 0.68, r * 1.36, r * 1.36);
                    }
                    boltColor = UiKit.contrastOn(sig);
                } else {
                    gc.setFill(Color.web(colors.getBackground(), 0.88));
                    gc.fillOval(cx - r, cy - r, r * 2, r * 2);
                    Color stroke = hasTable
                            ? Color.web(colors.getArrow(), 0.85)
                            : hasPath ? Color.web(colors.getBridge(), 0.9) : Color.web(colors.getGrid(), 0.65);
                    gc.setStroke(stroke);
                    gc.setLineWidth(baseLw * 0.9);
                    gc.strokeOval(cx - r, cy - r, r * 2, r * 2);
                    boltColor = stroke;
                }
                gc.setFill(boltColor);
                double[] px = {
                        cx + 0.15 * r, cx - 0.45 * r, cx - 0.05 * r,
                        cx - 0.20 * r, cx + 0.45 * r, cx + 0.05 * r
                };
                double[] py = {
                        cy - 0.70 * r, cy + 0.05 * r, cy + 0.05 * r,
                        cy + 0.70 * r, cy - 0.10 * r, cy - 0.10 * r
                };
                gc.fillPolygon(px, py, 6);
            } finally {
                gc.restore();
            }
        }
    }

    private void drawFastToast(GraphicsContext gc, long now) {
        if (fastToastText == null || now >= fastToastUntilNanos) return;
        CircuitInstance inst = world.getCircuitById(fastToastCircuitId);
        if (inst == null || inst.layer != world.getCurrentLayer()) return;
        double[] sb = circuitScreenBounds(inst);
        if (sb == null) return;
        double cw = renderer.getCanvas().getWidth();
        double ch = renderer.getCanvas().getHeight();
        if (cw <= 0 || ch <= 0) return;
        double remain = fastToastUntilNanos - now;
        double alpha = Math.min(1.0, remain / 350_000_000.0);
        gc.save();
        try {
            gc.setFont(Font.font("Monospaced", FontWeight.BOLD, 11));
            double tw = fastToastText.length() * 6.8 + 18.0;
            double th = 22.0;
            double centerX = (sb[0] + sb[2]) / 2.0;
            double x = Math.max(4.0, Math.min(cw - tw - 4.0, centerX - tw / 2.0));
            double y = sb[1] - th - 6.0;
            if (y < 4.0) y = Math.min(ch - th - 4.0, sb[3] + 6.0);
            gc.setGlobalAlpha(alpha);
            ColorConfig colors = SpriteManager.getInstance().getColors();
            Color toastBg = Color.web(colors.getBackground()).interpolate(Color.web(colors.getGrid()), 0.08);
            gc.setFill(Color.color(toastBg.getRed(), toastBg.getGreen(), toastBg.getBlue(), 0.96));
            gc.fillRoundRect(x, y, tw, th, 6, 6);
            gc.setStroke(Color.web(colors.getPower(), 0.9));
            gc.setLineWidth(1.2);
            gc.strokeRoundRect(x + 0.5, y + 0.5, tw - 1.0, th - 1.0, 6, 6);
            gc.setFill(UiKit.readableOn(toastBg, Color.web(colors.getGrid()), 4.8));
            gc.setTextAlign(javafx.scene.text.TextAlignment.LEFT);
            gc.setTextBaseline(javafx.geometry.VPos.CENTER);
            gc.fillText(fastToastText, x + 9.0, y + th / 2.0 + 0.5);
        } finally {
            gc.restore();
        }
    }

    /** Подтверждение сохранения: сплошная плашка внизу по центру, гаснет за 0.35 с до конца. */
    private void drawSaveToast(GraphicsContext gc, long now) {
        if (saveToastText == null || now >= saveToastUntilNanos) return;
        double cw = renderer.getCanvas().getWidth();
        double ch = renderer.getCanvas().getHeight();
        if (cw <= 0 || ch <= 0) return;
        double elapsed = Math.max(0.0, (double) (now - saveToastStartNanos));
        double appear = Math.min(1.0, elapsed / SAVE_TOAST_APPEAR_NANOS);
        double appearEase = 1.0 - Math.pow(1.0 - appear, 3.0);
        double remain = saveToastUntilNanos - now;
        double fade = Math.max(0.0, Math.min(1.0, remain / SAVE_TOAST_FADE_NANOS));
        double alpha = Math.min(appearEase, fade);
        if (alpha <= 0.001) return;
        // Лёгкий подъём снизу при появлении (8 px) — минималистично и не мешает полю карты.
        double rise = (1.0 - appearEase) * 8.0;
        ColorConfig colors = SpriteManager.getInstance().getColors();
        Color accent = saveToastError ? Color.web(colors.getPower()) : Color.web(colors.getSignalOn());
        String text = saveToastText;
        gc.save();
        try {
            gc.setFont(Font.font("Monospaced", FontWeight.BOLD, 15));
            double tw = text.length() * 9.2 + 38.0;
            double th = 40.0;
            double x = Math.max(10.0, (cw - tw) / 2.0);
            double y = Math.max(24.0, ch - 72.0) + rise;
            gc.setGlobalAlpha(alpha);
            gc.setFill(Color.color(0, 0, 0, 0.28));
            gc.fillRoundRect(x + 2, y + 3, tw, th, 10, 10);
            gc.setFill(accent);
            gc.fillRoundRect(x, y, tw, th, 10, 10);
            gc.setStroke(Color.web(colors.getGrid(), 0.9));
            gc.setLineWidth(1.5);
            gc.strokeRoundRect(x + 0.75, y + 0.75, tw - 1.5, th - 1.5, 10, 10);
            gc.setFill(UiKit.contrastOn(accent));
            gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
            gc.setTextBaseline(javafx.geometry.VPos.CENTER);
            gc.fillText(text, x + tw / 2.0, y + th / 2.0 + 0.5);
        } finally {
            gc.restore();
        }
    }

    /** Обратный отсчёт до старта скрипта: компактный, полупрозрачный, внизу по центру. */
    private void drawScriptCountdown(GraphicsContext gc, long nowNanos) {
        ColorConfig colors = SpriteManager.getInstance().getColors();
        double cw = renderer.getCanvas().getWidth();
        double ch = renderer.getCanvas().getHeight();
        if (cw <= 0 || ch <= 0) return;

        long remaining = scriptCountdownEndNanos - nowNanos;
        if (remaining < 0) remaining = 0;

        // Формат: секунды.десятые (например, 2.5)
        double secs = remaining / 1_000_000_000.0;
        String text = String.format("%.1f", secs);

        // Размеры плашки (меньше предыдущего варианта)
        double boxW = Math.max(100, cw * 0.12);
        double boxH = boxW * 0.45;

        // Позиция: центр по горизонтали, но смещено вниз (80% высоты экрана)
        double bx = (cw - boxW) / 2.0;
        double by = ch * 0.80;

        // Фон-плашка (более прозрачный)
        gc.setFill(Color.web(colors.getBackground(), 0.6));
        gc.fillRoundRect(bx, by, boxW, boxH, 12, 12);

        // Рамка (тоньше и менее яркая)
        gc.setStroke(Color.web(colors.getSignalOn(), 0.7));
        gc.setLineWidth(2);
        gc.strokeRoundRect(bx, by, boxW, boxH, 12, 12);

        // Цифры
        Font font = Font.font("Monospaced", FontWeight.BOLD, boxH * 0.6);
        gc.setFont(font);
        gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
        gc.setTextBaseline(javafx.geometry.VPos.CENTER);
        gc.setFill(Color.web(colors.getSignalOn()));
        gc.fillText(text, cw / 2.0, by + boxH / 2.0);
    }

    /**
     * Запуск скрипта с обратным отсчётом.
     */
    private void startScriptWithCountdown(String code, int delaySeconds) {
        // Отменяем предыдущий отсчёт, если он ещё идёт
        cancelScriptCountdown(false);
        renderer.getCanvas().requestFocus();

        if (delaySeconds <= 0) {
            beginKeyboardCursorAtMouse();
            executeScript(code);
            return;
        }

        scriptCountdownActive = true;
        scriptCountdownCode = code;
        scriptCountdownEndNanos = System.nanoTime() + delaySeconds * 1_000_000_000L;

        if (countdownTimer == null) {
            countdownTimer = new AnimationTimer() {
                @Override
                public void handle(long now) {
                    if (!scriptCountdownActive) { stop(); return; }

                    long remaining = scriptCountdownEndNanos - now;
                    if (remaining <= 0) {
                        scriptCountdownActive = false;
                        stop();

                        String c = scriptCountdownCode;
                        scriptCountdownCode = null;

                        // Курсор клавиатуры — точно под мышь, прямо перед запуском
                        beginKeyboardCursorAtMouse();
                        executeScript(c);
                        return;
                    }
                    requestRender(); // перерисовываем кадр с цифрами отсчёта
                }
            };
        }
        countdownTimer.start();
        requestRender();
    }

    /** Прерывает активный обратный отсчёт (и, опционально, выполняющийся скрипт). */
    private void cancelScriptCountdown(boolean alsoStopScript) {
        if (countdownTimer != null) countdownTimer.stop();
        scriptCountdownActive = false;
        scriptCountdownCode = null;

        if (alsoStopScript && currentInterpreter != null) {
            currentInterpreter.stop();
            currentInterpreter = null;
        }
        requestRender();
    }

    @Override
    public void handleKeyPressed(KeyEvent event) {
        // Обработка Ctrl-комбинаций
        if (event.isControlDown()) {
            KeyCode code = event.getCode();

            // Создать схему из выделения
            if (code == KeyCode.I && !event.isShiftDown()) {
                openCircuitLibrary(true);
                event.consume();
                return;
            }

            // Undo/Redo
            if (code == KeyCode.Z) {
                if (event.isShiftDown()) {
                    if (undoManager.redo()) {
                        simulationEngine.markWorldChanged();
                        if (canPlaySound()) {
                            AudioManager.getInstance().playInsert();
                        }
                        requestRender();
                        System.out.println("Redo");
                    }
                } else {
                    if (undoManager.undo()) {
                        simulationEngine.markWorldChanged();
                        if (canPlaySound()) {
                            AudioManager.getInstance().playRemove();
                        }
                        requestRender();
                        System.out.println("Undo");
                    }
                }
                event.consume();
                return;
            }

            // Rotate CW (Ctrl+D)
            if (code == KeyCode.D) {
                if (pendingCircuitDef != null) {
                    rotatePendingCircuit(true);
                    event.consume();
                    return;
                }
                boolean hasSel = selection.hasSelection();
                boolean hasClip = Selection.hasClipboard() || previewMode;
                if (hasSel || hasClip) {
                    applyTransform(hasSel, hasClip, TransformKind.ROTATE_CW, MainState::rotateCw);
                    if (canPlaySound()) AudioManager.getInstance().playSelect(); // или другой звук
                    event.consume();
                    return;
                }
            }

            // Rotate CCW (Ctrl+A)
            if (code == KeyCode.A) {
                if (pendingCircuitDef != null) {
                    rotatePendingCircuit(false);
                    event.consume();
                    return;
                }
                boolean hasSel = selection.hasSelection();
                boolean hasClip = Selection.hasClipboard() || previewMode;
                if (hasSel || hasClip) {
                    applyTransform(hasSel, hasClip, TransformKind.ROTATE_CCW, MainState::rotateCcw);
                    if (canPlaySound()) AudioManager.getInstance().playSelect();
                    event.consume();
                    return;
                }
            }

            // Save As (Ctrl+Shift+S)
            if (event.isShiftDown()) {
                if (code == KeyCode.S) {
                    saveAsMap();
                    event.consume();
                    return;
                }
            } else {
                // Save (Ctrl+S)
                if (code == KeyCode.S) {
                    saveMap();
                    event.consume();
                    return;
                }
            }
        }

        // Обработка Shift-комбинаций (без Ctrl)
        if (event.isShiftDown() && !event.isControlDown()) {
            KeyCode code = event.getCode();
            boolean hasSel = selection.hasSelection();
            boolean hasClip = Selection.hasClipboard() || previewMode;

            // Flip V (Shift+W or Shift+S) - вертикальное отражение
            if (code == KeyCode.W || code == KeyCode.S) {
                if (pendingCircuitDef != null) {
                    flipPendingCircuit(false);
                    event.consume();
                    return;
                }
                if (hasSel || hasClip) {
                    applyTransform(hasSel, hasClip, TransformKind.FLIP_V, MainState::flipV);
                    if (canPlaySound()) AudioManager.getInstance().playSelect();
                    event.consume();
                    return;
                }
            }

            // Flip H (Shift+A or Shift+D) - горизонтальное отражение
            if (code == KeyCode.A || code == KeyCode.D) {
                if (pendingCircuitDef != null) {
                    flipPendingCircuit(true);
                    event.consume();
                    return;
                }
                if (hasSel || hasClip) {
                    applyTransform(hasSel, hasClip, TransformKind.FLIP_H, MainState::flipH);
                    if (canPlaySound()) AudioManager.getInstance().playSelect();
                    event.consume();
                    return;
                }
            }
        }

        // Остальные клавиши (без модификаторов Ctrl/Shift)
        switch (event.getCode()) {
            case ESCAPE:
                // ESC не отменяет выделение и не очищает буфер обмена:
                // можно скопировать, выйти в меню и вставить в другую карту.
                if (pendingCircuitDef != null) {
                    cancelCircuitPlacement();
                    return;
                }
                if (scriptCountdownActive) {
                    cancelScriptCountdown(false);
                    return;
                }
                nextState = new HubState();
                break;

            case H:
                HelpDialog.show();
                javafx.application.Platform.runLater(() -> renderer.getCanvas().requestFocus());
                break;

            case SPACE:
                if (simulationEngine.isRunning()) {
                    simulationEngine.pause();
                    palette.updateSimulationStatus(false);
                } else {
                    simulationEngine.start();
                    palette.updateSimulationStatus(true);
                }
                break;

            case E:
                if (!selecting) {
                    selecting = true;
                    if (keyboardCursorActive) {
                        selectionStartX = keyboardCursorX;
                        selectionStartY = keyboardCursorY;
                    } else {
                        double worldX = camera.screenToWorldX(lastSceneMouseX);
                        double worldY = camera.screenToWorldY(lastSceneMouseY);
                        selectionStartX = (int) Math.floor(worldX / camera.getBaseCellSize());
                        selectionStartY = (int) Math.floor(worldY / camera.getBaseCellSize());
                    }
                    selection.startSelection(selectionStartX, selectionStartY, world.getCurrentLayer());
                    lastSelectionSoundWidth = -1;
                    lastSelectionSoundHeight = -1;
                    lastSelectionSoundNanos = 0;
                }
                break;

            case T:
                world.nextLayer();
                palette.updateLayer(world.getCurrentLayer());
                requestRender();
                break;

            case G:
                world.previousLayer();
                palette.updateLayer(world.getCurrentLayer());
                requestRender();
                break;

            case W:
                palette.setDirection(Direction.UP);
                break;

            case A:
                // Если не Shift+A (который уже обработан выше как Flip H), то просто направление
                if (!event.isShiftDown()) {
                    palette.setDirection(Direction.LEFT);
                }
                break;

            case S:
                // Если не Shift+S (который уже обработан выше как Flip V), то просто направление
                if (!event.isShiftDown()) {
                    palette.setDirection(Direction.DOWN);
                }
                break;

            case D:
                // Если не Ctrl+D и не Shift+D (уже обработаны выше)
                if (!event.isControlDown() && !event.isShiftDown()) {
                    if (pendingCircuitDef != null) {
                        cancelCircuitPlacement();
                    } else if (previewMode) {
                        previewMode = false;
                        selection.clear();
                        Selection.resetClipboard();
                        if (canPlaySound()) {
                            AudioManager.getInstance().playDeselect();
                        }
                        requestRender();
                    } else if (selection.hasSelection()) {
                        selection.clear();
                        if (canPlaySound()) {
                            AudioManager.getInstance().playDeselect();
                        }
                        requestRender();
                    } else {
                        palette.setDirection(Direction.RIGHT);
                    }
                }
                break;

            case X:
                if (selection.hasSelection() && !previewMode && !selecting) {
                    cutSelectionWithUndo();
                    simulationEngine.markWorldChanged();
                    previewMode = true;
                    if (canPlaySound()) {
                        AudioManager.getInstance().playCopy();
                    }
                    requestRender();
                    System.out.println("Cut: selection removed, buffer filled, preview mode activated");
                }
                break;

            case C:
                if (selection.hasSelection() && !previewMode && !selecting) {
                    copySelectionToClipboard();
                    previewMode = true;
                    if (canPlaySound()) {
                        AudioManager.getInstance().playCopy();
                    }
                    requestRender();
                    System.out.println("Copy: buffer filled, preview mode activated");
                }
                break;

            case V:
                if (pendingCircuitDef != null) {
                    if (keyboardCursorActive) {
                        if (isValidCell(keyboardCursorX, keyboardCursorY)) {
                            placePendingCircuitAt(world.getCurrentLayer(), keyboardCursorX, keyboardCursorY);
                        }
                    } else {
                        int[] cell = getCellUnderSceneCoords(lastSceneMouseX, lastSceneMouseY);
                        if (isValidCell(cell[0], cell[1])) {
                            placePendingCircuitAt(world.getCurrentLayer(), cell[0], cell[1]);
                        }
                    }
                } else if (Selection.hasClipboard()) {
                    int px, py;
                    if (keyboardCursorActive) {
                        px = keyboardCursorX;
                        py = keyboardCursorY;
                    } else {
                        double worldX = camera.screenToWorldX(lastSceneMouseX);
                        double worldY = camera.screenToWorldY(lastSceneMouseY);
                        px = (int) Math.floor(worldX / camera.getBaseCellSize());
                        py = (int) Math.floor(worldY / camera.getBaseCellSize());
                    }
                    pasteWithUndo(px, py);
                    simulationEngine.markWorldChanged();
                    if (canPlaySound()) {
                        AudioManager.getInstance().playInsert();
                    }
                    requestRender();
                }
                break;

            case DIGIT1: palette.setSelectedIndex(0); break;
            case DIGIT2: palette.setSelectedIndex(1); break;
            case DIGIT3: palette.setSelectedIndex(2); break;
            case DIGIT4: palette.setSelectedIndex(3); break;
            case DIGIT5: palette.setSelectedIndex(4); break;
            case DIGIT6: palette.setSelectedIndex(5); break;
            case DIGIT7: palette.setSelectedIndex(6); break;
            case DIGIT8: palette.setSelectedIndex(7); break;
            case DIGIT9: palette.setSelectedIndex(8); break;
            case DIGIT0: palette.setSelectedIndex(9); break;

            default: break;
        }
    }

    private void pasteWithUndo(int px, int py) {
        List<List<String>> clip = Selection.getClipboardBlocks();
        if (clip.isEmpty() && Selection.getClipboardCircuits().isEmpty()) return;

        int h = clip.size();
        int w = h > 0 ? clip.get(0).size() : 0;
        int layer = world.getCurrentLayer();

        undoManager.beginStep("paste");
        for (int dy = 0; dy < h; dy++) {
            for (int dx = 0; dx < w; dx++) {
                int x = px + dx;
                int y = py + dy; // Уже ВНИЗ и ВПРАВО
                if (!isValidCell(x, y)) continue;

                String nb = clip.get(dy).get(dx);
                if (nb == null || nb.equals("0")) continue;
                if (world.blockTypes[world.getIdx(layer, x, y)] == World.TYPE_CIRCUIT) continue;

                String ob = world.getBlock(layer, x, y);
                boolean os = world.getSignal(layer, x, y);

                world.setBlock(layer, x, y, nb);
                boolean ns = world.getSignal(layer, x, y);

                undoManager.recordChange(layer, x, y, ob, nb, os, ns);
            }
        }
        // Схемы из буфера ставим поверх (их клетки в сетке блоков — нули)
        for (Selection.ClipCircuit cc : Selection.getClipboardCircuits()) {
            int tx = px + cc.relX;
            int ty = py + cc.relY;
            if (!world.canPlaceCircuit(cc.def, cc.rotation, cc.mirrored, layer, tx, ty)) continue;
            CircuitInstance added = world.registerCircuit(
                    new CircuitInstance(0, cc.def, tx, ty, layer, cc.rotation, cc.mirrored));
            if (added != null) undoManager.recordCircuitAdd(added);
        }
        undoManager.commitStep();
    }

    private static Direction rotateCw(Direction d) {
        switch (d) {
            case UP: return Direction.RIGHT;
            case RIGHT: return Direction.DOWN;
            case DOWN: return Direction.LEFT;
            case LEFT: return Direction.UP;
        }
        return d;
    }

    private static Direction rotateCcw(Direction d) {
        switch (d) {
            case UP: return Direction.LEFT;
            case LEFT: return Direction.DOWN;
            case DOWN: return Direction.RIGHT;
            case RIGHT: return Direction.UP;
        }
        return d;
    }

    private static Direction flipH(Direction d) {
        switch (d) {
            case LEFT: return Direction.RIGHT;
            case RIGHT: return Direction.LEFT;
            default: return d;
        }
    }

    private static Direction flipV(Direction d) {
        switch (d) {
            case UP: return Direction.DOWN;
            case DOWN: return Direction.UP;
            default: return d;
        }
    }

    private boolean transformSelection(java.util.function.UnaryOperator<Direction> dirOp,
                                       TransformKind kind) {
        if (!selection.hasSelection()) return false;
        applyExpandedSelectionBounds();

        int layer = world.getCurrentLayer();
        int minX = selection.getStartX();
        int maxX = selection.getEndX();
        int minY = selection.getStartY();
        int maxY = selection.getEndY();

        int w = maxX - minX + 1;
        int h = maxY - minY + 1;

        List<CircuitInstance> circuitsIn = new java.util.ArrayList<>();
        for (CircuitInstance inst : world.getCircuitsSnapshot()) {
            if (inst.layer != layer) continue;
            inst.initGeometry();
            if (inst.x >= minX && inst.y >= minY
                    && inst.x + inst.getWidth() - 1 <= maxX
                    && inst.y + inst.getHeight() - 1 <= maxY) {
                circuitsIn.add(inst);
            }
        }
        boolean isRot = (kind == TransformKind.ROTATE_CW || kind == TransformKind.ROTATE_CCW);

        String[][] src = new String[h][w];
        boolean[][] srcSignal = new boolean[h][w];

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                String b = world.getBlock(layer, minX + x, minY + y);
                src[y][x] = (b == null) ? "0" : b;
                srcSignal[y][x] = world.getSignal(layer, minX + x, minY + y);
            }
        }

        int newW = isRot ? h : w;
        int newH = isRot ? w : h;
        String[][] dst = new String[newH][newW];
        boolean[][] dstSignal = new boolean[newH][newW];

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int nx, ny;
                switch (kind) {
                    case ROTATE_CW:  nx = h - 1 - y; ny = x;         break;
                    case ROTATE_CCW: nx = y;         ny = w - 1 - x; break;
                    case FLIP_H:     nx = w - 1 - x; ny = y;         break;
                    case FLIP_V:     nx = x;         ny = h - 1 - y; break;
                    default:         nx = x;         ny = y;         break;
                }
                dst[ny][nx] = transformBlockString(src[y][x], dirOp);
                dstSignal[ny][nx] = srcSignal[y][x];
            }
        }

        // Новые позиции и ориентации схем после преобразования области
        final class NewCircuit {
            CircuitDefinition def;
            int x, y, rot;
            boolean mir;
        }
        List<NewCircuit> newCircuits = new java.util.ArrayList<>();
        for (CircuitInstance inst : circuitsIn) {
            int fw = inst.getWidth();
            int fh = inst.getHeight();
            int relX = inst.x - minX;
            int relY = inst.y - minY;
            int newRot, nx, ny;
            boolean newMir = inst.mirrored;
            switch (kind) {
                case ROTATE_CW:
                    newRot = (inst.rotation + 1) & 3;
                    nx = h - relY - fh;
                    ny = relX;
                    break;
                case ROTATE_CCW:
                    newRot = (inst.rotation + 3) & 3;
                    nx = relY;
                    ny = w - relX - fw;
                    break;
                case FLIP_H:
                    newRot = (-inst.rotation) & 3;
                    newMir = !newMir;
                    nx = w - relX - fw;
                    ny = relY;
                    break;
                case FLIP_V:
                    newRot = (2 - inst.rotation) & 3;
                    newMir = !newMir;
                    nx = relX;
                    ny = h - relY - fh;
                    break;
                default:
                    newRot = inst.rotation;
                    nx = relX;
                    ny = relY;
                    break;
            }
            NewCircuit nc = new NewCircuit();
            nc.def = inst.def;
            nc.x = minX + nx;
            nc.y = minY + ny;
            nc.rot = newRot;
            nc.mir = newMir;

            int nfw = CircuitInstance.footprintWidth(nc.def, newRot);
            int nfh = CircuitInstance.footprintHeight(nc.def, newRot);
            if (nc.x < 0 || nc.y < 0
                    || nc.x + nfw > world.getSize() || nc.y + nfh > world.getSize()) {
                return false;
            }
            // Вне старой области клетки под новую схему должны быть свободны
            for (int oy = 0; oy < nfh; oy++) {
                for (int ox = 0; ox < nfw; ox++) {
                    int wx = nc.x + ox, wy = nc.y + oy;
                    boolean inOldArea = wx >= minX && wx <= maxX && wy >= minY && wy <= maxY;
                    if (!inOldArea) {
                        int idx = world.getIdx(layer, wx, wy);
                        if (world.blockTypes[idx] != World.TYPE_EMPTY) return false;
                    }
                }
            }
            newCircuits.add(nc);
        }

        undoManager.beginStep("transform");

        // 1) Снимаем старые схемы
        for (CircuitInstance inst : circuitsIn) {
            CircuitInstance removed = world.unregisterCircuit(inst.id);
            if (removed != null) undoManager.recordCircuitRemove(removed);
        }

        // 2) Очищаем старую область от блоков
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int wx = minX + x, wy = minY + y;
                String ob = world.getBlock(layer, wx, wy);
                boolean os = world.getSignal(layer, wx, wy);
                if (ob != null && !ob.equals("0")) {
                    world.removeBlock(layer, wx, wy);
                    undoManager.recordChange(layer, wx, wy, ob, "0", os, false);
                }
            }
        }

        // 3) Пишем новые блоки (клетки будущих схем в dst уже нулевые)
        for (int y = 0; y < newH; y++) {
            for (int x = 0; x < newW; x++) {
                int wx = minX + x, wy = minY + y;
                if (!isValidCell(wx, wy)) continue;
                String nb = dst[y][x];
                if (nb == null || nb.equals("0")) continue;
                int cellIdx = world.getIdx(layer, wx, wy);
                if (world.blockTypes[cellIdx] == World.TYPE_CIRCUIT) continue;

                String ob = world.getBlock(layer, wx, wy);
                boolean os = world.getSignal(layer, wx, wy);
                world.setBlock(layer, wx, wy, nb);
                boolean ns = world.getSignal(layer, wx, wy);
                undoManager.recordChange(layer, wx, wy, ob, nb, os, ns);
            }
        }

        // 4) Ставим преобразованные схемы
        for (NewCircuit nc : newCircuits) {
            CircuitInstance added = world.registerCircuit(
                    new CircuitInstance(0, nc.def, nc.x, nc.y, layer, nc.rot, nc.mir));
            if (added != null) undoManager.recordCircuitAdd(added);
        }

        undoManager.commitStep();

        // Обновляем рамку выделения под новые размеры
        selection.startSelection(minX, minY, layer);
        selection.updateSelection(minX + newW - 1, minY + newH - 1);
        selection.finishSelection(world);

        simulationEngine.markWorldChanged();
        requestRender();
        return true;
    }

    private boolean transformClipboard(java.util.function.UnaryOperator<Direction> dirOp,
                                       TransformKind kind) {
        List<List<String>> clip = Selection.getClipboardBlocks();
        if (clip == null || clip.isEmpty()) return false;

        int h = clip.size();
        int w = clip.get(0).size();

        boolean isRot = (kind == TransformKind.ROTATE_CW || kind == TransformKind.ROTATE_CCW);
        List<Selection.ClipCircuit> oldCircuits = new java.util.ArrayList<>(Selection.getClipboardCircuits());

        // 1) Новая геометрия
        String[][] src = new String[h][w];
        for (int y = 0; y < h; y++) {
            List<String> row = clip.get(y);
            for (int x = 0; x < w; x++) {
                src[y][x] = (x < row.size()) ? row.get(x) : "0";
            }
        }

        int newH = isRot ? w : h;
        int newW = isRot ? h : w;
        String[][] dst = new String[newH][newW];

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                String b = src[y][x];
                if (b == null) b = "0";

                int nx, ny;
                switch (kind) {
                    case ROTATE_CW:  nx = h - 1 - y; ny = x;          break;
                    case ROTATE_CCW: nx = y;         ny = w - 1 - x;  break;
                    case FLIP_H:     nx = w - 1 - x; ny = y;          break;
                    case FLIP_V:     nx = x;         ny = h - 1 - y;  break;
                    default:         nx = x;         ny = y;          break;
                }
                dst[ny][nx] = transformBlockString(b, dirOp);
            }
        }

        // 2) Схемы в буфере: позиции и ориентация
        List<Selection.ClipCircuit> newCircuits = new java.util.ArrayList<>();
        for (Selection.ClipCircuit cc : oldCircuits) {
            int fw = CircuitInstance.footprintWidth(cc.def, cc.rotation);
            int fh = CircuitInstance.footprintHeight(cc.def, cc.rotation);
            int newRot, nx, ny;
            boolean newMir = cc.mirrored;
            switch (kind) {
                case ROTATE_CW:
                    newRot = (cc.rotation + 1) & 3;
                    nx = h - cc.relY - fh;
                    ny = cc.relX;
                    break;
                case ROTATE_CCW:
                    newRot = (cc.rotation + 3) & 3;
                    nx = cc.relY;
                    ny = w - cc.relX - fw;
                    break;
                case FLIP_H:
                    newRot = (-cc.rotation) & 3;
                    newMir = !newMir;
                    nx = w - cc.relX - fw;
                    ny = cc.relY;
                    break;
                case FLIP_V:
                    newRot = (2 - cc.rotation) & 3;
                    newMir = !newMir;
                    nx = cc.relX;
                    ny = h - cc.relY - fh;
                    break;
                default:
                    newRot = cc.rotation;
                    nx = cc.relX;
                    ny = cc.relY;
                    break;
            }
            newCircuits.add(new Selection.ClipCircuit(cc.def, nx, ny, newRot, newMir));
        }

        // 3) Записываем обратно в буфер (мутация in-place)
        clip.clear();
        for (int y = 0; y < newH; y++) {
            List<String> row = new java.util.ArrayList<>(newW);
            for (int x = 0; x < newW; x++) {
                row.add(dst[y][x] != null ? dst[y][x] : "0");
            }
            clip.add(row);
        }
        Selection.setClipboardCircuits(newCircuits);

        requestRender();
        return true;
    }

    /** Поворот/флип одной строки блока "<name>_<state><dir>" → новое направление. */
    private static String transformBlockString(String b,
                                               java.util.function.UnaryOperator<Direction> dirOp) {
        if (b == null || b.equals("0")) return b;
        if (b.startsWith("text_") || b.equals("power") || b.equals("peg")) return b;

        int us = b.indexOf('_');
        if (us < 0 || us + 2 >= b.length()) return b;

        String name = b.substring(0, us);
        char state = b.charAt(us + 1);
        char dirC = b.charAt(us + 2);

        Direction d = Direction.fromChar(dirC);
        Direction nd = dirOp.apply(d);

        if (nd == d) return b;
        return name + "_" + state + nd.getCode();
    }

    private enum TransformKind { ROTATE_CW, ROTATE_CCW, FLIP_H, FLIP_V }

    private void showEditorContextMenu(double screenX, double screenY) {
        Stage owner = null;
        if (root.getScene() != null && root.getScene().getWindow() instanceof Stage) {
            owner = (Stage) root.getScene().getWindow();
        }
        if (owner == null) return;

        boolean hasSel = selection.hasSelection();
        boolean hasClip = Selection.hasClipboard() || previewMode;

        java.util.List<ContextMenuPopup.Item> items = new java.util.ArrayList<>();

        // ===== СХЕМА В РУКАХ: повороты/отражения призрака =====
        if (pendingCircuitDef != null) {
            items.add(new ContextMenuPopup.Item("ROTATE CW  (Ctrl+D)", () -> rotatePendingCircuit(true)));
            items.add(new ContextMenuPopup.Item("ROTATE CCW  (Ctrl+A)", () -> rotatePendingCircuit(false)));
            items.add(new ContextMenuPopup.Item("FLIP H  (Shift+A / D)", () -> flipPendingCircuit(true)));
            items.add(new ContextMenuPopup.Item("FLIP V  (Shift+W / S)", () -> flipPendingCircuit(false)));
            ContextMenuPopup.show(owner, screenX, screenY, items);
            return;
        }

        if (!hasSel && !hasClip) return;

        // ===== РЕЖИМ "В РУКАХ" (буфер) =====
        if (hasClip) {
            items.add(new ContextMenuPopup.Item("PASTE", () -> {
                int[] c = getActiveCursorCell();
                if (isValidCell(c[0], c[1])) {
                    pasteWithUndo(c[0], c[1]);
                    simulationEngine.markWorldChanged();
                    requestRender();
                }
            }));
        }

        // ===== РЕЖИМ "ВЫДЕЛЕНО" (буфера нет) =====
        else if (hasSel) {
            items.add(new ContextMenuPopup.Item("SAVE AS CIRCUIT  (Ctrl+I)", () -> openCircuitLibrary(true)));
            items.add(new ContextMenuPopup.Item("COPY", () -> {
                copySelectionToClipboard();
                previewMode = true;
                requestRender();
            }));
            items.add(new ContextMenuPopup.Item("CUT", () -> {
                cutSelectionWithUndo();
                previewMode = true;
                requestRender();
            }));
            items.add(ContextMenuPopup.Item.confirm("REMOVE", "CONFIRM REMOVE?", () -> {
                deleteSelectionWithUndo();
                selection.clear();
                simulationEngine.markWorldChanged();
                requestRender();
            }));
        }

        items.add(new ContextMenuPopup.Item("ROTATE CW",
                () -> applyTransform(hasSel, hasClip, TransformKind.ROTATE_CW, MainState::rotateCw)));
        items.add(new ContextMenuPopup.Item("ROTATE CCW",
                () -> applyTransform(hasSel, hasClip, TransformKind.ROTATE_CCW, MainState::rotateCcw)));
        items.add(new ContextMenuPopup.Item("FLIP H",
                () -> applyTransform(hasSel, hasClip, TransformKind.FLIP_H, MainState::flipH)));
        items.add(new ContextMenuPopup.Item("FLIP V",
                () -> applyTransform(hasSel, hasClip, TransformKind.FLIP_V, MainState::flipV)));

        ContextMenuPopup.show(owner, screenX, screenY, items);
    }

    private void applyTransform(boolean hasSel, boolean hasClip,
                                TransformKind kind,
                                java.util.function.UnaryOperator<Direction> dirOp) {
        if (hasClip) transformClipboard(dirOp, kind);
        else if (hasSel) transformSelection(dirOp, kind);
        requestRender();
    }

    private boolean canPlaySound() {
        long now = System.nanoTime();
        if (now - lastSoundNanos < MIN_SOUND_INTERVAL_NANOS) {
            return false;
        }
        lastSoundNanos = now;
        return true;
    }

    @Override
    public void handleKeyReleased(KeyEvent event) {
        if (event.getCode() == KeyCode.E && selecting) {
            selecting = false;
            int endX, endY;
            if (keyboardCursorActive) {
                endX = keyboardCursorX;
                endY = keyboardCursorY;
            } else {
                double worldX = camera.screenToWorldX(lastSceneMouseX);
                double worldY = camera.screenToWorldY(lastSceneMouseY);
                endX = (int) Math.floor(worldX / camera.getBaseCellSize());
                endY = (int) Math.floor(worldY / camera.getBaseCellSize());
            }
            selection.updateSelection(endX, endY);
            selection.finishSelection(world);

            if (canPlaySound()) {
                AudioManager.getInstance().playSelect();
            }
            requestRender();

            System.out.println("Selection finished: size "
                    + selection.getWidth() + "x" + selection.getHeight());
        }
    }

    @Override
    public void handleMousePressed(MouseEvent event) {
        lastSceneMouseX = event.getSceneX();
        lastSceneMouseY = event.getSceneY();

        if (keyboardCursorActive) {
            keyboardCursorActive = false;
            cameraFollower.reset();
            requestRender();
        }

        lastPlacedCellX = -1;
        lastPlacedCellY = -1;

        boolean overPalette = isMouseOverPalette(event.getSceneX(), event.getSceneY());

        if (event.getButton() == MouseButton.SECONDARY) {
            if (!overPalette) {
                rmbCandidate = true;
                rmbStartX = event.getSceneX();
                rmbStartY = event.getSceneY();
                lastMouseX = event.getSceneX();
                lastMouseY = event.getSceneY();
            }
        } else if (event.getButton() == MouseButton.PRIMARY) {
            if (!overPalette && !selecting && !deleteMode) {
                CircuitInstance fastHit = findFastButtonAt(event.getSceneX(), event.getSceneY());
                if (fastHit != null) {
                    onFastButtonClicked(fastHit);
                    return;
                }
                int[] cell = getCellUnderSceneCoords(event.getSceneX(), event.getSceneY());
                int layer = world.getCurrentLayer();

                if (pendingCircuitDef != null) {
                    lastCircuitPlacedX = -1;
                    lastCircuitPlacedY = -1;
                    placeCircuitAtScene(event.getSceneX(), event.getSceneY());
                } else if (previewMode && Selection.hasClipboard()) {
                    // Содержимое в руках ставится по ЛКМ (как штамп), пока не нажата D/Esc
                    lastPlacedCellX = -1;
                    lastPlacedCellY = -1;
                    placeClipboardAtScene(event.getSceneX(), event.getSceneY());
                } else if (isValidCell(cell[0], cell[1]) &&
                        world.blockTypes[world.getIdx(layer, cell[0], cell[1])] == World.TYPE_TEXT) {
                    openTextEditor(cell[0], cell[1]);
                } else {
                    placeBlock(event.getSceneX(), event.getSceneY());
                }
            }
        }
    }

    @Override
    public void handleMouseReleased(MouseEvent event) {
        if (event.getButton() == MouseButton.SECONDARY) {
            if (rmbCandidate) {
                rmbCandidate = false;
                showEditorContextMenu(event.getScreenX(), event.getScreenY());
            }
            panning = false;
            renderer.getCanvas().setCursor(javafx.scene.Cursor.DEFAULT);
        }

        if (event.getButton() == MouseButton.PRIMARY) {
            lastPlacedCellX = -1;
            lastPlacedCellY = -1;
            lastCircuitPlacedX = -1;
            lastCircuitPlacedY = -1;
        }
    }

    @Override
    public void handleMouseDragged(MouseEvent event) {
        lastSceneMouseX = event.getSceneX();
        lastSceneMouseY = event.getSceneY();

        boolean overPalette = isMouseOverPalette(event.getSceneX(), event.getSceneY());

        if (event.getButton() == MouseButton.SECONDARY && rmbCandidate && !overPalette) {
            double dx = event.getSceneX() - rmbStartX;
            double dy = event.getSceneY() - rmbStartY;
            if (Math.hypot(dx, dy) > 4.0) {
                panning = true;
                rmbCandidate = false;
                renderer.getCanvas().setCursor(javafx.scene.Cursor.CLOSED_HAND);
            }
        }

        if (panning && !overPalette) {
            double dx = event.getSceneX() - lastMouseX;
            double dy = event.getSceneY() - lastMouseY;
            camera.moveScreen(dx, dy);
            lastMouseX = event.getSceneX();
            lastMouseY = event.getSceneY();
            requestRender();
        } else if (event.getButton() == MouseButton.PRIMARY && !overPalette
                && !selecting && !deleteMode) {
            if (pendingCircuitDef != null) {
                placeCircuitAtScene(event.getSceneX(), event.getSceneY());
            } else if (previewMode && Selection.hasClipboard()) {
                placeClipboardAtScene(event.getSceneX(), event.getSceneY());
            } else if (!previewMode) {
                placeBlock(event.getSceneX(), event.getSceneY());
            }
        }

        if (selecting) {
            requestRender();
        }
        if (previewMode) {
            requestRender();
        }
    }

    @Override
    public void handleMouseMoved(MouseEvent event) {
        lastSceneMouseX = event.getSceneX();
        lastSceneMouseY = event.getSceneY();

        if (!panning && !selecting && !deleteMode) {
            CircuitInstance fastHit = findFastButtonAt(event.getSceneX(), event.getSceneY());
            if (fastHit != null) {
                renderer.getCanvas().setCursor(javafx.scene.Cursor.HAND);
            } else if (renderer.getCanvas().getCursor() == javafx.scene.Cursor.HAND) {
                renderer.getCanvas().setCursor(javafx.scene.Cursor.DEFAULT);
            }
        }

        if (previewMode || selecting || keyboardCursorActive || pendingCircuitDef != null) {
            requestRender();
        }
    }

    @Override
    public void handleScroll(ScrollEvent event) {
        lastSceneMouseX = event.getSceneX();
        lastSceneMouseY = event.getSceneY();

        double deltaY = event.getDeltaY();
        if (deltaY == 0) return;

        double factor = deltaY > 0 ? 1.1 : 0.9;
        // Якорь зума — именно координаты холста (сцена может быть смещена сайдбаром/палитрой).
        Point2D cp = getCanvasCoordinates(event.getSceneX(), event.getSceneY());
        double ax = cp.getX(), ay = cp.getY();
        if (ax < 0 || ay < 0 || ax > renderer.getCanvas().getWidth() || ay > renderer.getCanvas().getHeight()) {
            ax = renderer.getCanvas().getWidth() / 2.0;
            ay = renderer.getCanvas().getHeight() / 2.0;
        }
        camera.zoom(factor, ax, ay);
        requestRender();
    }

    @Override
    public State getNextState() {
        return nextState;
    }

    @Override
    public BorderPane getRoot() {
        return root;
    }
}