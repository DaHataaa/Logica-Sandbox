package com.app.states;

import com.app.AppVersion;
import com.app.Config;
import com.app.StyleManager;
import com.app.audio.AudioManager;
import com.app.circuit.CircuitDefinition;
import com.app.circuit.CircuitLibrary;
import com.app.content.AdminSession;
import com.app.content.ContentInstaller;
import com.app.content.ContentItem;
import com.app.content.ContentPreviewLoader;
import com.app.content.ContentPublisher;
import com.app.content.ContentService;
import com.app.content.ContentState;
import com.app.content.LibraryEntry;
import com.app.content.LibraryIndex;
import com.app.content.LibraryPreviewRenderer;
import com.app.core.MapManager;
import com.app.core.World;
import com.app.graphics.ColorConfig;
import com.app.graphics.DefaultTheme;
import com.app.graphics.SpriteManager;
import com.app.graphics.TexturePackIO;
import com.app.ui.CircuitLibraryDialog;
import com.app.ui.ContextMenuPopup;
import com.app.ui.HelpDialog;
import com.app.ui.ScriptsDialog;
import com.app.ui.TexturePackEditorDialog;
import com.app.ui.UiKit;
import com.app.ui.UpdateDialog;
import com.app.update.UpdateInfo;
import com.app.update.UpdateService;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.PixelReader;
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
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import java.awt.Desktop;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Главное окно приложения (хаб): единая лента локального и онлайн-контента
 * (карты, схемы, текстурпаки), настройки и встроенный редактор схем в одном окне.
 */
public class HubState implements State {
    public enum Area {
        LIBRARY("MY LIBRARY", "Local files & subscriptions"),
        ONLINE("ONLINE", "Catalog");

        final String title;
        final String subtitle;

        Area(String title, String subtitle) {
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    /** Подфильтр внутри My library: только независимые локальные файлы или подписанные копии из каталога. */
    public enum OriginFilter {
        ALL("ALL"),
        LOCAL("LOCAL ONLY"),
        SUBSCRIBED("SUBSCRIBED");

        final String label;

        OriginFilter(String label) {
            this.label = label;
        }
    }

    public enum KindFilter {
        ALL("ALL"), MAPS("MAPS"), CIRCUITS("CIRCUITS"), SCRIPTS("SCRIPTS"), PACKS("TEXTURE PACKS");

        final String label;

        KindFilter(String label) {
            this.label = label;
        }
    }

    public enum Mode { LIBRARY, SETTINGS, EDITOR }

    private enum SettingsSection {
        ALL("ALL SECTIONS"), GAMEPLAY("GAMEPLAY"), VIDEO("VIDEO"), AUDIO("AUDIO"),
        ADVANCED("ADVANCED"), UPDATES("UPDATES");

        final String title;

        SettingsSection(String title) {
            this.title = title;
        }
    }

    private enum ConflictChoice { REPLACE, KEEP_BOTH, CANCEL }

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final double CARD_W = 342, CARD_BAND_H = 139;
    private static final double CARD_MIN_W = 300, CARD_MAX_W = 430, CARD_GAP = 12, CARD_ASPECT = 640.0 / 260.0;
    private static final double DETAIL_W = 318, DETAIL_BAND_H = 129;
    private static final double SIDE_W = 248, DETAIL_PANE_W = 372;
    private static final double EDITOR_W = 1560, EDITOR_H = 920;
    private static final int SETTINGS_FIELD_W = 124;
    private static final int SETTINGS_GROUP_W = 700;

    private static final String[] RESOLUTIONS = {
            "1280x720", "1366x768", "1600x900", "1920x1080", "2560x1440", "3840x2160"
    };

    private static final String[] PALETTE_ORDER = {
            "background", "grid", "signal_on", "arrow", "getter", "bridge", "peg",
            "power", "not", "or", "and", "xor", "text"
    };

    private final BorderPane root = new BorderPane();
    private State nextState = this;

    private Mode mode = Mode.LIBRARY;
    private SettingsSection settingsSection = SettingsSection.ALL;

    // ===== Палитра (обновляется при смене текстурпака) =====
    private ColorConfig rawColors;
    private ColorConfig colors;
    private Color bg, grid, signal, power, peg, bridge;

    // ===== Сервисы =====
    private final Config config = Config.getInstance();
    private final ContentService service = ContentService.get();
    private final ContentState state = ContentState.get();
    private final Runnable serviceListener = () -> Platform.runLater(this::onCatalogChanged);
    private final Runnable updateListener = () -> {
        refreshUpdateButton();
        refreshUpdateUi();
    };
    private boolean serviceListenerAttached = false;

    // ===== Состояние библиотеки =====
    private LibraryIndex index;
    private Area area = Area.LIBRARY;
    private KindFilter kindFilter = KindFilter.ALL;
    private OriginFilter originFilter = OriginFilter.ALL;
    private boolean updatesOnly = false;
    private String query = "";
    private String selectedKey = null;
    private String busyKey = null;
    private double busyProgress = 0;
    private String busyMessage = "";
    private String notice = "";
    private boolean noticeError = false;
    private String deleteArmedKey = null;
    private String resetArmedKey = null;
    private String unsubscribeArmedKey = null;
    private boolean newMapForm = false;
    private String renameKey = null;
    private double savedScrollV = 0;
    private String pendingScrollKey = null;
    private double cardWidth = CARD_W;
    private double cardBandH = CARD_BAND_H;
    private PauseTransition cardsRelayoutTimer;

    // ===== Админ-режим и публикация в репозиторий =====
    private boolean adminPanelOpen = false;
    private boolean adminBusy = false;
    private String adminError = "";
    private String publishKey = null;
    private PublishDraft publishDraft = null;
    private boolean publishBusy = false;
    private double publishProgress = 0;
    private String publishMessage = "";
    private String publishError = "";
    private int publishConflictVersion = 0;
    private boolean publishWasInfoOnly = false;
    private String publishLocalFile = "";
    private boolean publishFromLocal = false;
    private String catalogRemoveArmedKey = null;
    private String catalogBusyKey = null;
    private double catalogProgress = 0;
    private String catalogMessage = "";

    // Запоминаем состояние библиотеки между заходами в карту (ESC из редактора карты возвращает сюда же).
    private static Area lastArea = Area.LIBRARY;
    private static KindFilter lastKindFilter = KindFilter.ALL;
    private static OriginFilter lastOriginFilter = OriginFilter.ALL;
    private static boolean lastUpdatesOnly = false;
    private static String lastQuery = "";
    private static String lastSelectedKey = null;
    private static double lastScrollV = 0;
    private static boolean hasLastLibraryState = false;

    private static final class PublishDraft {
        String key;
        ContentItem.Kind kind;
        boolean infoOnly = false;
        String title = "";
        String author = "";
        String tags = "";
        String description = "";
        String version = "1";
    }

    // ===== UI библиотеки =====
    private VBox sidebar;
    private Label headerTitle, headerSubtitle, onlineDot, onlineText, syncText, noticeLabel;
    private Button refreshBtn, updateBtn, newMapNavBtn, adminNavBtn;
    private Label adminNavStatus;
    private ProgressBar publishBar;
    private Label publishStatus;
    private TextField searchField;
    private final Map<Area, Button> areaButtons = new EnumMap<>(Area.class);
    private final Map<Area, Label> areaCounts = new EnumMap<>(Area.class);
    private final Map<KindFilter, Button> chipButtons = new EnumMap<>(KindFilter.class);
    private final Map<OriginFilter, Button> originChipButtons = new EnumMap<>(OriginFilter.class);
    /** Подобранные под активную палитру цвета типов (см. computeTypeAccents). */
    private final Map<ContentItem.Kind, Color> typeAccents = new EnumMap<>(ContentItem.Kind.class);
    private HBox originRow;
    private HBox originChipsBox;
    private Label originCaption;
    private HBox contextRow;
    private Button updatesChipButton;
    private int totalUpdates = 0;
    private int scopeUpdates = 0;
    private FlowPane cardsPane;
    private VBox cardsHost;
    private ScrollPane cardsScroll;
    private VBox stateBox;
    private VBox detailBox;
    private VBox detailFooter;
    private ScrollPane detailScroll;
    private ProgressBar detailBar, cardBar;
    private Label detailStatus, cardPct;
    private final Map<String, VBox> cardNodes = new LinkedHashMap<>();

    // ===== Настройки =====
    private Label updateStatusLabel;
    private Button updateCheckBtn;
    private Button updateViewBtn;

    // ===== Встроенный редактор схем =====
    private CircuitLibraryDialog embeddedEditor;
    private Pane editorViewport;

    public HubState() {
        initColors();
        boolean restore = false;
        if (hasLastLibraryState) {
            area = lastArea == null ? Area.LIBRARY : lastArea;
            kindFilter = lastKindFilter == null ? KindFilter.ALL : lastKindFilter;
            originFilter = lastOriginFilter == null ? OriginFilter.ALL : lastOriginFilter;
            updatesOnly = lastUpdatesOnly;
            query = lastQuery == null ? "" : lastQuery;
            selectedKey = lastSelectedKey;
            savedScrollV = lastScrollV;
            restore = savedScrollV > 0.001;
        }
        index = LibraryIndex.load();
        buildRoot();
        if (restore) restoreScrollSoon();
        attachListeners();
        refreshCatalog();
    }

    public Area getArea() {
        return area;
    }

    public KindFilter getKindFilter() {
        return kindFilter;
    }

    public OriginFilter getOriginFilter() {
        return originFilter;
    }

    public String getQuery() {
        return query == null ? "" : query;
    }

    // ============================================================
    // Палитра и каркас
    // ============================================================

    private void initColors() {
        rawColors = SpriteManager.getInstance().getColors();
        colors = UiKit.uiColors();
        if (colors == null) colors = rawColors;
        bg = Color.web(colors.getBackground());
        grid = Color.web(colors.getGrid());
        signal = Color.web(colors.getSignalOn());
        power = Color.web(colors.getPower());
        peg = Color.web(colors.getPeg());
        bridge = Color.web(colors.getBridge());
        typeAccents.clear();
    }

    private Color soft(Color tint, double amount) {
        return tint.interpolate(bg, amount);
    }

    private String bgStyle() {
        return "-fx-background-color: " + UiKit.toHex(bg) + ";";
    }

    private void attachListeners() {
        if (!serviceListenerAttached) {
            service.addListener(serviceListener);
            UpdateService.get().addListener(updateListener);
            serviceListenerAttached = true;
        }
    }

    private void detachListeners() {
        if (serviceListenerAttached) {
            service.removeListener(serviceListener);
            UpdateService.get().removeListener(updateListener);
            serviceListenerAttached = false;
        }
    }

    private void rememberScroll() {
        if (mode == Mode.LIBRARY && cardsScroll != null) savedScrollV = cardsScroll.getVvalue();
    }

    private void restoreScrollSoon() {
        if (pendingScrollKey != null) return;
        if (mode == Mode.LIBRARY && cardsScroll != null) {
            double v = savedScrollV;
            if (v <= 0.001) return;
            Platform.runLater(() -> {
                if (cardsScroll == null || pendingScrollKey != null) return;
                if (cardsHost != null) {
                    cardsHost.applyCss();
                    cardsHost.layout();
                }
                cardsScroll.setVvalue(v);
            });
        }
    }

    private void buildRoot() {
        cardNodes.clear();
        areaButtons.clear();
        areaCounts.clear();
        chipButtons.clear();
        originChipButtons.clear();
        originRow = null;
        originChipsBox = null;
        originCaption = null;
        contextRow = null;
        updatesChipButton = null;
        headerTitle = headerSubtitle = onlineDot = onlineText = syncText = noticeLabel = null;
        refreshBtn = updateBtn = newMapNavBtn = null;
        adminNavBtn = null;
        adminNavStatus = null;
        publishBar = null;
        publishStatus = null;
        if (mode != Mode.LIBRARY) {
            adminPanelOpen = false;
            publishKey = null;
            publishDraft = null;
            publishError = "";
            adminError = "";
        }
        searchField = null;
        cardsPane = null;
        cardsHost = null;
        cardsScroll = null;
        stateBox = null;
        detailBox = null;
        detailFooter = null;
        detailScroll = null;
        detailBar = cardBar = null;
        detailStatus = cardPct = null;
        updateStatusLabel = null;
        updateCheckBtn = null;
        updateViewBtn = null;

        root.setStyle(bgStyle());
        if (mode == Mode.EDITOR) {
            buildEditorModeRoot();
            return;
        }
        if (mode == Mode.SETTINGS) {
            root.setLeft(buildSettingsSidebar());
            root.setCenter(buildSettingsMain());
            root.setBottom(buildSettingsBottomBar());
            refreshUpdateUi();
            return;
        }
        root.setLeft(buildLibrarySidebar());
        root.setCenter(buildLibraryMain());
        root.setBottom(buildBottomBar());
        setNotice(notice, noticeError);
        refreshAll();
    }

    @Override
    public void enter() {
        System.out.println("Entering HubState");
        nextState = this;
        attachListeners();
        if (mode == Mode.LIBRARY) {
            index = LibraryIndex.load();
            refreshAll();
            refreshCatalog();
        } else if (mode == Mode.SETTINGS) {
            refreshUpdateUi();
        }
        refreshUpdateButton();
    }

    @Override
    public void exit() {
        System.out.println("Exiting HubState");
        if (mode == Mode.LIBRARY) {
            rememberScroll();
            lastArea = area;
            lastKindFilter = kindFilter;
            lastOriginFilter = originFilter;
            lastUpdatesOnly = updatesOnly;
            lastQuery = query == null ? "" : query;
            lastSelectedKey = selectedKey;
            lastScrollV = savedScrollV;
            hasLastLibraryState = true;
        }
        detachListeners();
        config.save();
        AudioManager.getInstance().refreshVolumes();
    }

    @Override
    public void update() {
    }

    // ============================================================
    // Загрузка каталога и перезагрузка индекса
    // ============================================================

    private void refreshCatalog() {
        ContentPreviewLoader.clearFailures();
        service.refresh(r -> Platform.runLater(this::onCatalogChanged));
        refreshChrome();
    }

    private void onCatalogChanged() {
        reloadIndex(null);
        refreshChrome();
    }

    /**
     * Перечитывает библиотеку с диска и каталога. По возможности сохраняет выбранный элемент.
     */
    private void reloadIndex(String preferKey) {
        if (pendingScrollKey == null) rememberScroll();
        String keep = preferKey != null ? preferKey : selectedKey;
        index = LibraryIndex.load();
        if (keep != null && index.findByKey(keep) != null) {
            selectedKey = keep;
        } else {
            selectedKey = null;
        }
        if (mode == Mode.LIBRARY) {
            ensureSelection();
            refreshAll();
            restoreScrollSoon();
        }
    }

    // ============================================================
    // Левый сайдбар (библиотека)
    // ============================================================

    private VBox sidebarBase() {
        VBox side = new VBox(0);
        side.setPrefWidth(SIDE_W);
        side.setMinWidth(SIDE_W);
        side.setMaxWidth(SIDE_W);
        side.setPadding(new Insets(20, 16, 16, 18));
        side.setStyle("-fx-background-color: " + UiKit.toHex(soft(grid, 0.94)) + ";"
                + "-fx-border-color: " + UiKit.rgba(grid, 0.22) + "; -fx-border-width: 0 1.5 0 0;");
        return side;
    }

    private void addBrand(VBox side, String title, String subtitle) {
        Label kicker = UiKit.label("LOGICA-SANDBOX", Color.web(colors.getGrid(), 0.62), 10, true);
        Label t = UiKit.label(title, grid, 21, true);
        Label sub = UiKit.label(subtitle, Color.web(colors.getGrid(), 0.72), 11.5, false);
        sub.setWrapText(true);
        sub.setMaxWidth(206);
        VBox brand = new VBox(3, kicker, t, sub);
        brand.setPadding(new Insets(0, 0, 14, 0));
        side.getChildren().add(brand);
    }

    private Label sectionCaption(String text) {
        Label l = UiKit.label(text, Color.web(colors.getGrid(), 0.62), 10.5, true);
        l.setPadding(new Insets(0, 0, 3, 4));
        return l;
    }

    private HBox navContent(String text, Label count) {
        Label name = UiKit.label(text, grid, 13, true);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox box = count == null ? new HBox(8, name, spacer) : new HBox(8, name, spacer, count);
        box.setAlignment(Pos.CENTER_LEFT);
        box.setMouseTransparent(true);
        return box;
    }

    private Button navLikeButton(String text) {
        HBox box = navContent(text, null);
        Button b = new Button();
        b.setGraphic(box);
        b.setMaxWidth(Double.MAX_VALUE);
        b.setMinHeight(34);
        b.setPrefHeight(34);
        b.setAlignment(Pos.CENTER_LEFT);
        b.setFocusTraversable(false);
        return b;
    }

    private void applyNavStyle(Button b, boolean active, boolean hover) {
        String bgCol;
        String fgCol;
        if (active) {
            bgCol = UiKit.toHex(bridge);
            fgCol = UiKit.toHex(contrastOn(bridge));
        } else if (hover) {
            bgCol = UiKit.toHex(soft(grid, 0.88));
            fgCol = UiKit.toHex(grid);
        } else {
            bgCol = "transparent";
            fgCol = UiKit.toHex(grid);
        }
        b.setStyle("-fx-background-color: " + bgCol + ";"
                + "-fx-background-radius: 6; -fx-border-radius: 6;"
                + "-fx-padding: 7 10 7 10; -fx-cursor: hand;"
                + "-fx-min-width: 0; -fx-min-height: 0; -fx-pref-height: 34;"
                + "-fx-font-family: 'Monospaced';"
                + "-fx-background-insets: 0; -fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
        if (b.getGraphic() instanceof HBox) {
            HBox box = (HBox) b.getGraphic();
            if (!box.getChildren().isEmpty() && box.getChildren().get(0) instanceof Label) {
                Label name = (Label) box.getChildren().get(0);
                name.setStyle(UiKit.fontCss(13, true) + "-fx-text-fill: " + fgCol + ";");
            }
            if (box.getChildren().size() >= 3 && box.getChildren().get(2) instanceof Label) {
                Label count = (Label) box.getChildren().get(2);
                count.setStyle(UiKit.fontCss(11, true) + "-fx-text-fill: "
                        + (active ? UiKit.rgba(contrastOn(bridge), 0.82) : UiKit.rgba(grid, 0.6)) + ";");
            }
        }
    }

    private Region divider() {
        Region sep = new Region();
        sep.setPrefHeight(1);
        sep.setMinHeight(1);
        sep.setMaxHeight(1);
        sep.setStyle("-fx-background-color: " + UiKit.rgba(grid, 0.16) + ";");
        VBox.setMargin(sep, new Insets(8, 0, 10, 0));
        return sep;
    }

    private VBox buildLibrarySidebar() {
        VBox side = sidebarBase();
        addBrand(side, "LIBRARY", "Maps, circuits, scripts & texture packs — local and online");

        VBox nav = new VBox(4);
        for (Area a : Area.values()) nav.getChildren().add(areaButton(a));
        side.getChildren().add(nav);

        side.getChildren().add(divider());

        Button newMapBtn = navLikeButton("+ NEW MAP");
        newMapNavBtn = newMapBtn;
        newMapBtn.setTooltip(new Tooltip("Create a new map"));
        newMapBtn.setOnMouseEntered(e -> { if (!newMapForm) applyNavStyle(newMapBtn, false, true); });
        newMapBtn.setOnMouseExited(e -> { if (!newMapForm) applyNavStyle(newMapBtn, false, false); });
        newMapBtn.setOnMousePressed(e -> applyNavStyle(newMapBtn, true, false));
        newMapBtn.setOnMouseReleased(e -> applyNavStyle(newMapBtn, newMapForm, newMapBtn.isHover() && !newMapForm));
        newMapBtn.setOnAction(e -> showNewMapForm());
        side.getChildren().add(newMapBtn);

        VBox legend = new VBox(6);
        legend.getChildren().add(originLegendRow("LOCAL", true, "only on this PC"));
        legend.getChildren().add(originLegendRow("ONLINE", false, "catalog & updates"));
        legend.setPadding(new Insets(12, 0, 10, 4));
        side.getChildren().add(legend);

        Region grow = new Region();
        VBox.setVgrow(grow, Priority.ALWAYS);

        onlineDot = new Label("\u25CF");
        onlineDot.setStyle(UiKit.fontCss(10, true) + "-fx-text-fill: " + UiKit.rgba(grid, 0.45) + ";");
        onlineText = UiKit.label("", Color.web(colors.getGrid(), 0.78), 11.5, true);
        syncText = UiKit.label("", Color.web(colors.getGrid(), 0.64), 10.5, false);
        syncText.setWrapText(true);

        refreshBtn = UiKit.smallButton("REFRESH", colors, UiKit.ButtonKind.SECONDARY, 11, 24);
        refreshBtn.setTooltip(new Tooltip("Refresh catalog (F5)"));
        refreshBtn.setOnAction(e -> {
            setNotice("", false);
            refreshCatalog();
            refreshChrome();
        });
        HBox statusRow = new HBox(6, onlineDot, onlineText, UiKit.spacer(), refreshBtn);
        statusRow.setAlignment(Pos.CENTER_LEFT);
        VBox statusBox = new VBox(5, statusRow, syncText);
        statusBox.setStyle("-fx-background-color: " + UiKit.toHex(soft(grid, 0.92)) + ";"
                + "-fx-background-radius: 7; -fx-border-radius: 7;"
                + "-fx-border-color: " + UiKit.rgba(grid, 0.16) + "; -fx-border-width: 1;"
                + "-fx-padding: 8 9 8 9;");
        statusBox.setMaxWidth(Double.MAX_VALUE);

        adminNavStatus = UiKit.label(AdminSession.isSignedIn() ? "ON" : "OFF", Color.web(colors.getGrid(), 0.65), 11, true);
        HBox adminBox = navContent("ADMIN ACCESS", adminNavStatus);
        adminNavBtn = new Button();
        adminNavBtn.setGraphic(adminBox);
        adminNavBtn.setMaxWidth(Double.MAX_VALUE);
        adminNavBtn.setMinHeight(30);
        adminNavBtn.setPrefHeight(30);
        adminNavBtn.setAlignment(Pos.CENTER_LEFT);
        adminNavBtn.setFocusTraversable(false);
        adminNavBtn.setTooltip(new Tooltip("Enter the admin code to publish local items to the repository"));
        adminNavBtn.setOnAction(e -> openAdminPanel());
        adminNavBtn.setOnMouseEntered(e -> { if (!isAdminNavActive()) applyNavStyle(adminNavBtn, false, true); });
        adminNavBtn.setOnMouseExited(e -> { if (!isAdminNavActive()) applyNavStyle(adminNavBtn, false, false); });
        adminNavBtn.setOnMousePressed(e -> applyNavStyle(adminNavBtn, true, false));
        adminNavBtn.setOnMouseReleased(e -> applyNavStyle(adminNavBtn, isAdminNavActive(), adminNavBtn.isHover() && !isAdminNavActive()));

        updateBtn = UiKit.smallButton("", colors, UiKit.ButtonKind.PRIMARY);
        updateBtn.setTooltip(new Tooltip("Update available - click for details"));
        updateBtn.setMaxWidth(Double.MAX_VALUE);
        updateBtn.setVisible(false);
        updateBtn.setManaged(false);
        updateBtn.setOnAction(e -> {
            UpdateInfo info = UpdateService.get().visibleUpdate();
            if (info == null) {
                refreshUpdateButton();
                return;
            }
            UpdateDialog.show(window(), info);
        });

        Button settingsBtn = UiKit.smallButton("SETTINGS", colors, UiKit.ButtonKind.SECONDARY);
        settingsBtn.setMaxWidth(Double.MAX_VALUE);
        settingsBtn.setOnAction(e -> openSettings());

        Button helpBtn = UiKit.smallButton("HELP", colors, UiKit.ButtonKind.SECONDARY);
        helpBtn.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(helpBtn, Priority.ALWAYS);
        helpBtn.setOnAction(e -> HelpDialog.show());
        Button exitBtn = UiKit.smallButton("EXIT", colors, UiKit.ButtonKind.SECONDARY);
        exitBtn.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(exitBtn, Priority.ALWAYS);
        exitBtn.setOnAction(e -> System.exit(0));
        HBox helpExit = new HBox(8, helpBtn, exitBtn);

        VBox bottom = new VBox(8, divider(), adminNavBtn, statusBox, updateBtn, settingsBtn, helpExit);
        side.getChildren().addAll(grow, bottom);
        refreshUpdateButton();
        return side;
    }

    private static Color contrastOn(Color fill) {
        return UiKit.contrastOn(fill);
    }

    private HBox originLegendRow(String text, boolean filled, String caption) {
        Color fill = filled ? grid : bg;
        Color fg = filled ? contrastOn(grid) : UiKit.readableOn(bg, grid, 4.5);
        Label pill = new Label(text);
        pill.setStyle(UiKit.fontCss(9.5, true) + "-fx-text-fill: " + UiKit.toHex(fg) + ";"
                + "-fx-background-color: " + UiKit.toHex(fill) + ";"
                + (filled ? "" : "-fx-border-color: " + UiKit.rgba(grid, 0.75) + ";"
                        + " -fx-border-width: 1; -fx-border-radius: 4;")
                + "-fx-background-radius: 4; -fx-padding: 2 6 2 6;");
        Label cap = UiKit.label(caption, Color.web(colors.getGrid(), 0.72), 11.5, false);
        HBox row = new HBox(7, pill, cap);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private Button areaButton(Area a) {
        Label count = UiKit.label("0", Color.web(colors.getGrid(), 0.72), 11, true);
        String label = a == Area.LIBRARY ? "My library" : "Online";
        HBox box = navContent(label, count);
        Button b = new Button();
        b.setGraphic(box);
        b.setMaxWidth(Double.MAX_VALUE);
        b.setMinHeight(34);
        b.setPrefHeight(34);
        b.setAlignment(Pos.CENTER_LEFT);
        b.setFocusTraversable(false);
        b.setTooltip(new Tooltip(a == Area.LIBRARY
                ? "Files on this PC: independent local files and subscribed copies"
                : "Online catalog: download a local copy (not linked) or subscribe for updates"));
        b.setOnAction(e -> {
            if (publishBusy || adminBusy) return;
            if (area == a && !isPanelOpen()) return;
            area = a;
            newMapForm = false;
            renameKey = null;
            closeTransientPanels();
            setNotice("", false);
            onFilterChanged();
        });
        b.setOnMouseEntered(e -> { if (!(a == area && !isPanelOpen())) applyNavStyle(b, false, true); });
        b.setOnMouseExited(e -> { if (!(a == area && !isPanelOpen())) applyNavStyle(b, false, false); });
        b.setOnMousePressed(e -> applyNavStyle(b, true, false));
        b.setOnMouseReleased(e -> applyNavStyle(b, a == area && !isPanelOpen(), b.isHover() && !(a == area && !isPanelOpen())));
        areaButtons.put(a, b);
        areaCounts.put(a, count);
        return b;
    }

    /** Открыта ли правая панель-форма (админ, публикация, новая карта, переименование). */
    private boolean isPanelOpen() {
        return adminPanelOpen || publishKey != null || newMapForm || renameKey != null;
    }

    private boolean isAdminNavActive() {
        return adminPanelOpen || publishKey != null;
    }

    private void styleAreaButtons() {
        boolean areaActive = !isPanelOpen();
        for (Area a : Area.values()) {
            Button b = areaButtons.get(a);
            if (b != null) applyNavStyle(b, areaActive && a == area, false);
        }
        if (newMapNavBtn != null) applyNavStyle(newMapNavBtn, newMapForm, false);
        if (adminNavBtn != null) applyNavStyle(adminNavBtn, isAdminNavActive(), false);
    }

    // ============================================================
    // Центральная часть библиотеки: шапка + чипы + карточки
    // ============================================================

    private BorderPane buildLibraryMain() {
        BorderPane main = new BorderPane();
        main.setStyle(bgStyle());

        headerTitle = UiKit.label(area.title, grid, 23, true);
        headerSubtitle = UiKit.label("", Color.web(colors.getGrid(), 0.72), 12, true);
        VBox titles = new VBox(3, headerTitle, headerSubtitle);
        titles.setAlignment(Pos.CENTER_LEFT);

        searchField = UiKit.field(colors, query, 80);
        searchField.setPromptText("Search...");
        searchField.setPrefWidth(300);
        searchField.setMinWidth(300);
        searchField.textProperty().addListener((o, a, b) -> {
            query = b == null ? "" : b.trim().toLowerCase(Locale.ROOT);
            setNotice("", false);
            onFilterChanged();
        });
        HBox row1 = new HBox(14, titles, UiKit.spacer(), searchField);
        row1.setAlignment(Pos.CENTER_LEFT);

        HBox chips = new HBox(6);
        chips.setAlignment(Pos.CENTER_LEFT);
        for (KindFilter k : KindFilter.values()) {
            Button chip = new Button(k.label + " 0");
            chip.setFocusTraversable(false);
            chip.setOnAction(e -> {
                if (kindFilter == k) return;
                kindFilter = k;
                setNotice("", false);
                onFilterChanged();
            });
            chip.setOnMouseEntered(e -> { if (kindFilter != k) applyChipStyle(chip, false, true, chipAccent(k)); });
            chip.setOnMouseExited(e -> { if (kindFilter != k) applyChipStyle(chip, false, false, chipAccent(k)); });
            chip.setOnMousePressed(e -> { if (kindFilter != k) applyPressedChipStyle(chip, 12, "6 14 6 14", "15, 15", 30); });
            chip.setOnMouseReleased(e -> { if (kindFilter != k) applyChipStyle(chip, false, chip.isHover(), chipAccent(k)); });
            chipButtons.put(k, chip);
            chips.getChildren().add(chip);
        }
        HBox row2 = new HBox(10, chips);
        row2.setAlignment(Pos.CENTER_LEFT);

        originCaption = UiKit.label("ORIGIN", Color.web(colors.getGrid(), 0.62), 10.5, true);
        originChipsBox = new HBox(6);
        originChipsBox.setAlignment(Pos.CENTER_LEFT);
        for (OriginFilter of : OriginFilter.values()) {
            Button chip = new Button(of.label + " 0");
            chip.setFocusTraversable(false);
            chip.setOnAction(e -> {
                if (!updatesOnly && originFilter == of) return;
                originFilter = of;
                updatesOnly = false;
                setNotice("", false);
                onFilterChanged();
            });
            chip.setOnMouseEntered(e -> { if (updatesOnly || originFilter != of) applyOriginChipStyle(chip, of, false, true); });
            chip.setOnMouseExited(e -> { if (updatesOnly || originFilter != of) applyOriginChipStyle(chip, of, false, false); });
            chip.setOnMousePressed(e -> { if (updatesOnly || originFilter != of) applyPressedChipStyle(chip, 11.5, "5 12 5 12", "14, 14", 27); });
            chip.setOnMouseReleased(e -> { if (updatesOnly || originFilter != of) applyOriginChipStyle(chip, of, false, chip.isHover()); });
            originChipButtons.put(of, chip);
            originChipsBox.getChildren().add(chip);
        }
        updatesChipButton = new Button("UPDATES 0");
        updatesChipButton.setFocusTraversable(false);
        updatesChipButton.setTooltip(new Tooltip("Show only subscribed items with updates available"));
        updatesChipButton.setOnAction(e -> {
            if (scopeUpdates == 0 && !updatesOnly) return;
            updatesOnly = !updatesOnly;
            setNotice("", false);
            onFilterChanged();
        });
        updatesChipButton.setOnMouseEntered(e -> { if (!updatesOnly) applyUpdatesChipStyle(false, true); });
        updatesChipButton.setOnMouseExited(e -> { if (!updatesOnly) applyUpdatesChipStyle(false, false); });
        updatesChipButton.setOnMousePressed(e -> { if (!updatesOnly) applyPressedChipStyle(updatesChipButton, 11.5, "5 12 5 12", "14, 14", 27); });
        updatesChipButton.setOnMouseReleased(e -> { if (!updatesOnly) applyUpdatesChipStyle(false, updatesChipButton.isHover()); });
        contextRow = new HBox(10);
        contextRow.setAlignment(Pos.CENTER_LEFT);
        contextRow.setVisible(false);
        contextRow.setManaged(false);

        VBox top = new VBox(10, row1, row2, contextRow);
        top.setPadding(new Insets(16, 20, 12, 20));
        top.setStyle("-fx-border-color: " + UiKit.rgba(grid, 0.12) + "; -fx-border-width: 0 0 1 0;");
        main.setTop(top);

        cardsPane = new FlowPane();
        cardsPane.setHgap(CARD_GAP);
        cardsPane.setVgap(12);
        cardsPane.setPadding(new Insets(14, 15, 18, 15));
        cardsPane.setAlignment(Pos.TOP_CENTER);
        cardsPane.setStyle("-fx-background-color: transparent;");

        stateBox = new VBox(12);
        stateBox.setAlignment(Pos.CENTER);
        stateBox.setPadding(new Insets(90, 30, 30, 30));

        cardsHost = new VBox(cardsPane, stateBox);
        cardsHost.setStyle(bgStyle());

        cardsScroll = UiKit.scroll(colors);
        cardsScroll.setContent(cardsHost);
        cardsScroll.setFitToWidth(true);
        cardsScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        cardsScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        cardsScroll.setStyle("-fx-background: " + UiKit.toHex(bg) + "; -fx-background-color: " + UiKit.toHex(bg)
                + "; -fx-border-color: transparent; -fx-padding: 0;");
        cardsScroll.viewportBoundsProperty().addListener((o, a, b) -> {
            if (cardsPane != null && b != null) onCardsViewportChanged(b.getWidth());
        });
        main.setCenter(cardsScroll);

        detailBox = new VBox(11);
        detailBox.setPadding(new Insets(16, 18, 12, 18));
        detailBox.setFillWidth(true);
        detailScroll = UiKit.scroll(colors);
        detailScroll.setContent(detailBox);
        detailScroll.setFitToWidth(true);
        detailScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        detailScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        detailScroll.setStyle("-fx-background: " + UiKit.toHex(bg) + "; -fx-background-color: " + UiKit.toHex(bg)
                + "; -fx-border-color: transparent; -fx-padding: 0;");
        VBox.setVgrow(detailScroll, Priority.ALWAYS);

        detailFooter = new VBox(8);
        detailFooter.setPadding(new Insets(10, 18, 14, 18));
        detailFooter.setStyle("-fx-background-color: " + UiKit.toHex(bg) + ";"
                + "-fx-border-color: " + UiKit.rgba(grid, 0.16) + "; -fx-border-width: 1 0 0 0;");

        VBox detailPane = new VBox(detailScroll, detailFooter);
        detailPane.setPrefWidth(DETAIL_PANE_W);
        detailPane.setMinWidth(DETAIL_PANE_W);
        detailPane.setMaxWidth(DETAIL_PANE_W);
        detailPane.setStyle(bgStyle() + "-fx-border-color: " + UiKit.rgba(grid, 0.2)
                + "; -fx-border-width: 0 0 0 1.5;");
        main.setRight(detailPane);
        return main;
    }

    private HBox buildBottomBar() {
        Label hint = UiKit.label("Click — details  ·  Double-click — open  ·  F5 — refresh  ·  ESC — close / exit",
                Color.web(colors.getGrid(), 0.55), 11, false);
        noticeLabel = UiKit.label("", Color.web(colors.getGrid(), 0.78), 11.5, true);
        noticeLabel.setMaxWidth(620);
        HBox bar = new HBox(12, hint, UiKit.spacer(), noticeLabel);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(9, 18, 9, 18));
        bar.setStyle("-fx-background-color: " + UiKit.toHex(soft(grid, 0.94)) + ";"
                + "-fx-border-color: " + UiKit.rgba(grid, 0.18) + "; -fx-border-width: 1 0 0 0;");
        return bar;
    }

    /**
     * Цвет активного фильтра типа совпадает с цветом маркера и фона карточек этого типа:
     * MAPS — bridge, CIRCUITS — signal_on, SCRIPTS — not, PACKS — power; ALL — нейтральный ink.
     */
    private Color chipAccent(KindFilter k) {
        switch (k) {
            case MAPS: return bridge;
            case CIRCUITS: return signal;
            case SCRIPTS: return Color.web(colors.getNot());
            case PACKS: return power;
            default: return grid;
        }
    }

    private void applyChipStyle(Button b, boolean active, boolean hover, Color accent) {
        String bgCol = active ? UiKit.toHex(accent)
                : (hover ? UiKit.toHex(soft(accent, 0.88)) : "transparent");
        String fgCol = active ? UiKit.toHex(contrastOn(accent)) : UiKit.toHex(grid);
        String border = active ? UiKit.toHex(accent) : UiKit.rgba(accent, hover ? 0.55 : 0.34);
        b.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 12px; -fx-font-weight: bold;"
                + "-fx-background-color: " + bgCol + "; -fx-text-fill: " + fgCol + ";"
                + "-fx-background-radius: 15; -fx-border-radius: 15; -fx-border-width: 1.3;"
                + "-fx-border-color: " + border + "; -fx-padding: 6 14 6 14; -fx-cursor: hand;"
                + "-fx-min-width: 0; -fx-min-height: 0; -fx-pref-height: 30;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent; -fx-background-insets: 0;");
    }

    /** Фильтр происхождения нейтральный: цвет зарезервирован только за типом контента. */
    private void applyOriginChipStyle(Button b, OriginFilter of, boolean active, boolean hover) {
        Color accent = grid;
        String bgCol = active ? UiKit.toHex(accent) : (hover ? UiKit.toHex(soft(accent, 0.88)) : "transparent");
        String fgCol = active ? UiKit.toHex(contrastOn(accent)) : UiKit.toHex(grid);
        String border = active ? UiKit.toHex(accent) : UiKit.rgba(accent, 0.36);
        b.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 11.5px; -fx-font-weight: bold;"
                + "-fx-background-color: " + bgCol + "; -fx-text-fill: " + fgCol + ";"
                + "-fx-background-radius: 14; -fx-border-radius: 14; -fx-border-width: 1.3;"
                + "-fx-border-color: " + border + "; -fx-padding: 5 12 5 12; -fx-cursor: hand;"
                + "-fx-min-width: 0; -fx-min-height: 0; -fx-pref-height: 27;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent; -fx-background-insets: 0;");
    }

    /** Нажатие нейтральное, чтобы красный цвет не путался с типом TEXTURE PACK. */
    private void applyPressedChipStyle(Button b, double fontSize, String padding, String radius, double height) {
        b.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: " + fontSize + "px; -fx-font-weight: bold;"
                + "-fx-background-color: " + UiKit.toHex(grid) + "; -fx-text-fill: " + UiKit.toHex(contrastOn(grid)) + ";"
                + "-fx-background-radius: " + radius + "; -fx-border-radius: " + radius + "; -fx-border-width: 1.3;"
                + "-fx-border-color: " + UiKit.toHex(grid) + "; -fx-padding: " + padding + "; -fx-cursor: hand;"
                + "-fx-min-width: 0; -fx-min-height: 0; -fx-pref-height: " + height + ";"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent; -fx-background-insets: 0;");
    }

    /** Фильтр-переключатель «UPDATES»: нейтральный, чтобы не совпадать по цвету с TEXTURE PACK. */
    private void applyUpdatesChipStyle(boolean active, boolean hover) {
        Color accent = grid;
        String bgCol = active ? UiKit.toHex(accent) : (hover ? UiKit.toHex(soft(accent, 0.88)) : "transparent");
        String fgCol = active ? UiKit.toHex(contrastOn(accent)) : UiKit.toHex(grid);
        String border = active ? UiKit.toHex(accent) : UiKit.rgba(accent, 0.38);
        updatesChipButton.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 11.5px; -fx-font-weight: bold;"
                + "-fx-background-color: " + bgCol + "; -fx-text-fill: " + fgCol + ";"
                + "-fx-background-radius: 14; -fx-border-radius: 14; -fx-border-width: 1.3;"
                + "-fx-border-color: " + border + "; -fx-padding: 5 12 5 12; -fx-cursor: hand;"
                + "-fx-min-width: 0; -fx-min-height: 0; -fx-pref-height: 27;"
                + "-fx-focus-color: transparent; -fx-faint-focus-color: transparent; -fx-background-insets: 0;");
    }

    // ============================================================
    // Фильтрация и выбор
    // ============================================================

    /**
     * Иерархия фильтров: раздел -> тип -> нижний фильтр (происхождение в My library или UPDATES).
     * Верхний уровень ограничивает нижний, но сам от него не зависит.
     */
    private List<LibraryEntry> visibleEntries() {
        List<LibraryEntry> out = new ArrayList<>();
        if (index == null) return out;
        for (LibraryEntry e : index.entries) {
            if (!matchesArea(e, area)) continue;
            if (!matchesKind(e, kindFilter)) continue;
            if (!matchesQuery(e)) continue;
            if (updatesOnly) {
                if (e.status != LibraryEntry.Status.UPDATE) continue;
            } else if (!matchesOrigin(e)) {
                continue;
            }
            out.add(e);
        }
        return out;
    }

    private boolean matchesArea(LibraryEntry e, Area a) {
        if (a == Area.ONLINE) return e.item != null;
        if (a == Area.LIBRARY) return e.isLocal();
        return false;
    }

    /** Подфильтр происхождения действует только внутри My library. */
    private boolean matchesOrigin(LibraryEntry e) {
        if (area != Area.LIBRARY) return true;
        if (originFilter == OriginFilter.LOCAL) return e.item == null;
        if (originFilter == OriginFilter.SUBSCRIBED) return e.item != null;
        return true;
    }

    private boolean matchesKind(LibraryEntry e, KindFilter k) {
        switch (k) {
            case MAPS: return e.kind == ContentItem.Kind.MAP;
            case CIRCUITS: return e.kind == ContentItem.Kind.CIRCUIT;
            case SCRIPTS: return e.kind == ContentItem.Kind.SCRIPT;
            case PACKS: return e.kind == ContentItem.Kind.TEXTUREPACK;
            default: return true;
        }
    }

    private boolean matchesQuery(LibraryEntry e) {
        if (query == null || query.isEmpty()) return true;
        String hay = e.searchHaystack();
        for (String part : query.split("\\s+")) {
            if (!part.isEmpty() && !hay.contains(part)) return false;
        }
        return true;
    }

    private LibraryEntry selectedEntry() {
        if (selectedKey == null || index == null) return null;
        return index.findByKey(selectedKey);
    }

    private boolean isVisibleKey(String key) {
        if (key == null || index == null) return false;
        LibraryEntry e = index.findByKey(key);
        if (e == null) return false;
        boolean inArea = (area == Area.ONLINE && e.item != null)
                || (area == Area.LIBRARY && e.isLocal());
        if (!inArea || !matchesKind(e, kindFilter) || !matchesQuery(e)) return false;
        if (updatesOnly) return e.status == LibraryEntry.Status.UPDATE;
        return matchesOrigin(e);
    }

    private void ensureSelection() {
        if (newMapForm || renameKey != null) return;
        if (selectedKey != null && isVisibleKey(selectedKey)) return;
        List<LibraryEntry> vis = visibleEntries();
        selectedKey = vis.isEmpty() ? null : vis.get(0).key;
    }

    private void onFilterChanged() {
        pendingScrollKey = null;
        catalogRemoveArmedKey = null;
        if (publishKey != null && !publishBusy) {
            publishKey = null;
            publishDraft = null;
            publishError = "";
        }
        ensureSelection();
        if (cardsScroll != null) cardsScroll.setVvalue(0);
        savedScrollV = 0;
        refreshAll();
    }

    private void closeTransientPanels() {
        adminPanelOpen = false;
        adminError = "";
        if (!publishBusy) {
            publishKey = null;
            publishDraft = null;
            publishError = "";
            publishConflictVersion = 0;
        }
        catalogRemoveArmedKey = null;
    }

    private void selectKey(String key) {
        if (publishBusy) return;
        pendingScrollKey = null;
        if (key == null || !key.equals(selectedKey)) {
            setNotice("", false);
            deleteArmedKey = null;
            resetArmedKey = null;
            unsubscribeArmedKey = null;
            catalogRemoveArmedKey = null;
        }
        selectedKey = key;
        newMapForm = false;
        renameKey = null;
        adminPanelOpen = false;
        publishKey = null;
        publishDraft = null;
        publishError = "";
        publishConflictVersion = 0;
        styleAreaButtons();
        for (Map.Entry<String, VBox> en : cardNodes.entrySet()) {
            applyCardStyle(en.getValue(), en.getKey().equals(key), false);
        }
        refreshDetail();
    }

    private void showNewMapForm() {
        if (publishBusy || adminBusy) return;
        newMapForm = true;
        renameKey = null;
        closeTransientPanels();
        setNotice("", false);
        styleAreaButtons();
        refreshDetail();
    }

    // ============================================================
    // Обновление интерфейса
    // ============================================================

    private void refreshAll() {
        if (mode != Mode.LIBRARY) return;
        refreshChrome();
        refreshCards();
        refreshDetail();
    }

    private void refreshChrome() {
        if (headerTitle == null || mode != Mode.LIBRARY) return;
        headerTitle.setText(area.title);
        int shown = visibleEntries().size();
        int libTotal = 0, onlineTotal = 0, updTotal = 0;
        int[] libKind = new int[KindFilter.values().length];
        int[] onlineKind = new int[KindFilter.values().length];
        if (index != null) {
            for (LibraryEntry e : index.entries) {
                if (e.isLocal()) {
                    libTotal++;
                    for (KindFilter k : KindFilter.values()) if (matchesKind(e, k)) libKind[k.ordinal()]++;
                }
                if (e.item != null) {
                    onlineTotal++;
                    for (KindFilter k : KindFilter.values()) if (matchesKind(e, k)) onlineKind[k.ordinal()]++;
                }
                if (e.status == LibraryEntry.Status.UPDATE) updTotal++;
            }
        }
        totalUpdates = updTotal;

        // Верхний уровень: раздел (сайдбар) -> тип (чипы типов). Счётчики не зависят от нижних фильтров.
        setCount(Area.LIBRARY, libTotal);
        setCount(Area.ONLINE, onlineTotal);
        int[] kindCounts = area == Area.LIBRARY ? libKind : onlineKind;
        for (KindFilter k : KindFilter.values()) {
            Button chip = chipButtons.get(k);
            if (chip == null) continue;
            chip.setText(k.label + " " + kindCounts[k.ordinal()]);
            applyChipStyle(chip, kindFilter == k, false, chipAccent(k));
        }

        // Нижний уровень считается внутри выбранного раздела и типа: тип влияет на происхождение/обновления,
        // но происхождение, UPDATES и поиск не меняют счётчики типов и разделов.
        int scopeAll = 0, scopeLocal = 0, scopeSub = 0, scopeUpd = 0;
        if (index != null) {
            for (LibraryEntry e : index.entries) {
                if (!matchesArea(e, area) || !matchesKind(e, kindFilter)) continue;
                scopeAll++;
                if (e.item == null) scopeLocal++; else scopeSub++;
                if (e.status == LibraryEntry.Status.UPDATE) scopeUpd++;
            }
        }
        scopeUpdates = scopeUpd;
        if (area == Area.LIBRARY) {
            int[] originCounts = {scopeAll, scopeLocal, scopeSub};
            for (OriginFilter of : OriginFilter.values()) {
                Button chip = originChipButtons.get(of);
                if (chip == null) continue;
                chip.setText(of.label + " " + originCounts[of.ordinal()]);
                applyOriginChipStyle(chip, of, !updatesOnly && originFilter == of, false);
            }
        }
        boolean showUpdatesChip = scopeUpd > 0 || updatesOnly;
        if (updatesChipButton != null) {
            updatesChipButton.setText("UPDATES " + scopeUpd);
            updatesChipButton.setVisible(showUpdatesChip);
            updatesChipButton.setManaged(showUpdatesChip);
            applyUpdatesChipStyle(updatesOnly, false);
        }
        if (contextRow != null) {
            contextRow.getChildren().clear();
            if (area == Area.LIBRARY) {
                contextRow.getChildren().addAll(originCaption, originChipsBox);
                if (showUpdatesChip) contextRow.getChildren().add(UiKit.spacer());
            }
            if (showUpdatesChip) contextRow.getChildren().add(updatesChipButton);
            boolean show = !contextRow.getChildren().isEmpty();
            contextRow.setVisible(show);
            contextRow.setManaged(show);
        }

        // Шапка: общее число раздела (не зависит от фильтров) + сколько показано сейчас.
        String areaTotalText = area == Area.LIBRARY
                ? libTotal + (libTotal == 1 ? " local file" : " local files")
                : onlineTotal + (onlineTotal == 1 ? " catalog item" : " catalog items");
        boolean filtered = kindFilter != KindFilter.ALL || updatesOnly
                || (area == Area.LIBRARY && originFilter != OriginFilter.ALL)
                || (query != null && !query.isEmpty());
        headerSubtitle.setText(filtered ? areaTotalText + "   \u00B7   showing " + shown : areaTotalText);

        styleAreaButtons();
        if (adminNavStatus != null) adminNavStatus.setText(AdminSession.isSignedIn() ? "ON" : "OFF");

        boolean loading = service.isLoading();
        if (refreshBtn != null) {
            refreshBtn.setDisable(loading);
            refreshBtn.setText(loading ? "REFRESHING..." : "REFRESH");
        }
        if (onlineDot == null) return;
        boolean hasCatalog = index != null && index.catalogPresent;
        String err = service.getLastError();
        if (loading) {
            onlineDot.setStyle(UiKit.fontCss(10, true) + "-fx-text-fill: " + UiKit.toHex(signal) + ";");
            onlineText.setText("SYNCING...");
            onlineText.setTextFill(Color.web(colors.getGrid(), 0.7));
            syncText.setText("Checking " + ContentService.REPO + "...");
        } else if (err != null && !err.isEmpty()) {
            onlineDot.setStyle(UiKit.fontCss(10, true) + "-fx-text-fill: " + UiKit.toHex(hasCatalog ? signal : power) + ";");
            onlineText.setText(hasCatalog ? "OFFLINE / CACHED" : "OFFLINE");
            onlineText.setTextFill(Color.web(colors.getGrid(), 0.7));
            syncText.setText(hasCatalog
                    ? "Showing cached catalog. " + err
                    : "Could not reach " + ContentService.REPO + ". " + err);
        } else if (hasCatalog) {
            onlineDot.setStyle(UiKit.fontCss(10, true) + "-fx-text-fill: " + UiKit.toHex(peg) + ";");
            onlineText.setText("CONNECTED");
            onlineText.setTextFill(Color.web(colors.getGrid(), 0.7));
            long t = service.getLastRefreshAt();
            syncText.setText(t > 0 ? "Synced with GitHub at " + TIME_FMT.format(Instant.ofEpochMilli(t)) : "Catalog loaded");
        } else {
            onlineDot.setStyle(UiKit.fontCss(10, true) + "-fx-text-fill: " + UiKit.rgba(grid, 0.45) + ";");
            onlineText.setText("NOT LOADED");
            onlineText.setTextFill(Color.web(colors.getGrid(), 0.6));
            syncText.setText("Press REFRESH to load the catalog.");
        }

        if (noticeLabel != null) {
            noticeLabel.setText(notice == null ? "" : notice);
            noticeLabel.setTextFill(noticeError ? power : Color.web(colors.getGrid(), 0.72));
        }
        refreshUpdateButton();
    }

    private void setCount(Area a, int n) {
        Label l = areaCounts.get(a);
        if (l != null) l.setText(String.valueOf(n));
    }

    private void refreshUpdateButton() {
        if (updateBtn == null) return;
        UpdateInfo info = UpdateService.get().visibleUpdate();
        if (info != null) {
            updateBtn.setText("UPDATE " + info.version);
            updateBtn.setVisible(true);
            updateBtn.setManaged(true);
        } else {
            updateBtn.setVisible(false);
            updateBtn.setManaged(false);
        }
    }

    private void setNotice(String text, boolean error) {
        notice = text == null ? "" : text;
        noticeError = error;
        if (noticeLabel != null) {
            noticeLabel.setText(notice);
            noticeLabel.setTextFill(error ? power : Color.web(colors.getGrid(), 0.72));
        }
    }

    // ============================================================
    // Карточки
    // ============================================================

    private double computeCardWidth(double viewportW) {
        double avail = Math.max(120, viewportW - 34);
        int cols = Math.max(1, (int) Math.floor((avail + CARD_GAP) / (CARD_MIN_W + CARD_GAP)));
        double w = Math.min(CARD_MAX_W, (avail - (cols - 1) * CARD_GAP) / cols);
        // небольшой запас, чтобы округление в FlowPane не переносило последнюю карточку
        w = Math.floor(w) - 1.0;
        return Math.max(200, w);
    }

    private void onCardsViewportChanged(double viewportW) {
        if (viewportW <= 0 || cardsPane == null) return;
        double avail = Math.max(120, viewportW - 30) + 2;
        cardsPane.setPrefWrapLength(avail);
        double w = computeCardWidth(viewportW);
        if (Math.abs(w - cardWidth) < 2.0) return;
        cardWidth = w;
        cardBandH = Math.round(cardWidth / CARD_ASPECT);
        if (cardsRelayoutTimer == null) {
            cardsRelayoutTimer = new PauseTransition(Duration.millis(110));
            cardsRelayoutTimer.setOnFinished(e -> {
                if (cardsPane != null && cardsScroll != null && mode == Mode.LIBRARY) {
                    double v = cardsScroll.getVvalue();
                    refreshCards();
                    Platform.runLater(() -> {
                        if (cardsScroll != null) cardsScroll.setVvalue(v);
                    });
                }
            });
        }
        cardsRelayoutTimer.playFromStart();
    }

    private void refreshCards() {
        if (cardsPane == null) return;
        cardsPane.getChildren().clear();
        cardNodes.clear();
        stateBox.getChildren().clear();
        stateBox.setVisible(false);
        stateBox.setManaged(false);
        cardBar = null;
        cardPct = null;

        if (index == null) return;
        boolean hasCatalog = index.catalogPresent;
        boolean catalogLoading = service.isLoading();
        if (!hasCatalog && kindFilter != KindFilter.ALL) {
            // локальные элементы всё равно показываем, если они есть
        }
        List<LibraryEntry> vis = visibleEntries();
        if (vis.isEmpty()) {
            cardsPane.setVisible(false);
            cardsPane.setManaged(false);
            stateBox.setVisible(true);
            stateBox.setManaged(true);
            if (!hasCatalog && catalogLoading) {
                Label t = UiKit.label("Loading content catalog...", grid, 17, true);
                Label s = UiKit.label("Fetching index from " + ContentService.REPO, Color.web(colors.getGrid(), 0.62), 12, false);
                stateBox.getChildren().addAll(t, s);
            } else if (query != null && !query.isEmpty()) {
                Label t = UiKit.label("Nothing found", grid, 17, true);
                Label s = UiKit.label("No items match \"" + query + "\" here. Try a different search or filter.",
                        Color.web(colors.getGrid(), 0.58), 11.5, false);
                s.setWrapText(true);
                s.setMaxWidth(380);
                s.setTextAlignment(TextAlignment.CENTER);
                Button b = UiKit.smallButton("SHOW ALL ITEMS", colors, UiKit.ButtonKind.SECONDARY);
                b.setOnAction(e -> {
                    if (searchField != null) searchField.clear();
                    query = "";
                    kindFilter = KindFilter.ALL;
                    originFilter = OriginFilter.ALL;
                    updatesOnly = false;
                    onFilterChanged();
                });
                stateBox.getChildren().addAll(t, s, b);
            } else if (!hasCatalog && !catalogLoading && area == Area.ONLINE) {
                addOfflineState();
            } else if (updatesOnly) {
                boolean none = totalUpdates == 0;
                Label t = UiKit.label(none ? "Everything is up to date" : "No updates of this type", grid, 17, true);
                Label s = UiKit.label(none
                                ? "Subscribed items appear here when the catalog has a newer version."
                                : "Other types have updates available. Show all updates or pick another type.",
                        Color.web(colors.getGrid(), 0.58), 11.5, false);
                s.setWrapText(true);
                s.setMaxWidth(390);
                s.setTextAlignment(TextAlignment.CENTER);
                if (none) {
                    Button b = UiKit.smallButton("SHOW ALL ITEMS", colors, UiKit.ButtonKind.SECONDARY);
                    b.setOnAction(e -> {
                        if (searchField != null) searchField.clear();
                        query = "";
                        kindFilter = KindFilter.ALL;
                        originFilter = OriginFilter.ALL;
                        updatesOnly = false;
                        onFilterChanged();
                    });
                    stateBox.getChildren().addAll(t, s, b);
                } else {
                    Button b = UiKit.smallButton("SHOW ALL TYPES", colors, UiKit.ButtonKind.SECONDARY);
                    b.setOnAction(e -> {
                        kindFilter = KindFilter.ALL;
                        onFilterChanged();
                    });
                    stateBox.getChildren().addAll(t, s, b);
                }
            } else if (area == Area.LIBRARY) {
                boolean offlineError = !hasCatalog && !catalogLoading;
                if (originFilter == OriginFilter.LOCAL) {
                    Label t = UiKit.label("No local-only items here", grid, 17, true);
                    Label s = UiKit.label("No independent local files match the current filters. Try another type or show all items.",
                            Color.web(colors.getGrid(), 0.58), 11.5, false);
                    s.setWrapText(true);
                    s.setMaxWidth(390);
                    s.setTextAlignment(TextAlignment.CENTER);
                    Button all = UiKit.smallButton("SHOW ALL ITEMS", colors, UiKit.ButtonKind.SECONDARY);
                    all.setOnAction(e -> {
                        if (searchField != null) searchField.clear();
                        query = "";
                        kindFilter = KindFilter.ALL;
                        originFilter = OriginFilter.ALL;
                        updatesOnly = false;
                        onFilterChanged();
                    });
                    Button nb = UiKit.smallButton("+ NEW MAP", colors, UiKit.ButtonKind.PRIMARY);
                    nb.setOnAction(e -> showNewMapForm());
                    HBox row = new HBox(8, all, nb);
                    row.setAlignment(Pos.CENTER);
                    stateBox.getChildren().addAll(t, s, row);
                } else if (originFilter == OriginFilter.SUBSCRIBED) {
                    Label t = UiKit.label("No subscribed items here", grid, 17, true);
                    Label s = UiKit.label("Open Online and press SUBSCRIBE to follow updates — or DOWNLOAD for an independent local copy.",
                            Color.web(colors.getGrid(), 0.58), 11.5, false);
                    s.setWrapText(true);
                    s.setMaxWidth(390);
                    s.setTextAlignment(TextAlignment.CENTER);
                    Button online = UiKit.smallButton("BROWSE ONLINE", colors, UiKit.ButtonKind.SECONDARY);
                    online.setOnAction(e -> {
                        originFilter = OriginFilter.ALL;
                        updatesOnly = false;
                        area = Area.ONLINE;
                        onFilterChanged();
                    });
                    Button nb = UiKit.smallButton("+ NEW MAP", colors, UiKit.ButtonKind.PRIMARY);
                    nb.setOnAction(e -> showNewMapForm());
                    HBox row = new HBox(8, online, nb);
                    row.setAlignment(Pos.CENTER);
                    stateBox.getChildren().addAll(t, s, row);
                } else if (offlineError && kindFilter == KindFilter.ALL) {
                    addOfflineState();
                    Button nb = UiKit.smallButton("+ NEW MAP", colors, UiKit.ButtonKind.PRIMARY);
                    nb.setOnAction(e -> showNewMapForm());
                    stateBox.getChildren().add(nb);
                } else if (kindFilter != KindFilter.ALL) {
                    Label t = UiKit.label("No items of this type in My library", grid, 17, true);
                    Label s = UiKit.label("Try another type filter or show all local items.", Color.web(colors.getGrid(), 0.58), 11.5, false);
                    Button all = UiKit.smallButton("SHOW ALL TYPES", colors, UiKit.ButtonKind.SECONDARY);
                    all.setOnAction(e -> {
                        kindFilter = KindFilter.ALL;
                        onFilterChanged();
                    });
                    stateBox.getChildren().addAll(t, s, all);
                } else {
                    Label t = UiKit.label("Your library is empty", grid, 17, true);
                    Label s = UiKit.label("Download maps, circuits, scripts and texture packs in Online, or create a new map to start building.",
                            Color.web(colors.getGrid(), 0.58), 11.5, false);
                    s.setWrapText(true);
                    s.setMaxWidth(390);
                    s.setTextAlignment(TextAlignment.CENTER);
                    Button online = UiKit.smallButton("BROWSE ONLINE", colors, UiKit.ButtonKind.SECONDARY);
                    online.setOnAction(e -> {
                        originFilter = OriginFilter.ALL;
                        area = Area.ONLINE;
                        onFilterChanged();
                    });
                    Button nb = UiKit.smallButton("+ NEW MAP", colors, UiKit.ButtonKind.PRIMARY);
                    nb.setOnAction(e -> showNewMapForm());
                    HBox row = new HBox(8, online, nb);
                    row.setAlignment(Pos.CENTER);
                    stateBox.getChildren().addAll(t, s, row);
                }
            } else {
                Label t = UiKit.label("No items of this type in the catalog", grid, 17, true);
                Label s = UiKit.label("Try another type filter.", Color.web(colors.getGrid(), 0.58), 11.5, false);
                Button all = UiKit.smallButton("SHOW ALL TYPES", colors, UiKit.ButtonKind.SECONDARY);
                all.setOnAction(e -> {
                    kindFilter = KindFilter.ALL;
                    onFilterChanged();
                });
                stateBox.getChildren().addAll(t, s, all);
            }
            return;
        }

        cardsPane.setVisible(true);
        cardsPane.setManaged(true);
        if (cardsScroll != null) {
            double w = cardsScroll.getViewportBounds().getWidth();
            if (w > 0) {
                cardsPane.setPrefWrapLength(Math.max(120, w - 30));
                double cw = computeCardWidth(w);
                if (Math.abs(cw - cardWidth) >= 0.5) {
                    cardWidth = cw;
                    cardBandH = Math.round(cardWidth / CARD_ASPECT);
                }
            }
        }
        // FlowPane: ширина обёртки = viewport - отступы, но с запасом; при точном совпадении
        // (2 карточки ровно в ширину) JavaFX может перенести вторую из-за округления.
        if (cardsScroll != null) {
            double w = cardsScroll.getViewportBounds().getWidth();
            if (w > 0) cardsPane.setPrefWrapLength(Math.max(120, w - 30) + 2);
        }
        for (LibraryEntry e : vis) cardsPane.getChildren().add(buildCard(e));
        schedulePendingScroll();
    }

    private void addOfflineState() {
        Label t = UiKit.label("Could not load the content library", grid, 18, true);
        String err = service.getLastError() == null || service.getLastError().isEmpty() ? "No connection" : service.getLastError();
        Label s = UiKit.label(err, Color.web(colors.getGrid(), 0.66), 12, false);
        s.setWrapText(true);
        s.setMaxWidth(360);
        s.setTextAlignment(TextAlignment.CENTER);
        Button retry = UiKit.button("RETRY", colors, UiKit.ButtonKind.PRIMARY);
        retry.setOnAction(e -> refreshCatalog());
        boolean hasLocal = false;
        if (index != null) for (LibraryEntry e : index.entries) if (e.isLocal()) { hasLocal = true; break; }
        if (hasLocal) {
            Button lib = UiKit.smallButton("OPEN MY LIBRARY", colors, UiKit.ButtonKind.SECONDARY);
            lib.setOnAction(e -> {
                area = Area.LIBRARY;
                originFilter = OriginFilter.ALL;
                onFilterChanged();
            });
            HBox row = new HBox(8, retry, lib);
            row.setAlignment(Pos.CENTER);
            stateBox.getChildren().addAll(t, s, row);
        } else {
            stateBox.getChildren().addAll(t, s, retry);
        }
    }

    private static final class PrimaryAction {
        final String label;
        final boolean primary;
        final boolean disabled;
        final Runnable run;

        PrimaryAction(String label, boolean primary, boolean disabled, Runnable run) {
            this.label = label;
            this.primary = primary;
            this.disabled = disabled;
            this.run = run;
        }
    }

    private PrimaryAction primaryActionFor(LibraryEntry e) {
        if (publishBusy) {
            return new PrimaryAction("WORKING...", true, true, null);
        }
        boolean anyBusy = busyKey != null || catalogBusyKey != null;
        if (busyKey != null && busyKey.equals(e.key)) {
            return new PrimaryAction("WORKING...", true, true, null);
        }
        if (catalogBusyKey != null && catalogBusyKey.equals(e.key)) {
            return new PrimaryAction("WORKING...", true, true, null);
        }
        if (e.status == LibraryEntry.Status.AVAILABLE) {
            return new PrimaryAction("DOWNLOAD", true, anyBusy, () -> requestDownloadLocal(e));
        }
        if (e.status == LibraryEntry.Status.UPDATE) {
            return new PrimaryAction("UPDATE", true, anyBusy, () -> requestDownload(e));
        }
        boolean blocked = anyBusy;
        switch (e.kind) {
            case MAP:
                return new PrimaryAction("PLAY", false, blocked, () -> playMap(e));
            case CIRCUIT:
                return new PrimaryAction("OPEN", false, blocked, () -> openCircuitEditor(e));
            case SCRIPT:
                return new PrimaryAction("OPEN", false, blocked, () -> openScriptEditor(e));
            default:
                if (e.isActiveTexturepack(config.getCurrentTexturepack())) {
                    return new PrimaryAction("ACTIVE", false, true, null);
                }
                return new PrimaryAction("APPLY", false, blocked, () -> applyTexturePack(e));
        }
    }

    private static boolean isSubscribed(LibraryEntry e) {
        return e != null && e.item != null && e.isLocal();
    }

    private double effectiveBusyProgress(LibraryEntry e) {
        return catalogBusyKey != null && catalogBusyKey.equals(e.key) ? catalogProgress : busyProgress;
    }

    private String effectiveBusyMessage(LibraryEntry e) {
        String m = catalogBusyKey != null && catalogBusyKey.equals(e.key) ? catalogMessage : busyMessage;
        return m == null || m.isEmpty() ? "Working..." : m;
    }

    private String pctText(double progress) {
        int pct = (int) Math.round(Math.max(0, Math.min(1, progress)) * 100);
        return pct + "%";
    }

    private VBox buildCard(LibraryEntry e) {
        boolean isSel = e.key.equals(selectedKey);
        Color accent = accentFor(e.kind);
        boolean busy = e.key.equals(busyKey) || e.key.equals(catalogBusyKey);
        final double cw = cardWidth;
        final double bh = cardBandH;
        final double inner = cw - 28;

        VBox card = new VBox(0);
        card.setPrefWidth(cw);
        card.setMinWidth(cw);
        card.setMaxWidth(cw);

        Canvas band = buildBand(e, cw, bh);
        VBox body = new VBox(6);
        body.setPadding(new Insets(11, 13, 11, 13));

        Label type = pill(e.kindLabel(), accent);
        Label size = UiKit.label(e.builtIn ? "BUILT-IN" : sizeText(e.size), Color.web(colors.getGrid(), 0.68), 11, true);
        HBox top = new HBox(6, type, UiKit.spacer(), size);
        top.setAlignment(Pos.CENTER_LEFT);

        Label title = UiKit.label(e.displayTitle(), grid, 16.5, true);
        title.setWrapText(true);
        title.setMaxWidth(inner);

        String descText = e.description == null || e.description.trim().isEmpty()
                ? defaultDescription(e) : clip(e.description, 132);
        Label desc = UiKit.label(descText, Color.web(colors.getGrid(), 0.75), 12.5, false);
        desc.setWrapText(true);
        desc.setMaxWidth(inner);
        desc.setMinHeight(36);

        Label stats = UiKit.label(statsLine(e), Color.web(colors.getGrid(), 0.70), 11.5, true);
        stats.setWrapText(false);

        HBox footer = new HBox(8);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.setPadding(new Insets(3, 0, 0, 0));
        Node badge = statusBadge(e);
        if (badge != null) footer.getChildren().add(badge);
        footer.getChildren().add(UiKit.spacer());

        if (busy) {
            double pr = effectiveBusyProgress(e);
            cardBar = new ProgressBar(pr);
            cardBar.setPrefWidth(96);
            cardBar.setMinWidth(96);
            cardBar.setMaxWidth(96);
            cardBar.setPrefHeight(8);
            cardBar.setStyle("-fx-accent: " + UiKit.toHex(signal) + ";");
            cardPct = UiKit.label(pctText(pr), Color.web(colors.getGrid(), 0.75), 11, true);
            footer.getChildren().addAll(cardBar, cardPct);
        } else if (e.status == LibraryEntry.Status.AVAILABLE) {
            boolean dis = busyKey != null || catalogBusyKey != null || publishBusy;
            Button dl = UiKit.smallButton("DOWNLOAD", colors, UiKit.ButtonKind.PRIMARY, 12.5, 30);
            dl.setDisable(dis);
            dl.setTooltip(new Tooltip("Save a local copy — independent, no subscription"));
            dl.setOnAction(ev -> {
                ev.consume();
                if (selectedKey == null || !selectedKey.equals(e.key)) selectKey(e.key);
                requestDownloadLocal(e);
            });
            Button sub = UiKit.smallButton("SUBSCRIBE", colors, UiKit.ButtonKind.SECONDARY, 12.5, 30);
            sub.setDisable(dis);
            sub.setTooltip(new Tooltip("Save a local copy and follow catalog updates"));
            sub.setOnAction(ev -> {
                ev.consume();
                if (selectedKey == null || !selectedKey.equals(e.key)) selectKey(e.key);
                requestDownload(e);
            });
            footer.getChildren().addAll(sub, dl);
        } else {
            PrimaryAction pa = primaryActionFor(e);
            Button act = UiKit.smallButton(pa.label, colors, pa.primary ? UiKit.ButtonKind.PRIMARY : UiKit.ButtonKind.SECONDARY, 12.5, 30);
            act.setDisable(pa.disabled);
            if ((busyKey != null || catalogBusyKey != null) && !busy) act.setDisable(true);
            act.setOnAction(ev -> {
                ev.consume();
                if (selectedKey == null || !selectedKey.equals(e.key)) selectKey(e.key);
                if (pa.run != null) pa.run.run();
            });
            footer.getChildren().add(act);
        }

        body.getChildren().addAll(top, title, desc, stats, footer);
        card.getChildren().addAll(band, body);
        card.getProperties().put("localOrigin", isLocalOrigin(e));
        card.getProperties().put("accent", accent);
        applyCardStyle(card, isSel, false);

        card.setOnMouseEntered(ev -> applyCardStyle(card, e.key.equals(selectedKey), true));
        card.setOnMouseExited(ev -> applyCardStyle(card, e.key.equals(selectedKey), false));
        card.setOnMousePressed(ev -> {
            if (ev.getButton() == MouseButton.PRIMARY && !publishBusy) applyCardPressedStyle(card);
        });
        card.setOnMouseReleased(ev -> applyCardStyle(card, e.key.equals(selectedKey), card.isHover()));
        card.setOnMouseClicked(ev -> {
            if (ev.getButton() == MouseButton.PRIMARY) {
                if (publishBusy) {
                    ev.consume();
                    return;
                }
                if (!e.key.equals(selectedKey) || isPanelOpen()) selectKey(e.key);
                if (ev.getClickCount() >= 2) {
                    PrimaryAction pa = primaryActionFor(e);
                    if (!pa.disabled && pa.run != null) pa.run.run();
                }
                ev.consume();
            } else if (ev.getButton() == MouseButton.SECONDARY) {
                selectKey(e.key);
                showEntryContextMenu(e, ev.getScreenX(), ev.getScreenY());
                ev.consume();
            }
        });
        card.setOnContextMenuRequested(ev -> {
            selectKey(e.key);
            showEntryContextMenu(e, ev.getScreenX(), ev.getScreenY());
            ev.consume();
        });
        cardNodes.put(e.key, card);
        return card;
    }

    private void showEntryContextMenu(LibraryEntry e, double screenX, double screenY) {
        if (publishBusy) return;
        Window w = window();
        if (w == null) return;
        List<ContextMenuPopup.Item> items = new ArrayList<>();
        items.add(ContextMenuPopup.Item.info(e.displayTitle().toUpperCase(Locale.ROOT)));
        PrimaryAction pa = primaryActionFor(e);
        if (e.status == LibraryEntry.Status.AVAILABLE) {
            items.add(new ContextMenuPopup.Item("DOWNLOAD (LOCAL COPY)", () -> requestDownloadLocal(e)));
            items.add(new ContextMenuPopup.Item("SUBSCRIBE (UPDATES)", () -> requestDownload(e)));
        } else if (e.isLocal()) {
            if (pa.run != null && !pa.disabled) {
                String lbl = pa.label;
                if ("PLAY".equals(lbl) && e.kind == ContentItem.Kind.MAP) lbl = "PLAY MAP";
                else if ("OPEN".equals(lbl) && e.kind == ContentItem.Kind.CIRCUIT) lbl = "OPEN IN EDITOR";
                else if ("OPEN".equals(lbl) && e.kind == ContentItem.Kind.SCRIPT) lbl = "OPEN SCRIPT";
                else if ("APPLY".equals(lbl) && e.kind == ContentItem.Kind.TEXTUREPACK) lbl = "APPLY TEXTURE PACK";
                else if ("UPDATE".equals(lbl) && e.item != null) lbl = "UPDATE TO v" + e.item.version;
                items.add(new ContextMenuPopup.Item(lbl, pa.run));
            }
            if (e.kind == ContentItem.Kind.MAP) {
                items.add(new ContextMenuPopup.Item("RENAME", () -> startRename(e)));
            } else if (e.kind == ContentItem.Kind.CIRCUIT) {
                items.add(new ContextMenuPopup.Item("RENAME", () -> startRename(e)));
                items.add(new ContextMenuPopup.Item("DUPLICATE", () -> duplicateCircuit(e)));
            }
            if (e.kind == ContentItem.Kind.TEXTUREPACK) {
                items.add(new ContextMenuPopup.Item(e.builtIn ? "EDIT AS COPY..." : "EDIT TEXTURE PACK...",
                        () -> editTexturePack(e)));
            }
            if (e.item != null) {
                items.add(new ContextMenuPopup.Item("RESET TO REPOSITORY", () -> requestReset(e)));
                items.add(new ContextMenuPopup.Item("SAVE LOCALLY", () -> saveLocalCopy(e)));
                items.add(ContextMenuPopup.Item.confirm("UNSUBSCRIBE", "CONFIRM UNSUBSCRIBE?",
                        () -> unsubscribeEntry(e)));
            } else if (!e.builtIn) {
                items.add(ContextMenuPopup.Item.confirm("DELETE", "CONFIRM DELETE?", () -> deleteEntry(e)));
            }
            if (items.size() == 1) items.add(ContextMenuPopup.Item.info("NO ACTIONS"));
        }
        if (AdminSession.isSignedIn() && e.item != null) {
            items.add(new ContextMenuPopup.Item("", null, false));
            items.add(new ContextMenuPopup.Item("EDIT INFO...", () -> {
                selectKey(e.key);
                openInfoForm(e);
            }));
            items.add(ContextMenuPopup.Item.confirm("REMOVE FROM CATALOG", "CONFIRM REMOVE FROM CATALOG?", () -> {
                selectKey(e.key);
                startUnpublish(e);
            }));
        }
        if (AdminSession.isSignedIn() && e.isLocal() && !e.builtIn) {
            items.add(new ContextMenuPopup.Item("", null, false));
            items.add(new ContextMenuPopup.Item("PUBLISH TO REPOSITORY...", () -> {
                selectKey(e.key);
                openPublishForm(e);
            }));
        }
        ContextMenuPopup.show(w, screenX, screenY, items);
    }

    private String defaultDescription(LibraryEntry e) {
        switch (e.kind) {
            case MAP: return "Local map \u2014 not subscribed to the catalog";
            case CIRCUIT: return e.circuit != null && e.circuit.description != null && !e.circuit.description.trim().isEmpty()
                    ? clip(e.circuit.description, 132) : "Local integrated circuit";
            case SCRIPT: return "Local script \u2014 not subscribed to the catalog";
            default: return "Local texture pack";
        }
    }

    /**
     * Фон карточки всегда слегка тонирован цветом её типа (map — bridge, circuit — signal,
     * script — not, pack — power), чтобы типы легко различались визуально.
     * Выделение добавляет только толстую нейтральную обводку, не подменяя фон и не
     * используя цвет типа (иначе selection путался бы с CIRCUIT/TEXTURE PACK).
     */
    private void applyCardStyle(VBox card, boolean sel, boolean hover) {
        Object accProp = card.getProperties().get("accent");
        Color accent = accProp instanceof Color ? (Color) accProp : signal;
        String border;
        String width;
        String fill;
        if (sel) {
            border = UiKit.toHex(grid);
            width = "2.75";
            fill = UiKit.toHex(soft(accent, 0.92));
        } else if (hover) {
            border = UiKit.rgba(grid, 0.55);
            width = "1.8";
            fill = UiKit.toHex(soft(accent, 0.90));
        } else {
            border = UiKit.rgba(grid, 0.24);
            width = "1.4";
            fill = UiKit.toHex(soft(accent, 0.92));
        }
        card.setStyle("-fx-background-color: " + fill + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: " + width + ";"
                + "-fx-border-radius: 9; -fx-background-radius: 9; -fx-cursor: hand;");
    }

    private void applyCardPressedStyle(VBox card) {
        Object accProp = card.getProperties().get("accent");
        Color accent = accProp instanceof Color ? (Color) accProp : signal;
        card.setStyle("-fx-background-color: " + UiKit.toHex(soft(accent, 0.86)) + ";"
                + "-fx-border-color: " + UiKit.toHex(grid) + "; -fx-border-width: 2.5;"
                + "-fx-border-radius: 9; -fx-background-radius: 9; -fx-cursor: hand;");
    }

    private String progressText() {
        int pct = (int) Math.round(Math.max(0, Math.min(1, busyProgress)) * 100);
        return pct + "%";
    }

    private Color accentFor(ContentItem.Kind kind) {
        if (typeAccents.isEmpty()) computeTypeAccents();
        Color c = typeAccents.get(kind);
        return c != null ? c : power;
    }

    /**
     * Цвета типов берутся из палитры блоков активной темы, но подбираются так, чтобы у каждого
     * типа был заметный и отличный от остальных оттенок. Основной кандидат (MAP — bridge,
     * CIRCUIT — signal_on, SCRIPT — not, TEXTURE PACK — power) принимается, только если он
     * виден на фоне и не сливается с уже выбранными типами; иначе берётся следующий цвет
     * палитры. Например, в Classic not (#BB22FF) почти совпадает с bridge (#5522FF), поэтому
     * SCRIPT получает зелёный peg, а не второй фиолетовый.
     */
    private void computeTypeAccents() {
        typeAccents.clear();
        // Пул цветов палитры блоков: bridge, signal_on, peg, power, not, getter, text, arrow.
        Color[] pool = {
                bridge, signal, peg, power,
                parseColor(colors.getNot(), signal),
                parseColor(colors.getGetter(), grid),
                parseColor(colors.getText(), grid),
                parseColor(colors.getArrow(), grid)
        };
        // Порядок предпочтений для MAP, CIRCUIT, SCRIPT, TEXTUREPACK.
        int[][] prefs = {
                {0, 1, 2, 4, 3, 5, 6, 7},
                {1, 3, 2, 4, 0, 5, 6, 7},
                {4, 5, 2, 1, 3, 0, 6, 7},
                {3, 4, 2, 0, 1, 5, 6, 7}
        };
        ContentItem.Kind[] kinds = {
                ContentItem.Kind.MAP, ContentItem.Kind.CIRCUIT,
                ContentItem.Kind.SCRIPT, ContentItem.Kind.TEXTUREPACK
        };
        double[] bgLab = labOf(bg);
        double[] gridLab = labOf(grid);
        List<Color> chosen = new ArrayList<>();
        for (int i = 0; i < kinds.length; i++) {
            Color best = null;
            Color fallback = null;
            double fallbackScore = -1;
            for (int idx : prefs[i]) {
                Color c = pool[idx];
                if (c == null) continue;
                double[] lab = labOf(c);
                boolean visible = deltaE(lab, bgLab) >= 28 && deltaE(lab, gridLab) >= 22;
                if (!visible) continue;
                double minDist = 200;
                for (Color d : chosen) minDist = Math.min(minDist, deltaE(lab, labOf(d)));
                if (minDist >= 45) {
                    best = c;
                    break;
                }
                if (minDist > fallbackScore) {
                    fallback = c;
                    fallbackScore = minDist;
                }
            }
            Color pick = best != null ? best : (fallback != null ? fallback : pool[prefs[i][0]]);
            typeAccents.put(kinds[i], pick);
            chosen.add(pick);
        }
    }

    private static double lin(double v) {
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    private static double labF(double t) {
        return t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16.0 / 116.0;
    }

    private static double[] labOf(Color c) {
        double r = lin(c.getRed()), g = lin(c.getGreen()), b = lin(c.getBlue());
        double x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047;
        double y = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        double z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883;
        double fx = labF(x), fy = labF(y), fz = labF(z);
        return new double[]{116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz)};
    }

    private static double deltaE(double[] a, double[] b) {
        double dl = a[0] - b[0], da = a[1] - b[1], db = a[2] - b[2];
        return Math.sqrt(dl * dl + da * da + db * db);
    }

    private static double deltaE(Color a, Color b) {
        return deltaE(labOf(a), labOf(b));
    }

    private Label pill(String text, Color fill) {
        Label l = new Label(text);
        l.setStyle(UiKit.fontCss(10.5, true)
                + "-fx-text-fill: " + UiKit.toHex(contrastOn(fill)) + ";"
                + "-fx-background-color: " + UiKit.toHex(fill) + ";"
                + "-fx-background-radius: 5; -fx-padding: 3 8 3 8;");
        return l;
    }

    /**
     * Статусные маркеры — отдельное семейство: контурная плашка с символом, а не сплошная
     * цветная плашка типа. Поэтому «UPDATE AVAILABLE» (нейтральный ↑) не путается
     * с красным TEXTURE PACK, а SUBSCRIBED (зелёный контур с ●) — с типом или происхождением.
     * Текст плашки остаётся прежним, символ добавляется как graphic.
     */
    private Label badge(String text, String glyph, Color accent) {
        Color fill = soft(accent, 0.90);
        Color textColor = UiKit.readableOn(fill, grid, 4.5);
        Label l = new Label(text);
        l.setStyle(UiKit.fontCss(10.5, true)
                + "-fx-text-fill: " + UiKit.toHex(textColor) + ";"
                + "-fx-background-color: " + UiKit.toHex(fill) + ";"
                + "-fx-border-color: " + UiKit.rgba(accent, 0.78) + ";"
                + "-fx-border-width: 1.2; -fx-border-radius: 5; -fx-background-radius: 5;"
                + "-fx-padding: 2 7 2 6;");
        if (glyph != null && !glyph.isEmpty()) {
            Label g = new Label(glyph);
            g.setStyle(UiKit.fontCss(10.5, true)
                    + "-fx-text-fill: " + UiKit.toHex(UiKit.readableOn(fill, accent, 4.5)) + ";");
            l.setGraphic(g);
            l.setGraphicTextGap(4);
        }
        return l;
    }

    private Node statusBadge(LibraryEntry e) {
        switch (e.status) {
            case UPDATE: return badge("UPDATE AVAILABLE", "\u2191", grid);
            case INSTALLED: return badge("SUBSCRIBED", "\u25CF", peg);
            case INSTALLED_MODIFIED: return badge("SUBSCRIBED \u00B7 MODIFIED", "\u25CF", grid);
            default:
                // Чисто локальный файл и неподписанный онлайн-элемент различаются плашкой на превью.
                return null;
        }
    }

    private int scriptLines(LibraryEntry e) {
        if (e == null || e.kind != ContentItem.Kind.SCRIPT) return 0;
        if (e.item != null && e.item.lines > 0) return e.item.lines;
        if (e.localPath != null && Files.isRegularFile(e.localPath)) {
            try {
                String text = Files.readString(e.localPath, java.nio.charset.StandardCharsets.UTF_8);
                if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
                int count = 0, n = text.length();
                for (int i = 0; i < n; i++) {
                    char c = text.charAt(i);
                    if (c == '\r') {
                        count++;
                        if (i + 1 < n && text.charAt(i + 1) == '\n') i++;
                    } else if (c == '\n') {
                        count++;
                    }
                }
                if (n > 0 && text.charAt(n - 1) != '\n' && text.charAt(n - 1) != '\r') count++;
                return count;
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    private String statsLine(LibraryEntry e) {
        if (e.kind == ContentItem.Kind.MAP) {
            if (e.mapStats != null) {
                return e.mapStats.logicGates + " gates \u00B7 " + e.mapStats.arrows + " arrows \u00B7 "
                        + (e.item != null ? e.item.layers + " layers" : e.mapStats.totalBlocks + " blocks");
            }
            if (e.item != null) {
                return e.item.logicGates + " gates \u00B7 " + e.item.arrows + " arrows \u00B7 " + e.item.layers + " layers";
            }
            return "Map";
        }
        if (e.kind == ContentItem.Kind.CIRCUIT) {
            if (e.circuit != null) {
                CircuitDefinition d = e.circuit;
                int ports = d.ports == null ? 0 : d.ports.size();
                int in = d.countKind(com.app.circuit.Port.Kind.IN);
                int out = d.countKind(com.app.circuit.Port.Kind.OUT);
                return ports + " ports (" + in + " IN / " + out + " OUT) \u00B7 "
                        + d.getBlockWidth() + "\u00D7" + d.getBlockHeight();
            }
            if (e.item != null) {
                return e.item.ports + " ports (" + e.item.inputs + " IN / " + e.item.outputs + " OUT) \u00B7 "
                        + (e.item.width + 2) + "\u00D7" + (e.item.height + 2);
            }
            return "Circuit";
        }
        if (e.kind == ContentItem.Kind.SCRIPT) {
            int lines = scriptLines(e);
            return (lines > 0 ? lines + " lines \u00B7 " : "") + "Logica script";
        }
        int files = e.item != null ? e.item.files.size() : 0;
        int sprites = e.packSprites.size();
        int colorsN = 0;
        for (String k : e.packColors.keySet()) if (!"author".equals(k)) colorsN++;
        if (files > 0) return files + " files \u00B7 " + sprites + " sprites";
        return sprites + " sprites \u00B7 " + colorsN + " colors";
    }

    // ============================================================
    // Превью-полоса
    // ============================================================

    private static boolean isLocalOrigin(LibraryEntry e) {
        return e.item == null;
    }

    private Canvas buildBand(LibraryEntry e, double w, double h) {
        Canvas c = new Canvas(w, h);
        GraphicsContext gc = c.getGraphicsContext2D();
        boolean localOrigin = isLocalOrigin(e);
        Image local = LibraryPreviewRenderer.get(e);
        if (local != null) {
            drawPreviewImage(gc, local, w, h);
        } else {
            ContentItem item = e.item;
            boolean drawable = e.kind == ContentItem.Kind.MAP || e.kind == ContentItem.Kind.CIRCUIT
                || e.kind == ContentItem.Kind.SCRIPT;
            if (item != null && drawable) {
                // Карты и схемы каталога (даже без локальной копии) рисуем текущей палитрой из исходника;
                // пока он грузится или недоступен — показываем сохранённую PNG-миниатюру каталога.
                Object parsed = ContentPreviewLoader.getSource(item);
                Image themed = parsed == null ? null : LibraryPreviewRenderer.getForItem(e, parsed);
                if (themed != null) {
                    drawPreviewImage(gc, themed, w, h);
                } else {
                    Image cached = ContentPreviewLoader.getPreview(item);
                    if (cached != null) {
                        drawPreviewImage(gc, cached, w, h);
                    } else {
                        drawBand(gc, e, w, h);
                        if (item.preview != null && !item.preview.isEmpty()) {
                            ContentPreviewLoader.requestPreview(item, loaded -> {
                                Object p2 = ContentPreviewLoader.getSource(item);
                                Image t2 = p2 == null ? null : LibraryPreviewRenderer.getForItem(e, p2);
                                drawPreviewImage(gc, t2 != null ? t2 : loaded, w, h);
                                drawOriginRibbon(gc, w, h, localOrigin);
                            });
                        }
                    }
                    ContentPreviewLoader.requestSource(item, (file, parsedNow) -> {
                        Image t3 = LibraryPreviewRenderer.getForItem(e, parsedNow);
                        if (t3 == null) return;
                        drawPreviewImage(gc, t3, w, h);
                        drawOriginRibbon(gc, w, h, localOrigin);
                    });
                }
            } else if (item != null) {
                Image cached = ContentPreviewLoader.getPreview(item);
                if (cached != null) {
                    drawPreviewImage(gc, cached, w, h);
                } else {
                    drawBand(gc, e, w, h);
                    if (item.preview != null && !item.preview.isEmpty()) {
                        ContentPreviewLoader.requestPreview(item, loaded -> {
                            drawPreviewImage(gc, loaded, w, h);
                            drawOriginRibbon(gc, w, h, localOrigin);
                        });
                    }
                }
            } else {
                drawBand(gc, e, w, h);
            }
        }
        drawOriginRibbon(gc, w, h, localOrigin);
        return c;
    }

    /** Угловая плашка на превью: LOCAL — тёмная заливка, ONLINE — светлая с контуром (цвет не занят типом). */
    private void drawOriginRibbon(GraphicsContext gc, double w, double h, boolean localOrigin) {
        String text = localOrigin ? "LOCAL" : "ONLINE";
        Color fill = localOrigin ? grid : bg;
        Color fg = localOrigin ? contrastOn(grid) : UiKit.readableOn(bg, grid, 4.5);
        double fs = 11.0;
        gc.setFont(Font.font("Monospaced", FontWeight.BOLD, fs));
        double tw = text.length() * fs * 0.62 + 16;
        double x = 10, y = 10, rh = 21;
        gc.setFill(Color.color(fill.getRed(), fill.getGreen(), fill.getBlue(), localOrigin ? 0.95 : 0.94));
        gc.fillRoundRect(x, y, tw, rh, 5, 5);
        if (!localOrigin) {
            gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.80));
            gc.setLineWidth(1.2);
            gc.strokeRoundRect(x + 0.6, y + 0.6, tw - 1.2, rh - 1.2, 5, 5);
        }
        gc.setFill(fg);
        gc.setTextAlign(TextAlignment.LEFT);
        gc.setTextBaseline(javafx.geometry.VPos.CENTER);
        gc.fillText(text, x + 8, y + rh / 2.0 + 0.5);
    }

    private void drawPreviewImage(GraphicsContext gc, Image img, double w, double h) {
        if (img == null) return;
        gc.clearRect(0, 0, w, h);
        gc.save();
        try {
            roundRectPath(gc, 0, 0, w, h, 10);
            gc.clip();
            gc.drawImage(img, 0, 0, w, h);
        } finally {
            gc.restore();
        }
        gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.18));
        gc.setLineWidth(1.5);
        gc.strokeRoundRect(0.75, 0.75, w - 1.5, h - 1.5, 10, 10);
    }

    private static void roundRectPath(GraphicsContext gc, double x, double y, double w, double h, double r) {
        gc.beginPath();
        gc.moveTo(x + r, y);
        gc.lineTo(x + w - r, y);
        gc.arcTo(x + w, y, x + w, y + r, r);
        gc.lineTo(x + w, y + h - r);
        gc.arcTo(x + w, y + h, x + w - r, y + h, r);
        gc.lineTo(x + r, y + h);
        gc.arcTo(x, y + h, x, y + h - r, r);
        gc.lineTo(x, y + r);
        gc.arcTo(x, y, x + r, y, r);
        gc.closePath();
    }

    private void drawBand(GraphicsContext gc, LibraryEntry e, double w, double h) {
        gc.clearRect(0, 0, w, h);
        if (e.kind == ContentItem.Kind.TEXTUREPACK) {
            Color pbg = parseColor(e.packColors.get("background"), bg);
            Color pgrid = parseColor(e.packColors.get("grid"), grid);
            Color parrow = parseColor(e.packColors.get("arrow"), grid);
            Color pbridge = parseColor(e.packColors.get("bridge"), bridge);
            Color pnot = parseColor(e.packColors.get("not"), power);
            Color ppower = parseColor(e.packColors.get("power"), power);
            Color psig = parseColor(e.packColors.get("signal_on"), signal);
            Color ppeg = parseColor(e.packColors.get("peg"), peg);
            gc.setFill(pbg);
            gc.fillRoundRect(0, 0, w, h, 10, 10);
            gc.setStroke(Color.color(pgrid.getRed(), pgrid.getGreen(), pgrid.getBlue(), 0.22));
            gc.setLineWidth(1);
            double step = Math.max(12, h / 3.0);
            for (double x = step; x < w; x += step) gc.strokeLine(x, 0, x, h);
            for (double y = step; y < h; y += step) gc.strokeLine(0, y, w, y);
            double size = Math.min(26, h * 0.26);
            double cy = h / 2.0;
            double startX = Math.max(16, w * 0.16);
            double gap = size * 1.55;
            gc.setFill(psig);
            gc.fillRoundRect(startX - 8, cy - size * 0.95, w * 0.44, size * 1.9, 5, 5);
            double ax = startX + size * 0.5;
            gc.setFill(parrow);
            gc.fillPolygon(new double[]{ax - size * 0.35, ax - size * 0.35, ax + size * 0.55},
                    new double[]{cy - size * 0.55, cy + size * 0.55, cy}, 3);
            double bx = startX + size * 0.5 + gap;
            gc.setFill(pbridge);
            gc.fillRoundRect(bx - size * 0.5, cy - size * 0.5, size, size, 3, 3);
            double nx = bx + gap;
            gc.setFill(pnot);
            gc.fillPolygon(new double[]{nx, nx + size * 0.55, nx, nx - size * 0.55},
                    new double[]{cy - size * 0.55, cy, cy + size * 0.55, cy}, 4);
            double px = nx + gap;
            gc.setFill(ppeg);
            gc.fillOval(px - size * 0.42, cy - size * 0.42, size * 0.84, size * 0.84);
            double wx = px + gap;
            gc.setFill(ppower);
            gc.fillRoundRect(wx - size * 0.5, cy - size * 0.5, size, size, 3, 3);
            gc.setStroke(Color.color(parrow.getRed(), parrow.getGreen(), parrow.getBlue(), 0.55));
            gc.setLineWidth(2);
            double lx = Math.min(w - 22, wx + gap * 0.9);
            gc.strokeLine(lx, cy - size * 0.5, lx + 24, cy - size * 0.5);
            gc.strokeLine(lx, cy, lx + 24, cy);
            gc.strokeLine(lx, cy + size * 0.5, lx + 24, cy + size * 0.5);
            gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.18));
            gc.setLineWidth(1.5);
            gc.strokeRoundRect(0.75, 0.75, w - 1.5, h - 1.5, 10, 10);
            return;
        }
        Color accent = accentFor(e.kind);
        gc.setFill(soft(accent, 0.87));
        gc.fillRoundRect(0, 0, w, h, 10, 10);
        gc.setStroke(Color.color(accent.getRed(), accent.getGreen(), accent.getBlue(), 0.16));
        gc.setLineWidth(1);
        double cell = Math.max(14, h / 3.2);
        for (double x = cell; x < w; x += cell) gc.strokeLine(x, 0, x, h);
        for (double y = cell; y < h; y += cell) gc.strokeLine(0, y, w, y);
        gc.setFill(accent);
        gc.fillRect(0, h - 3, w, 3);
        String bandLabel = bandText(e);
        double fs = Math.max(10, Math.min(44, Math.min(h * 0.36, (w - 34) / (0.62 * Math.max(1, bandLabel.length())))));
        gc.setFont(Font.font("Monospaced", FontWeight.BOLD, fs));
        gc.setFill(grid);
        gc.setTextAlign(TextAlignment.LEFT);
        gc.setTextBaseline(javafx.geometry.VPos.CENTER);
        gc.fillText(bandLabel, 16, h / 2.0 - 1);
        gc.setStroke(Color.color(grid.getRed(), grid.getGreen(), grid.getBlue(), 0.16));
        gc.setLineWidth(1.5);
        gc.strokeRoundRect(0.75, 0.75, w - 1.5, h - 1.5, 10, 10);
    }

    private String bandText(LibraryEntry e) {
        String s;
        if (e.kind == ContentItem.Kind.CIRCUIT) {
            String label = e.circuit != null ? e.circuit.label : (e.item != null ? e.item.label : "");
            if (label != null && !label.trim().isEmpty()) s = label.trim();
            else s = e.displayTitle();
        } else {
            s = e.displayTitle();
        }
        return s.toUpperCase(Locale.ROOT);
    }

    // ============================================================
    // Правая панель: детали / формы
    // ============================================================

    private void refreshDetail() {
        if (detailBox == null || mode != Mode.LIBRARY) return;
        detailBox.getChildren().clear();
        detailFooter.getChildren().clear();
        detailBar = null;
        detailStatus = null;
        publishBar = null;
        publishStatus = null;
        if (adminPanelOpen) {
            detailFooter.setVisible(true);
            detailFooter.setManaged(true);
            buildAdminPanel();
            return;
        }
        if (publishKey != null) {
            detailFooter.setVisible(true);
            detailFooter.setManaged(true);
            buildPublishPanel();
            return;
        }
        if (newMapForm) {
            detailFooter.setVisible(true);
            detailFooter.setManaged(true);
            buildNewMapForm();
            return;
        }
        LibraryEntry e = selectedEntry();
        if (renameKey != null && e != null && renameKey.equals(e.key)) {
            detailFooter.setVisible(true);
            detailFooter.setManaged(true);
            buildRenameForm(e);
            return;
        }
        renameKey = null;
        detailFooter.setVisible(e != null);
        detailFooter.setManaged(e != null);
        if (e == null) {
            detailBox.getChildren().add(detailCaption("DETAILS"));
            Label t = UiKit.label("Select an item", Color.web(colors.getGrid(), 0.62), 15, true);
            Label s = UiKit.label("Pick a map, circuit or texture pack in the feed, or create a new map to start building.",
                    Color.web(colors.getGrid(), 0.58), 12, false);
            s.setWrapText(true);
            s.setMaxWidth(310);
            detailBox.getChildren().addAll(t, s);
            detailScroll.setVvalue(0);
            return;
        }
        boolean busy = e.key.equals(busyKey) || e.key.equals(catalogBusyKey);
        Color accent = accentFor(e.kind);

        detailBox.getChildren().add(detailCaption("DETAILS"));
        Canvas prev = buildBand(e, DETAIL_W, DETAIL_BAND_H);
        detailBox.getChildren().add(prev);

        Label title = UiKit.label(e.displayTitle(), grid, 21, true);
        title.setWrapText(true);
        title.setMaxWidth(318);
        detailBox.getChildren().add(title);

        String meta = metaText(e);
        if (!meta.isEmpty()) {
            Label metaL = UiKit.label(meta, Color.web(colors.getGrid(), 0.72), 11.5, true);
            metaL.setWrapText(true);
            metaL.setMaxWidth(318);
            detailBox.getChildren().add(metaL);
        }

        HBox badges = new HBox(6, pill(e.kindLabel(), accent));
        Node sb = statusBadge(e);
        if (sb != null) badges.getChildren().add(sb);
        badges.setAlignment(Pos.CENTER_LEFT);
        detailBox.getChildren().add(badges);
        detailBox.getChildren().add(originLine(e));

        if (e.description != null && !e.description.trim().isEmpty()) {
            Label desc = UiKit.label(e.description, Color.web(colors.getGrid(), 0.78), 12.5, false);
            desc.setWrapText(true);
            desc.setMaxWidth(318);
            desc.setLineSpacing(2);
            detailBox.getChildren().add(desc);
        } else if (e.kind == ContentItem.Kind.CIRCUIT && e.circuit != null
                && e.circuit.description != null && !e.circuit.description.trim().isEmpty()) {
            Label desc = UiKit.label(e.circuit.description, Color.web(colors.getGrid(), 0.78), 12.5, false);
            desc.setWrapText(true);
            desc.setMaxWidth(318);
            desc.setLineSpacing(2);
            detailBox.getChildren().add(desc);
        }

        if (!e.tags.isEmpty()) {
            FlowPane tags = new FlowPane(5, 5);
            tags.setPrefWrapLength(318);
            for (String tag : e.tags) {
                Label chip = new Label(tag);
                chip.setStyle(UiKit.fontCss(10.5, true)
                        + "-fx-text-fill: " + UiKit.rgba(grid, 0.74) + ";"
                        + "-fx-background-color: " + UiKit.toHex(soft(grid, 0.9)) + ";"
                        + "-fx-background-radius: 5; -fx-padding: 3 8 3 8;");
                tags.getChildren().add(chip);
            }
            detailBox.getChildren().add(tags);
        }

        if (e.kind == ContentItem.Kind.TEXTUREPACK) {
            detailBox.getChildren().add(detailCaption("SPRITES"));
            detailBox.getChildren().add(buildSpritesGrid(e));
            detailBox.getChildren().add(detailCaption("PALETTE"));
            detailBox.getChildren().add(buildPaletteGrid(e));
            if (!e.author.isEmpty()) {
                Label author = UiKit.label("Author: " + e.author, Color.web(colors.getGrid(), 0.6), 11.5, true);
                detailBox.getChildren().add(author);
            }
        } else {
            detailBox.getChildren().add(buildStats(e));
        }

        Label fileInfo = UiKit.label(fileInfoText(e), Color.web(colors.getGrid(), 0.68), 11.5, false);
        fileInfo.setWrapText(true);
        fileInfo.setMaxWidth(318);
        detailBox.getChildren().add(fileInfo);

        buildDetailFooter(e, busy);
        detailScroll.setVvalue(0);
    }

    /** Строка-пояснение в деталях: одна короткая фраза вместо нескольких одинаковых плашек. */
    private Label originLine(LibraryEntry e) {
        Label note = UiKit.label(originNote(e), Color.web(colors.getGrid(), 0.70), 11.5, false);
        note.setWrapText(true);
        note.setMaxWidth(318);
        return note;
    }

    private String originNote(LibraryEntry e) {
        if (e.builtIn) {
            return "Built-in original theme \u2014 always available on this PC; no files in data/texturepacks.";
        }
        if (e.item == null) {
            return "Local file on this PC \u2014 independent of the catalog.";
        }
        int v = e.item.version;
        switch (e.status) {
            case AVAILABLE:
                return "Online catalog v" + v + " \u2014 DOWNLOAD saves an independent local copy, SUBSCRIBE also brings updates.";
            case UPDATE:
                return "Subscribed \u2014 catalog v" + v + " is newer than your local copy.";
            case INSTALLED_MODIFIED:
                return "Subscribed \u2014 local copy was edited on this PC; RESET restores catalog v" + v + ".";
            default:
                return "Subscribed to catalog v" + v + " \u2014 local copy is up to date; updates arrive here.";
        }
    }

    private String metaText(LibraryEntry e) {
        List<String> parts = new ArrayList<>();
        if (!e.author.isEmpty()) parts.add(e.author);
        if (e.item != null) {
            parts.add("v" + e.item.version);
            if (e.updated != null && !e.updated.isEmpty()) parts.add(e.updated);
        }
        if (e.status == LibraryEntry.Status.INSTALLED_MODIFIED || e.localModified) parts.add("changed locally");
        if (e.builtIn) parts.add("built-in");
        return String.join("  \u00B7  ", parts);
    }

    private Label detailCaption(String text) {
        return UiKit.label(text, Color.web(colors.getGrid(), 0.62), 11, true);
    }

    private void buildDetailFooter(LibraryEntry e, boolean busy) {
        detailFooter.getChildren().clear();
        if (busy) {
            double prog = effectiveBusyProgress(e);
            detailStatus = UiKit.label(effectiveBusyMessage(e), Color.web(colors.getGrid(), 0.72), 11.5, true);
            detailStatus.setWrapText(true);
            detailStatus.setMaxWidth(318);
            detailBar = new ProgressBar(prog);
            detailBar.setPrefWidth(318);
            detailBar.setMaxWidth(318);
            detailBar.setPrefHeight(10);
            detailBar.setStyle("-fx-accent: " + UiKit.toHex(signal) + ";");
            Button waitBtn = bigPrimaryButton("WORKING...", null);
            waitBtn.setDisable(true);
            detailFooter.getChildren().addAll(detailBar, detailStatus, waitBtn);
            return;
        }

        // Дополнительные действия (мелкие кнопки)
        FlowPane extra = new FlowPane(6, 6);
        extra.setPrefWrapLength(318);
        extra.setMaxWidth(318);

        boolean hasLocal = e.isLocal();
        if (hasLocal) {
            boolean linked = e.item != null;
            if (e.kind == ContentItem.Kind.MAP) {
                extra.getChildren().add(smallAction("RENAME", false, () -> startRename(e)));
            } else if (e.kind == ContentItem.Kind.CIRCUIT) {
                extra.getChildren().add(smallAction("RENAME", false, () -> startRename(e)));
                extra.getChildren().add(smallAction("DUPLICATE", false, () -> duplicateCircuit(e)));
            }
            if (e.kind == ContentItem.Kind.TEXTUREPACK) {
                if (e.builtIn) {
                    Button edit = smallAction("EDIT AS COPY...", false, () -> editTexturePack(e));
                    Tooltip.install(edit, new Tooltip("Create an editable local copy of the built-in Classic theme"));
                    extra.getChildren().add(edit);
                } else {
                    Button edit = smallAction("EDIT TEXTURE PACK", false, () -> editTexturePack(e));
                    Tooltip.install(edit, new Tooltip("Open pixel editor: sprites, palette and live block preview"));
                    extra.getChildren().add(edit);
                }
            }
            if (e.item != null) {
                boolean armedReset = e.key.equals(resetArmedKey);
                extra.getChildren().add(smallAction(armedReset ? "CONFIRM RESET?" : "RESET TO REPOSITORY", armedReset,
                        () -> confirmOrRunReset(e)));
                Button saveLocal = smallAction("SAVE LOCALLY", false, () -> saveLocalCopy(e));
                Tooltip.install(saveLocal, new Tooltip("Stop updates and keep this file as an independent local copy"));
                extra.getChildren().add(saveLocal);
                boolean armedUnsub = e.key.equals(unsubscribeArmedKey);
                Button unsub = smallAction(armedUnsub ? "CONFIRM UNSUBSCRIBE?" : "UNSUBSCRIBE", armedUnsub,
                        () -> confirmOrRunUnsubscribe(e));
                Tooltip.install(unsub, new Tooltip("Unsubscribe and delete the downloaded local copy; the item stays in Online"));
                extra.getChildren().add(unsub);
            } else if (!e.builtIn) {
                boolean armedDelete = e.key.equals(deleteArmedKey);
                extra.getChildren().add(smallAction(armedDelete ? "CONFIRM DELETE?" : "DELETE", armedDelete,
                        () -> confirmOrRunDelete(e)));
            }
            if (!e.builtIn && AdminSession.isSignedIn() && busyKey == null && catalogBusyKey == null) {
                extra.getChildren().add(smallAction(e.item != null ? "PUBLISH UPDATE" : "PUBLISH TO REPOSITORY", false,
                        () -> openPublishForm(e)));
            }
        }
        if (AdminSession.isSignedIn() && busyKey == null && catalogBusyKey == null) {
            if (e.item != null) {
                extra.getChildren().add(smallAction("EDIT INFO", false, () -> openInfoForm(e)));
                boolean armed = e.key.equals(catalogRemoveArmedKey);
                extra.getChildren().add(smallAction(armed ? "CONFIRM REMOVE FROM CATALOG?" : "REMOVE FROM CATALOG", armed,
                        () -> confirmOrRunUnpublish(e)));
            }
        }

        if (extra.getChildren().size() > 0) detailFooter.getChildren().add(extra);

        if (e.status == LibraryEntry.Status.AVAILABLE) {
            Button sub = UiKit.button("SUBSCRIBE", colors, UiKit.ButtonKind.SECONDARY, 13, 42);
            sub.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(sub, Priority.ALWAYS);
            sub.setTooltip(new Tooltip("Save a local copy and follow catalog updates"));
            sub.setOnAction(ev -> requestDownload(e));
            Button dl = UiKit.button("DOWNLOAD \u00B7 " + sizeText(e.size), colors, UiKit.ButtonKind.PRIMARY, 13, 42);
            dl.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(dl, Priority.ALWAYS);
            dl.setTooltip(new Tooltip("Save a local copy — independent, no subscription"));
            dl.setOnAction(ev -> requestDownloadLocal(e));
            HBox row = new HBox(8, sub, dl);
            row.setAlignment(Pos.CENTER_LEFT);
            detailFooter.getChildren().add(row);
            return;
        }
        PrimaryAction pa = primaryActionFor(e);
        String label = pa.label;
        if (e.isLocal()) {
            if ("OPEN".equals(label) && e.kind == ContentItem.Kind.CIRCUIT) label = "OPEN IN EDITOR";
            else if ("OPEN".equals(label) && e.kind == ContentItem.Kind.SCRIPT) label = "OPEN SCRIPT";
            else if ("PLAY".equals(label) && e.kind == ContentItem.Kind.MAP) label = "PLAY MAP";
            else if ("APPLY".equals(label) && e.kind == ContentItem.Kind.TEXTUREPACK) label = "APPLY TEXTURE PACK";
            else if ("ACTIVE".equals(label) && e.kind == ContentItem.Kind.TEXTUREPACK) label = "ACTIVE TEXTURE PACK";
        }
        if (e.status == LibraryEntry.Status.UPDATE && e.item != null) {
            label = "UPDATE TO v" + e.item.version;
        }
        Button action = UiKit.button(label, colors, UiKit.ButtonKind.PRIMARY, 15, 42);
        action.setMaxWidth(Double.MAX_VALUE);
        if (pa.disabled) {
            action.setDisable(true);
        } else if (pa.run != null) {
            action.setOnAction(ev -> pa.run.run());
        }
        detailFooter.getChildren().add(action);
    }

    /** Сделать подписанную копию независимой: снять подписку, файл остаётся на ПК. */
    /**
     * SAVE LOCALLY — отдельная функция: отписаться от обновлений, но оставить файл на диске
     * как независимую локальную копию (запись подписки удаляется, файл не трогается).
     */
    private void saveLocalCopy(LibraryEntry e) {
        if (e == null || e.item == null || !e.isLocal() || busyKey != null || catalogBusyKey != null) return;
        ContentItem item = e.item;
        String localFile = e.localFile;
        state.unregister(item.kind, item.id);
        String localKey = LibraryIndex.localKey(item.kind, localFile);
        pendingScrollKey = null;
        selectedKey = null;
        pendingScrollKey = localKey;
        reloadIndex(localKey);
        if (!localKey.equals(selectedKey) || !isVisibleKey(localKey)) {
            pendingScrollKey = null;
            selectKeyByKey(localKey);
            pendingScrollKey = localKey;
            refreshAll();
        } else {
            refreshChrome();
        }
        setNotice("Saved \"" + item.displayTitle() + "\" locally \u2014 file stays on this PC as an independent copy; updates stopped", false);
    }

    /** UNSUBSCRIBE — отдельная функция: снять подписку и удалить скачанную локальную копию; элемент остаётся в Online. */
    private void unsubscribeEntry(LibraryEntry e) {
        if (e == null || e.item == null || !e.isLocal() || busyKey != null || catalogBusyKey != null) return;
        removeLocalEntry(e, true);
    }

    private Button smallAction(String text, boolean danger, Runnable run) {
        Button b = UiKit.smallButton(text, colors, danger ? UiKit.ButtonKind.DANGER : UiKit.ButtonKind.SECONDARY, 12.5, 30);
        b.setOnAction(ev -> run.run());
        return b;
    }

    private void confirmOrRunDelete(LibraryEntry e) {
        if (!e.key.equals(deleteArmedKey)) {
            deleteArmedKey = e.key;
            resetArmedKey = null;
            unsubscribeArmedKey = null;
            refreshDetail();
            return;
        }
        deleteArmedKey = null;
        deleteEntry(e);
    }

    private void confirmOrRunUnsubscribe(LibraryEntry e) {
        if (!e.key.equals(unsubscribeArmedKey)) {
            unsubscribeArmedKey = e.key;
            deleteArmedKey = null;
            resetArmedKey = null;
            refreshDetail();
            return;
        }
        unsubscribeArmedKey = null;
        unsubscribeEntry(e);
    }

    private void confirmOrRunReset(LibraryEntry e) {
        if (!e.key.equals(resetArmedKey)) {
            resetArmedKey = e.key;
            deleteArmedKey = null;
            unsubscribeArmedKey = null;
            refreshDetail();
            return;
        }
        resetArmedKey = null;
        requestReset(e);
    }

    private void buildNewMapForm() {
        detailBox.getChildren().add(detailCaption("NEW MAP"));
        Label title = UiKit.label("Create a new map", grid, 20, true);
        Label hint = wrappedLabel("The map is saved to data/maps and opened in the editor right away.",
                Color.web(colors.getGrid(), 0.68), 12.5, false, 318);
        TextField name = UiKit.field(colors, "", 48);
        name.setPromptText("Map name");
        Label error = wrappedLabel("", power, 11.5, true, 318);
        error.setVisible(false);
        error.setManaged(false);

        Runnable submit = () -> {
            String raw = name.getText() == null ? "" : name.getText().trim();
            if (raw.isEmpty()) {
                error.setText("Enter a map name.");
                error.setVisible(true);
                error.setManaged(true);
                return;
            }
            if (raw.length() > 64) {
                error.setText("Map name is too long (max 64 characters).");
                error.setVisible(true);
                error.setManaged(true);
                return;
            }
            if (MapManager.mapExists(raw)) {
                error.setText("A map with this name already exists.");
                error.setVisible(true);
                error.setManaged(true);
                return;
            }
            if (!MapManager.saveMap(raw, new World())) {
                error.setText("Could not save the map.");
                error.setVisible(true);
                error.setManaged(true);
                return;
            }
            newMapForm = false;
            playMapStem(raw);
        };
        Button create = bigPrimaryButton("CREATE & PLAY", submit);
        name.setOnAction(ev -> submit.run());
        Button cancel = footerSmallButton("CANCEL", UiKit.ButtonKind.SECONDARY, () -> {
            newMapForm = false;
            ensureSelection();
            refreshAll();
        });

        detailBox.getChildren().addAll(title, hint, detailCaption("MAP NAME"), name, error);
        detailFooter.getChildren().addAll(create, cancel);
        detailScroll.setVvalue(0);
        Platform.runLater(name::requestFocus);
    }

    private void buildRenameForm(LibraryEntry e) {
        detailBox.getChildren().add(detailCaption(e.kind == ContentItem.Kind.MAP ? "RENAME MAP" : "RENAME CIRCUIT"));
        Label title = UiKit.label("Rename \"" + e.displayTitle() + "\"", grid, 19, true);
        title.setWrapText(true);
        title.setMaxWidth(318);
        String current = e.kind == ContentItem.Kind.MAP ? e.localStem() : e.displayTitle();
        TextField name = UiKit.field(colors, current, 48);
        name.setPromptText("New name");
        Label error = wrappedLabel("", power, 11.5, true, 318);
        error.setVisible(false);
        error.setManaged(false);

        Runnable submit = () -> {
            String raw = name.getText() == null ? "" : name.getText().trim();
            if (raw.isEmpty()) {
                showFormError(error, "Enter a name.");
                return;
            }
            if (raw.equals(current)) {
                renameKey = null;
                styleAreaButtons();
                refreshDetail();
                return;
            }
            if (e.kind == ContentItem.Kind.MAP) {
                if (MapManager.mapExists(raw)) {
                    showFormError(error, "A map with this name already exists.");
                    return;
                }
                if (!MapManager.renameMap(current, raw)) {
                    showFormError(error, "Could not rename the map.");
                    return;
                }
                String newFile = ContentState.sanitizeFilename(raw) + ".logicmap";
                state.relink(ContentItem.Kind.MAP, e.localFile, newFile);
                renameKey = null;
                setNotice("Renamed map to \"" + raw + "\"", false);
                reloadIndex(LibraryIndex.localKey(ContentItem.Kind.MAP, newFile));
            } else {
                CircuitDefinition d = e.circuit;
                if (d == null) {
                    showFormError(error, "Circuit could not be loaded.");
                    return;
                }
                for (CircuitDefinition x : CircuitLibrary.loadAll()) {
                    if (!x.id.equals(d.id) && x.name != null && x.name.equalsIgnoreCase(raw)) {
                        showFormError(error, "A circuit with this name already exists.");
                        return;
                    }
                }
                String oldFile = e.localFile;
                d.name = raw;
                if (!CircuitLibrary.save(d)) {
                    showFormError(error, "Could not rename the circuit.");
                    return;
                }
                Path nf = CircuitLibrary.fileOf(d.id);
                String newFile = nf == null ? oldFile : nf.getFileName().toString();
                state.relink(ContentItem.Kind.CIRCUIT, oldFile, newFile);
                renameKey = null;
                setNotice("Renamed circuit to \"" + raw + "\"", false);
                reloadIndex(LibraryIndex.localKey(ContentItem.Kind.CIRCUIT, newFile));
            }
        };
        Button save = bigPrimaryButton("RENAME", submit);
        name.setOnAction(ev -> submit.run());
        Button cancel = footerSmallButton("CANCEL", UiKit.ButtonKind.SECONDARY, () -> {
            renameKey = null;
            styleAreaButtons();
            refreshDetail();
        });

        detailBox.getChildren().addAll(title, detailCaption("NEW NAME"), name, error);
        detailFooter.getChildren().addAll(save, cancel);
        detailScroll.setVvalue(0);
        Platform.runLater(() -> {
            name.requestFocus();
            name.selectAll();
        });
    }

    private void showFormError(Label error, String text) {
        error.setText(text);
        error.setVisible(true);
        error.setManaged(true);
    }

    // ============================================================
    // Админ-режим и публикация в репозиторий
    // ============================================================

    private void openAdminPanel() {
        if (publishBusy || adminBusy) return;
        adminPanelOpen = true;
        adminError = "";
        publishKey = null;
        publishDraft = null;
        publishError = "";
        publishConflictVersion = 0;
        catalogRemoveArmedKey = null;
        newMapForm = false;
        renameKey = null;
        setNotice("", false);
        styleAreaButtons();
        refreshDetail();
    }

    private Button bigPrimaryButton(String text, Runnable run) {
        Button b = UiKit.button(text, colors, UiKit.ButtonKind.PRIMARY, 15, 42);
        b.setMaxWidth(Double.MAX_VALUE);
        if (run != null) b.setOnAction(ev -> run.run());
        return b;
    }

    private Label wrappedLabel(String text, Color c, double size, boolean bold, double width) {
        Label l = UiKit.label(text == null ? "" : text, c, size, bold);
        l.setWrapText(true);
        l.setMaxWidth(width);
        l.setLineSpacing(2);
        return l;
    }

    private Button footerSmallButton(String text, UiKit.ButtonKind kind, Runnable run) {
        Button b = UiKit.smallButton(text, colors, kind, 12.5, 32);
        b.setMaxWidth(Double.MAX_VALUE);
        if (run != null) b.setOnAction(ev -> run.run());
        return b;
    }

    private void buildAdminPanel() {
        detailBox.getChildren().add(detailCaption("ADMIN ACCESS"));
        if (AdminSession.isSignedIn()) {
            Label title = wrappedLabel("Publishing enabled", grid, 20, true, 318);
            Label who = wrappedLabel("Signed in as @" + AdminSession.login() + ". The admin code is kept in memory only.",
                    Color.web(colors.getGrid(), 0.74), 12.5, false, 318);
            Label how = wrappedLabel("Pick a local map, circuit or texture pack and press PUBLISH TO REPOSITORY or PUBLISH UPDATE. "
                            + "Files, preview, .meta.json and index.json are committed to " + ContentService.REPO + " in one commit.",
                    Color.web(colors.getGrid(), 0.68), 12, false, 318);
            detailBox.getChildren().addAll(title, who, how);

            Button signOut = footerSmallButton("SIGN OUT", UiKit.ButtonKind.DANGER, () -> {
                AdminSession.signOut();
                adminPanelOpen = false;
                publishKey = null;
                publishDraft = null;
                setNotice("Admin mode disabled", false);
                ensureSelection();
                refreshAll();
            });
            Button close = footerSmallButton("CLOSE", UiKit.ButtonKind.SECONDARY, () -> {
                adminPanelOpen = false;
                ensureSelection();
                refreshAll();
            });
            detailFooter.getChildren().addAll(signOut, close);
            detailScroll.setVvalue(0);
            return;
        }

        Label title = wrappedLabel("Publish to repository", grid, 20, true, 318);
        Label info = wrappedLabel("Enter the admin code — a GitHub fine-grained token for " + ContentService.REPO
                        + " with permission Contents: Read and write. GitHub checks it on the server; the code is kept in memory only and never saved to disk.",
                Color.web(colors.getGrid(), 0.72), 12.5, false, 318);
        Label steps = wrappedLabel("GitHub → Settings → Developer settings → Fine-grained tokens: Only select repositories → "
                        + ContentService.REPO + "; Permissions → Contents: Read and write; set a short expiry.",
                Color.web(colors.getGrid(), 0.6), 11.5, false, 318);
        detailBox.getChildren().addAll(title, info, steps, detailCaption("ADMIN CODE"));

        PasswordField code = new PasswordField();
        code.setPromptText("Admin code (GitHub token)");
        code.setPrefHeight(36);
        code.setMaxWidth(Double.MAX_VALUE);
        UiKit.styleField(code, colors, false);
        code.focusedProperty().addListener((o, was, now) -> UiKit.styleField(code, colors, now));
        code.textProperty().addListener((o, a, b) -> {
            if (b != null && b.length() > 512) code.setText(a);
        });
        code.setDisable(adminBusy);
        detailBox.getChildren().add(code);

        boolean hasErr = adminError != null && !adminError.isEmpty();
        if (hasErr) {
            Label error = wrappedLabel(adminError, power, 11.5, true, 318);
            detailBox.getChildren().add(error);
        }

        if (adminBusy) {
            Label checking = wrappedLabel("Checking admin code with GitHub...", Color.web(colors.getGrid(), 0.7), 12, true, 318);
            Button wait = bigPrimaryButton("CHECKING...", null);
            wait.setDisable(true);
            detailFooter.getChildren().addAll(checking, wait);
            detailScroll.setVvalue(0);
            return;
        }

        Runnable submit = () -> {
            String raw = code.getText() == null ? "" : code.getText().trim();
            code.clear();
            adminError = "";
            if (raw.isEmpty()) {
                adminError = "Enter the admin code.";
                refreshDetail();
                return;
            }
            if (!AdminSession.isValidTokenFormat(raw)) {
                adminError = "Invalid admin code format.";
                refreshDetail();
                return;
            }
            adminBusy = true;
            refreshDetail();
            AdminSession.signInAsync(raw, (ok, msg) -> {
                adminBusy = false;
                if (adminPanelOpen) {
                    if (ok) {
                        adminPanelOpen = false;
                        setNotice("Admin mode enabled: publishing to " + ContentService.REPO, false);
                        refreshAll();
                    } else {
                        adminError = msg == null ? "Sign in failed." : msg;
                        refreshDetail();
                    }
                } else {
                    refreshChrome();
                }
            });
        };
        Button signIn = bigPrimaryButton("SIGN IN", submit);
        code.setOnAction(ev -> submit.run());
        Button tokenPage = footerSmallButton("CREATE GITHUB TOKEN", UiKit.ButtonKind.SECONDARY,
                () -> openInBrowser("https://github.com/settings/personal-access-tokens/new"));
        Button cancel = footerSmallButton("CANCEL", UiKit.ButtonKind.SECONDARY, () -> {
            adminPanelOpen = false;
            ensureSelection();
            refreshAll();
        });
        detailFooter.getChildren().addAll(signIn, tokenPage, cancel);
        detailScroll.setVvalue(0);
        Platform.runLater(code::requestFocus);
    }

    private void openPublishForm(LibraryEntry e) {
        if (e == null || !e.isLocal()) return;
        if (!AdminSession.isSignedIn()) {
            openAdminPanel();
            return;
        }
        if (busyKey != null || publishBusy || catalogBusyKey != null) return;
        selectedKey = e.key;
        newMapForm = false;
        renameKey = null;
        adminPanelOpen = false;
        adminError = "";
        publishKey = e.key;
        publishError = "";
        publishConflictVersion = 0;
        publishDraft = defaultPublishDraft(e);
        styleAreaButtons();
        for (Map.Entry<String, VBox> en : cardNodes.entrySet()) {
            applyCardStyle(en.getValue(), en.getKey().equals(e.key), false);
        }
        refreshDetail();
    }

    /** Правка только информации (meta/превью) элемента каталога — без изменения контент-файла. */
    private void openInfoForm(LibraryEntry e) {
        if (e == null || e.item == null) return;
        if (!AdminSession.isSignedIn()) {
            openAdminPanel();
            return;
        }
        if (busyKey != null || publishBusy || catalogBusyKey != null) return;
        selectedKey = e.key;
        newMapForm = false;
        renameKey = null;
        adminPanelOpen = false;
        adminError = "";
        publishKey = e.key;
        publishError = "";
        publishConflictVersion = 0;
        publishDraft = defaultInfoDraft(e);
        styleAreaButtons();
        for (Map.Entry<String, VBox> en : cardNodes.entrySet()) {
            applyCardStyle(en.getValue(), en.getKey().equals(e.key), false);
        }
        refreshDetail();
    }

    private PublishDraft defaultInfoDraft(LibraryEntry e) {
        PublishDraft d = new PublishDraft();
        d.key = e.key;
        d.kind = e.kind;
        d.infoOnly = true;
        ContentItem it = e.item;
        d.title = it.title == null || it.title.trim().isEmpty() ? e.displayTitle() : it.title;
        d.description = it.description == null ? "" : it.description;
        d.author = it.author == null ? "" : it.author;
        if (d.author.trim().isEmpty()) d.author = "Community";
        d.tags = String.join(", ", it.tags);
        d.version = String.valueOf(Math.max(1, it.version));
        return d;
    }

    private PublishDraft defaultPublishDraft(LibraryEntry e) {
        PublishDraft d = new PublishDraft();
        d.key = e.key;
        d.kind = e.kind;
        d.infoOnly = false;
        ContentItem it = e.item;
        if (it != null) {
            d.title = it.title == null || it.title.trim().isEmpty() ? e.displayTitle() : it.title;
            // Переименованная локальная схема: если заголовок не был кастомным, по умолчанию берём новое имя.
            if (e.kind == ContentItem.Kind.CIRCUIT && e.circuit != null && e.circuit.name != null && !e.circuit.name.trim().isEmpty()) {
                String newName = e.circuit.name.trim();
                String oldTitle = it.title == null ? "" : it.title.trim();
                String oldName = it.name == null ? "" : it.name.trim();
                if (!newName.equals(oldName) && (oldTitle.isEmpty() || oldTitle.equals(oldName))) d.title = newName;
            }
            d.description = it.description == null ? "" : it.description;
            d.author = it.author == null ? "" : it.author;
            d.tags = String.join(", ", it.tags);
            d.version = String.valueOf(Math.min(9999, it.version + 1));
        } else {
            d.title = e.displayTitle();
            if (e.kind == ContentItem.Kind.CIRCUIT && e.circuit != null && e.circuit.description != null) {
                d.description = e.circuit.description;
            }
            String author = e.author != null && !e.author.trim().isEmpty() ? e.author.trim() : "";
            if (author.isEmpty()) {
                String ca = e.packColors.get("author");
                if (ca != null && !ca.trim().isEmpty() && !"Unknown".equalsIgnoreCase(ca.trim())) author = ca.trim();
            }
            if (author.isEmpty()) author = AdminSession.login().isEmpty() ? "Community" : AdminSession.login();
            d.author = author;
            d.tags = "";
            d.version = "1";
        }
        if (d.author == null || d.author.trim().isEmpty()) {
            d.author = AdminSession.login().isEmpty() ? "Community" : AdminSession.login();
        }
        return d;
    }

    private void buildPublishPanel() {
        LibraryEntry e = index == null ? null : index.findByKey(publishKey);
        if (e == null) {
            publishKey = null;
            publishDraft = null;
            refreshDetail();
            return;
        }
        if (publishDraft == null || !e.key.equals(publishDraft.key)) publishDraft = defaultPublishDraft(e);
        final PublishDraft d = publishDraft;
        boolean info = d.infoOnly && e.item != null;
        boolean update = e.item != null;
        detailBox.getChildren().add(detailCaption(info ? "EDIT INFO" : (update ? "PUBLISH UPDATE" : "PUBLISH TO REPOSITORY")));

        if (publishBusy) {
            Canvas prev = buildBand(e, DETAIL_W, 104);
            Label title = wrappedLabel(e.displayTitle(), grid, 20, true, 318);
            Label note = wrappedLabel(info
                            ? "Saving metadata and index.json as one commit. Do not close the app."
                            : "Uploading files, preview and index.json as one commit. Do not close the app.",
                    Color.web(colors.getGrid(), 0.62), 12, false, 318);
            detailBox.getChildren().addAll(prev, title, note);
            publishStatus = wrappedLabel(publishMessage == null || publishMessage.isEmpty() ? "Working..." : publishMessage,
                    Color.web(colors.getGrid(), 0.78), 12, true, 318);
            publishBar = new ProgressBar(publishProgress);
            publishBar.setPrefWidth(318);
            publishBar.setMaxWidth(318);
            publishBar.setPrefHeight(10);
            publishBar.setStyle("-fx-accent: " + UiKit.toHex(signal) + ";");
            Button wait = bigPrimaryButton(info ? "SAVING..." : "PUBLISHING...", null);
            wait.setDisable(true);
            detailFooter.getChildren().addAll(publishStatus, publishBar, wait);
            detailScroll.setVvalue(0);
            return;
        }

        Canvas prev = buildBand(e, DETAIL_W, 104);
        detailBox.getChildren().add(prev);
        Label title = wrappedLabel(d.title, grid, 20, true, 318);
        detailBox.getChildren().add(title);
        String badgeText;
        Color badgeColor;
        if (info) {
            badgeText = "CATALOG  v" + e.item.version + "  \u00B7  INFO ONLY";
            badgeColor = bridge;
        } else if (update) {
            badgeText = "UPDATE  v" + e.item.version + " \u2192 v" + d.version;
            badgeColor = power;
        } else {
            badgeText = "NEW ITEM";
            badgeColor = peg;
        }
        HBox badges = new HBox(6, pill(e.kindLabel(), accentFor(e.kind)), pill(badgeText, badgeColor));
        badges.setAlignment(Pos.CENTER_LEFT);
        detailBox.getChildren().add(badges);

        VBox fields = new VBox(7);
        fields.getChildren().add(detailCaption("TITLE"));
        TextField titleF = UiKit.field(colors, d.title, 80);
        titleF.setPromptText("Title");
        fields.getChildren().add(titleF);

        HBox authorVer = new HBox(10);
        VBox authorBox = new VBox(7);
        VBox verBox = new VBox(7);
        authorBox.getChildren().add(detailCaption("AUTHOR"));
        TextField authorF = UiKit.field(colors, d.author, 60);
        authorF.setPromptText("Author");
        authorBox.getChildren().add(authorF);
        HBox.setHgrow(authorBox, Priority.ALWAYS);
        authorF.setMaxWidth(Double.MAX_VALUE);
        verBox.getChildren().add(detailCaption("VERSION"));
        TextField verF = UiKit.field(colors, d.version, 5);
        verF.setPrefWidth(74);
        verF.setMinWidth(74);
        verF.setMaxWidth(74);
        verF.setAlignment(Pos.CENTER);
        verBox.getChildren().add(verF);
        authorVer.getChildren().addAll(authorBox, verBox);
        fields.getChildren().add(authorVer);

        fields.getChildren().add(detailCaption("TAGS (COMMA SEPARATED)"));
        TextField tagsF = UiKit.field(colors, d.tags, 200);
        tagsF.setPromptText("cpu, 8-bit, guide");
        fields.getChildren().add(tagsF);

        fields.getChildren().add(detailCaption("DESCRIPTION"));
        TextArea descF = new TextArea(d.description == null ? "" : d.description);
        descF.setWrapText(true);
        descF.setPrefRowCount(2);
        descF.setPrefHeight(62);
        descF.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 12.5px;"
                + "-fx-background-color: " + UiKit.toHex(bg) + ";"
                + "-fx-text-fill: " + UiKit.toHex(grid) + ";"
                + "-fx-control-inner-background: " + UiKit.toHex(bg) + ";"
                + "-fx-highlight-fill: " + UiKit.toHex(signal) + ";"
                + "-fx-highlight-text-fill: " + UiKit.toHex(bg) + ";"
                + "-fx-border-color: " + UiKit.rgba(grid, 0.45) + "; -fx-border-width: 2; -fx-border-radius: 4;"
                + "-fx-background-radius: 4; -fx-focus-color: transparent; -fx-faint-focus-color: transparent;"
                + "-fx-prompt-text-fill: " + UiKit.rgba(grid, 0.42) + ";");
        descF.textProperty().addListener((o, a, b) -> {
            if (b != null && b.length() > 500) descF.setText(a);
        });
        fields.getChildren().add(descF);
        detailBox.getChildren().add(fields);

        Label files = wrappedLabel(info
                        ? ContentPublisher.describeInfoTarget(e) + (e.isLocal() ? " + preview" : "")
                        : ContentPublisher.describeTarget(e),
                Color.web(colors.getGrid(), 0.64), 11.5, false, 318);
        detailBox.getChildren().addAll(detailCaption("REPOSITORY FILES"), files);

        Button cancel = footerSmallButton("CANCEL", UiKit.ButtonKind.SECONDARY, () -> {
            publishKey = null;
            publishDraft = null;
            publishError = "";
            publishConflictVersion = 0;
            refreshAll();
        });

        if (publishConflictVersion > 0) {
            int targetVer = d.infoOnly ? Math.max(parseVersionSafe(d.version), publishConflictVersion) : publishConflictVersion + 1;
            detailFooter.getChildren().add(wrappedLabel(
                    "Catalog already has v" + publishConflictVersion + " (" + (e.item == null ? e.displayTitle() : e.item.displayTitle()) + "). "
                            + (d.infoOnly ? "Save info on top?" : "Publish on top as v" + targetVer + "?"),
                    power, 11.5, true, 318));
            Button overwrite = bigPrimaryButton((d.infoOnly ? "SAVE OVER CATALOG v" : "PUBLISH AS v") + targetVer,
                    () -> submitPublish(e, d, titleF, authorF, tagsF, descF, verF, true));
            detailFooter.getChildren().addAll(overwrite, cancel);
        } else {
            if (publishError != null && !publishError.isEmpty()) {
                detailFooter.getChildren().add(wrappedLabel(publishError, power, 11.5, true, 318));
            }
            Button publish = bigPrimaryButton(info ? "SAVE INFO" : "PUBLISH",
                    () -> submitPublish(e, d, titleF, authorF, tagsF, descF, verF, false));
            detailFooter.getChildren().addAll(publish, cancel);
        }
        detailScroll.setVvalue(0);
        Platform.runLater(titleF::requestFocus);
    }

    private int parseVersionSafe(String s) {
        try {
            int v = Integer.parseInt(s == null ? "" : s.trim());
            return v >= 1 ? v : 1;
        } catch (Exception ex) {
            return 1;
        }
    }

    private void submitPublish(LibraryEntry e, PublishDraft d, TextField titleF, TextField authorF,
                               TextField tagsF, TextArea descF, TextField verF, boolean allowOverwrite) {
        if (publishBusy) return;
        d.title = ContentPublisher.cleanLine(titleF.getText(), 80);
        d.author = ContentPublisher.cleanLine(authorF.getText(), 60);
        d.tags = tagsF.getText() == null ? "" : tagsF.getText().trim();
        d.description = ContentPublisher.cleanLine(descF.getText(), 500);
        d.version = verF.getText() == null ? "" : verF.getText().trim();
        boolean info = d.infoOnly && e.item != null;
        if (d.title.isEmpty()) {
            publishError = "Title is required.";
            publishConflictVersion = 0;
            refreshDetail();
            return;
        }
        if (d.author.isEmpty()) {
            publishError = "Author is required.";
            publishConflictVersion = 0;
            refreshDetail();
            return;
        }
        int version;
        try {
            version = Integer.parseInt(d.version);
        } catch (NumberFormatException ex) {
            version = -1;
        }
        if (version < 1 || version > 9999) {
            publishError = "Version must be a number from 1 to 9999.";
            publishConflictVersion = 0;
            refreshDetail();
            return;
        }
        if (info) {
            if (version < e.item.version) {
                publishError = "Version must be at least v" + e.item.version + ".";
                publishConflictVersion = 0;
                refreshDetail();
                return;
            }
        } else if (e.item != null && version <= e.item.version) {
            publishError = "Version must be greater than the current v" + e.item.version + ".";
            publishConflictVersion = 0;
            refreshDetail();
            return;
        }
        List<String> tags;
        try {
            tags = ContentPublisher.cleanTags(ContentPublisher.splitTags(d.tags));
        } catch (java.io.IOException ex) {
            publishError = ex.getMessage();
            publishConflictVersion = 0;
            refreshDetail();
            return;
        }
        if (tags.size() > 8) {
            publishError = "Too many tags (max 8).";
            publishConflictVersion = 0;
            refreshDetail();
            return;
        }
        byte[] png;
        if (info) {
            png = e.isLocal() ? LibraryPreviewRenderer.renderPng(e) : null;
            if (e.isLocal() && png == null) {
                publishError = "Could not render preview for this item.";
                publishConflictVersion = 0;
                refreshDetail();
                return;
            }
        } else {
            png = LibraryPreviewRenderer.renderPng(e);
            if (png == null) {
                publishError = "Could not render preview for this item.";
                publishConflictVersion = 0;
                refreshDetail();
                return;
            }
        }
        ContentPublisher.Meta meta = new ContentPublisher.Meta();
        meta.title = d.title;
        meta.description = d.description;
        meta.author = d.author;
        meta.tags = tags;
        meta.version = version;

        publishError = "";
        publishConflictVersion = 0;
        publishBusy = true;
        publishProgress = 0;
        publishMessage = info ? "Preparing info..." : "Preparing...";
        publishWasInfoOnly = info;
        publishFromLocal = e.item == null && e.localFile != null && !e.localFile.isEmpty();
        publishLocalFile = publishFromLocal ? e.localFile : "";
        refreshDetail();
        final LibraryEntry entry = e;
        final byte[] previewBytes = png;
        final boolean infoOnly = info;
        Thread t = new Thread(() -> {
            try {
                ContentPublisher.ProgressListener pl = (f, m) -> Platform.runLater(() -> {
                    if (!publishBusy) return;
                    publishProgress = f;
                    publishMessage = m == null ? "" : m;
                    if (publishBar != null) publishBar.setProgress(f);
                    if (publishStatus != null) publishStatus.setText(publishMessage);
                });
                ContentPublisher.Result res = infoOnly
                        ? ContentPublisher.publishInfo(entry.item, meta, previewBytes, allowOverwrite, pl)
                        : ContentPublisher.publish(entry.kind, entry, meta, previewBytes, allowOverwrite, pl);
                Platform.runLater(() -> onPublishSuccess(res));
            } catch (Throwable ex) {
                Platform.runLater(() -> {
                    publishBusy = false;
                    publishProgress = 0;
                    if (ex instanceof ContentPublisher.CatalogMovedException) {
                        ContentPublisher.CatalogMovedException cm = (ContentPublisher.CatalogMovedException) ex;
                        publishConflictVersion = cm.currentVersion;
                        publishError = "";
                    } else {
                        String msg = ex.getMessage();
                        if (msg == null || msg.trim().isEmpty()) msg = ex.getClass().getSimpleName();
                        publishError = msg;
                        publishConflictVersion = 0;
                    }
                    if (publishKey == null && index != null && index.findByKey(entry.key) != null) {
                        publishKey = entry.key;
                        selectedKey = entry.key;
                    }
                    if (mode == Mode.LIBRARY) refreshAll();
                });
            }
        }, "logica-content-publish");
        t.setDaemon(true);
        t.start();
    }

    private void onPublishSuccess(ContentPublisher.Result res) {
        boolean wasInfo = publishWasInfoOnly;
        publishBusy = false;
        publishProgress = 1;
        publishKey = null;
        publishDraft = null;
        publishError = "";
        publishConflictVersion = 0;
        service.applyCatalogText(res.indexJson);
        try {
            LibraryIndex fresh = LibraryIndex.load();
            LibraryEntry ne = fresh.findByKey(res.itemKey);
            if (ne != null && ne.item != null) {
                String lf = "";
                if (publishFromLocal && !publishLocalFile.isEmpty()
                        && Files.exists(ContentState.pathFor(ne.item.kind, publishLocalFile))) {
                    // Публикация локального файла: он становится подписанной копией каталога.
                    lf = publishLocalFile;
                } else if (ne.localPath != null) {
                    lf = ne.localFile;
                }
                if (!lf.isEmpty()) state.markInstalled(ne.item, lf);
            }
        } catch (Exception ignored) {
        }
        publishFromLocal = false;
        publishLocalFile = "";
        if (mode == Mode.LIBRARY) {
            // Опубликованный элемент живёт в Online-каталоге — показываем его там и прокручиваем к карточке.
            pendingScrollKey = null;
            area = Area.ONLINE;
            kindFilter = KindFilter.ALL;
            originFilter = OriginFilter.ALL;
            updatesOnly = false;
            pendingScrollKey = res.itemKey;
            reloadIndex(res.itemKey);
            if (!res.itemKey.equals(selectedKey) || !isVisibleKey(res.itemKey)) {
                pendingScrollKey = null;
                selectKeyByKey(res.itemKey);
                pendingScrollKey = res.itemKey;
                refreshAll();
            } else {
                refreshChrome();
            }
        }
        setNotice((wasInfo ? "Saved info for \"" : "Published \"") + res.title + "\" in repository (v" + res.version + ")", false);
    }

    // ============================================================
    // Удаление элемента из каталога (админ)
    // ============================================================

    private void confirmOrRunUnpublish(LibraryEntry e) {
        if (e == null || e.item == null) return;
        if (!e.key.equals(catalogRemoveArmedKey)) {
            catalogRemoveArmedKey = e.key;
            deleteArmedKey = null;
            resetArmedKey = null;
            unsubscribeArmedKey = null;
            refreshDetail();
            return;
        }
        catalogRemoveArmedKey = null;
        startUnpublish(e);
    }

    private void startUnpublish(LibraryEntry e) {
        if (e == null || e.item == null) return;
        if (catalogBusyKey != null || busyKey != null || publishBusy) return;
        final ContentItem item = e.item;
        catalogBusyKey = e.key;
        catalogProgress = 0;
        catalogMessage = "Removing from catalog...";
        setNotice("", false);
        selectedKey = e.key;
        newMapForm = false;
        renameKey = null;
        closeTransientPanels();
        for (Map.Entry<String, VBox> en : cardNodes.entrySet()) {
            applyCardStyle(en.getValue(), en.getKey().equals(e.key), false);
        }
        refreshAll();
        Thread t = new Thread(() -> {
            try {
                ContentPublisher.Result res = ContentPublisher.unpublish(item.kind, item.id, (f, m) -> Platform.runLater(() -> {
                    if (!e.key.equals(catalogBusyKey)) return;
                    catalogProgress = f;
                    catalogMessage = m == null ? "" : m;
                    if (publishKey == null) {
                        if (detailBar != null) detailBar.setProgress(f);
                        if (detailStatus != null) detailStatus.setText(catalogMessage);
                    }
                }));
                Platform.runLater(() -> onUnpublishSuccess(e, res));
            } catch (Throwable ex) {
                Platform.runLater(() -> {
                    catalogBusyKey = null;
                    catalogProgress = 0;
                    String msg = ex.getMessage();
                    if (msg == null || msg.trim().isEmpty()) msg = ex.getClass().getSimpleName();
                    setNotice("Could not remove from catalog: " + msg, true);
                    reloadIndex(e.key);
                    refreshChrome();
                });
            }
        }, "logica-content-remove");
        t.setDaemon(true);
        t.start();
    }

    private void onUnpublishSuccess(LibraryEntry e, ContentPublisher.Result res) {
        catalogBusyKey = null;
        catalogProgress = 1;
        service.applyCatalogText(res.indexJson);
        try {
            if (e.item != null) state.unregister(e.item.kind, e.item.id);
        } catch (Exception ignored) {
        }
        String prefer = e.localFile != null && !e.localFile.isEmpty()
                ? LibraryIndex.localKey(e.kind, e.localFile) : null;
        if (mode == Mode.LIBRARY) {
            pendingScrollKey = null;
            if (prefer != null) {
                // После удаления из каталога файл остаётся в My library как независимый локальный.
                area = Area.LIBRARY;
                kindFilter = KindFilter.ALL;
                originFilter = OriginFilter.ALL;
                updatesOnly = false;
                pendingScrollKey = prefer;
            }
            reloadIndex(prefer);
            if (prefer != null && !prefer.equals(selectedKey)) {
                pendingScrollKey = null;
                selectKeyByKey(prefer);
                pendingScrollKey = prefer;
                refreshAll();
            } else if (prefer != null) {
                refreshChrome();
            }
        }
        setNotice("Removed \"" + res.title + "\" from catalog", false);
    }

    private void schedulePendingScroll() {
        if (pendingScrollKey == null) return;
        Platform.runLater(() -> {
            if (pendingScrollKey == null || cardsScroll == null || cardsHost == null) return;
            VBox node = cardNodes.get(pendingScrollKey);
            if (node == null || node.getScene() == null) return;
            cardsHost.applyCss();
            cardsHost.layout();
            double contentH = cardsHost.getHeight();
            double viewH = cardsScroll.getViewportBounds().getHeight();
            double max = contentH - viewH;
            if (max <= 0) {
                cardsScroll.setVvalue(0);
                pendingScrollKey = null;
                return;
            }
            double y = node.getBoundsInParent().getMinY();
            double target = Math.max(0, Math.min(1, (y - 14) / max));
            cardsScroll.setVvalue(target);
            pendingScrollKey = null;
        });
    }

    public boolean isAdminPanelOpen() {
        return adminPanelOpen;
    }

    public boolean isPublishBusy() {
        return publishBusy;
    }

    public String getPublishKey() {
        return publishKey;
    }

    public String getPublishError() {
        return publishError == null ? "" : publishError;
    }

    public String getAdminError() {
        return adminError == null ? "" : adminError;
    }

    public void openAdminPanelFromHub() {
        if (mode == Mode.LIBRARY) openAdminPanel();
    }

    private void startRename(LibraryEntry e) {
        if (e == null || !e.isLocal() || busyKey != null || publishBusy) return;
        selectedKey = e.key;
        newMapForm = false;
        closeTransientPanels();
        renameKey = e.key;
        styleAreaButtons();
        for (Map.Entry<String, VBox> en : cardNodes.entrySet()) {
            applyCardStyle(en.getValue(), en.getKey().equals(selectedKey), false);
        }
        refreshDetail();
    }

    private String fileInfoText(LibraryEntry e) {
        if (e.builtIn) {
            String s = "Built-in theme \u2014 stored in the app, no files in data/texturepacks";
            if (e.isActiveTexturepack(config.getCurrentTexturepack())) s += "  \u00B7  active";
            return s;
        }
        String size = sizeText(e.size);
        if (e.isLocal()) {
            String dir = e.kind == ContentItem.Kind.MAP ? "maps/"
                    : e.kind == ContentItem.Kind.CIRCUIT ? "circuits/"
                    : e.kind == ContentItem.Kind.SCRIPT ? "scripts/" : "texturepacks/";
            StringBuilder s = new StringBuilder();
            s.append("data/").append(dir).append(e.localFile).append("  \u00B7  ").append(size);
            if (e.localModified || e.status == LibraryEntry.Status.INSTALLED_MODIFIED) s.append("  \u00B7  modified locally");
            if (e.kind == ContentItem.Kind.TEXTUREPACK
                    && e.isActiveTexturepack(config.getCurrentTexturepack())) {
                s.append("  \u00B7  active");
            }
            return s.toString();
        }
        return "Download: " + size + "  \u00B7  SHA-256 verified";
    }

    // ============================================================
    // Статистика / спрайты / палитра
    // ============================================================

    private final class GridPaneStats extends FlowPane {
        private final double w;

        GridPaneStats(int cols, double w) {
            super(7, 7);
            this.w = w;
            setPrefWrapLength(cols * (int) w + (cols - 1) * 7);
            setMaxWidth(cols * w + (cols - 1) * 7);
        }

        void add(String caption, String value) {
            addTile(caption, value, w);
        }

        void addWide(String caption, String value) {
            addTile(caption, value, 2 * w + 7);
        }

        private void addTile(String caption, String value, double width) {
            VBox tile = new VBox(2);
            tile.setPrefWidth(width);
            tile.setMinWidth(width);
            tile.setMaxWidth(width);
            tile.setPadding(new Insets(8, 10, 8, 10));
            tile.setStyle("-fx-background-color: " + UiKit.toHex(soft(grid, 0.93)) + ";"
                    + "-fx-background-radius: 7;");
            Label v = UiKit.label(value == null ? "-" : value, grid, 15, true);
            Label c = UiKit.label(caption, Color.web(colors.getGrid(), 0.68), 10.5, true);
            tile.getChildren().addAll(v, c);
            getChildren().add(tile);
        }

        void addNode(Node n) {
            StackPane holder = new StackPane(n);
            holder.setAlignment(Pos.CENTER_LEFT);
            holder.setPrefWidth(w);
            holder.setMinWidth(w);
            holder.setMaxWidth(w);
            holder.setPadding(new Insets(4, 6, 4, 6));
            holder.setStyle("-fx-background-color: " + UiKit.toHex(soft(grid, 0.93)) + ";"
                    + "-fx-background-radius: 6;");
            getChildren().add(holder);
        }
    }

    private Node buildStats(LibraryEntry e) {
        GridPaneStats g = new GridPaneStats(2, 152);
        if (e.kind == ContentItem.Kind.MAP) {
            if (e.mapStats != null) {
                MapManager.MapStats s = e.mapStats;
                g.add("Logic gates", String.valueOf(s.logicGates));
                g.add("Transistors", "\u2248 " + s.approxTransistors);
                g.add("Arrows", String.valueOf(s.arrows));
                g.add("Pegs", String.valueOf(s.pegs));
                if (e.item != null) g.add("Layers", String.valueOf(e.item.layers));
                g.add("Text blocks", String.valueOf(s.texts));
                g.add("Total blocks", String.valueOf(s.totalBlocks));
                g.addWide("Modified", s.lastModifiedPretty);
            } else if (e.item != null) {
                ContentItem it = e.item;
                g.add("Logic gates", String.valueOf(it.logicGates));
                g.add("Transistors", "\u2248 " + it.approxTransistors);
                g.add("Arrows", String.valueOf(it.arrows));
                g.add("Pegs", String.valueOf(it.pegs));
                g.add("Layers", String.valueOf(it.layers));
                g.add("Map size", it.width + "\u00D7" + it.height);
                g.add("Text blocks", String.valueOf(it.texts));
                g.add("Total blocks", String.valueOf(it.totalBlocks));
            }
        } else if (e.kind == ContentItem.Kind.CIRCUIT) {
            if (e.circuit != null) {
                CircuitDefinition d = e.circuit;
                int in = d.countKind(com.app.circuit.Port.Kind.IN);
                int out = d.countKind(com.app.circuit.Port.Kind.OUT);
                g.add("Ports", String.valueOf(d.ports == null ? 0 : d.ports.size()));
                g.add("Inputs / Outputs", in + " IN / " + out + " OUT");
                g.add("Snapshot", d.getBlockWidth() + "\u00D7" + d.getBlockHeight());
                g.add("Layers", String.valueOf(d.getLayerCount()));
                if (d.label != null && !d.label.isEmpty()) g.add("Label", d.label);
                g.add("File size", sizeText(e.size));
            } else if (e.item != null) {
                ContentItem it = e.item;
                g.add("Ports", String.valueOf(it.ports));
                g.add("Inputs / Outputs", it.inputs + " IN / " + it.outputs + " OUT");
                g.add("Snapshot", (it.width + 2) + "\u00D7" + (it.height + 2));
                g.add("Layers", String.valueOf(it.layers));
                if (it.label != null && !it.label.isEmpty()) g.add("Label", it.label);
                g.add("File size", sizeText(e.size));
            }
        } else if (e.kind == ContentItem.Kind.SCRIPT) {
            g.add("Lines", String.valueOf(scriptLines(e)));
            g.add("File size", sizeText(e.size));
            if (e.item != null) g.add("Version", "v" + e.item.version);
        }
        return g;
    }

    private FlowPane buildSpritesGrid(LibraryEntry e) {
        List<String> sprites = LibraryIndex.orderedSprites(e.packSprites);
        if (sprites.isEmpty()) {
            sprites = new ArrayList<>(java.util.Arrays.asList(ContentInstaller.REQUIRED_SPRITES));
        }
        FlowPane fp = new FlowPane(4, 6);
        fp.setPrefWrapLength(316);
        fp.setMaxWidth(318);
        for (String sprite : sprites) {
            final String spr = sprite;
            final Canvas tile = new Canvas(40, 40);
            drawSpritePlaceholder(tile, e, spr);
            Path dir = e.localPath;
            boolean localSprite = dir != null && Files.isDirectory(dir) && Files.isRegularFile(dir.resolve(spr + ".png"));
            if (localSprite) {
                Path file = dir.resolve(spr + ".png");
                ContentPreviewLoader.requestSpriteFile(file, e.key + "|" + spr, img -> drawSpriteTile(tile, img, e, spr));
            } else if (e.builtIn) {
                int[] builtIn = DefaultTheme.sprite(spr);
                if (builtIn != null) drawSpritePixels(tile, builtIn, DefaultTheme.SIZE, DefaultTheme.SIZE, e, spr);
            } else if (e.item != null) {
                Image cached = ContentPreviewLoader.getSprite(e.item, spr);
                if (cached != null) {
                    drawSpriteTile(tile, cached, e, spr);
                } else {
                    ContentPreviewLoader.requestSprite(e.item, spr, img -> drawSpriteTile(tile, img, e, spr));
                }
            }
            Label name = UiKit.label(spr.toUpperCase(Locale.ROOT), Color.web(colors.getGrid(), 0.64), 9.5, true);
            VBox cell = new VBox(3, tile, name);
            cell.setAlignment(Pos.CENTER);
            cell.setPrefWidth(60);
            cell.setMinWidth(60);
            fp.getChildren().add(cell);
        }
        return fp;
    }

    private void drawSpritePlaceholder(Canvas c, LibraryEntry e, String sprite) {
        GraphicsContext gc = c.getGraphicsContext2D();
        double size = c.getWidth();
        gc.clearRect(0, 0, size, size);
        Color pbg = parseColor(e.packColors.get("background"), bg);
        Color pgrid = parseColor(e.packColors.get("grid"), grid);
        Color tint = parseColor(e.packColors.get(sprite), grid);
        gc.setFill(pbg);
        gc.fillRect(0, 0, size, size);
        gc.setStroke(Color.color(pgrid.getRed(), pgrid.getGreen(), pgrid.getBlue(), 0.45));
        gc.setLineWidth(1.2);
        gc.strokeRect(0.6, 0.6, size - 1.2, size - 1.2);
        gc.setFill(Color.color(tint.getRed(), tint.getGreen(), tint.getBlue(), 0.65));
        gc.fillRect(size * 0.32, size * 0.32, size * 0.36, size * 0.36);
    }

    private void drawSpriteTile(Canvas c, Image img, LibraryEntry e, String sprite) {
        if (img == null) return;
        PixelReader pr = img.getPixelReader();
        int iw = (int) img.getWidth(), ih = (int) img.getHeight();
        if (pr == null || iw <= 0 || ih <= 0) return;
        int[] px = new int[iw * ih];
        for (int y = 0; y < ih; y++) {
            for (int x = 0; x < iw; x++) px[y * iw + x] = pr.getArgb(x, y);
        }
        drawSpritePixels(c, px, iw, ih, e, sprite);
    }

    private void drawSpritePixels(Canvas c, int[] px, int iw, int ih, LibraryEntry e, String sprite) {
        GraphicsContext gc = c.getGraphicsContext2D();
        double size = c.getWidth();
        gc.clearRect(0, 0, size, size);
        Color pbg = parseColor(e.packColors.get("background"), bg);
        Color pgrid = parseColor(e.packColors.get("grid"), grid);
        Color tint = parseColor(e.packColors.get(sprite), grid);
        gc.setFill(pbg);
        gc.fillRect(0, 0, size, size);
        if (px != null && iw > 0 && ih > 0) {
            double inset = 4, avail = size - inset * 2;
            for (int y = 0; y < ih; y++) {
                for (int x = 0; x < iw; x++) {
                    int argb = px[y * iw + x];
                    int a = (argb >>> 24) & 255;
                    if (a < 16) continue;
                    int r = (argb >> 16) & 255, g = (argb >> 8) & 255, b = argb & 255;
                    if (r > 248 && g > 248 && b > 248) continue;
                    Color col;
                    if (r < 40 && g < 40 && b < 40) col = tint;
                    else col = Color.rgb(r, g, b, a / 255.0);
                    int dx0 = (int) Math.round(inset + x * avail / iw);
                    int dx1 = (int) Math.round(inset + (x + 1) * avail / iw);
                    int dy0 = (int) Math.round(inset + y * avail / ih);
                    int dy1 = (int) Math.round(inset + (y + 1) * avail / ih);
                    if (dx1 <= dx0) dx1 = dx0 + 1;
                    if (dy1 <= dy0) dy1 = dy0 + 1;
                    gc.setFill(col);
                    gc.fillRect(dx0, dy0, dx1 - dx0, dy1 - dy0);
                }
            }
        }
        gc.setStroke(Color.color(pgrid.getRed(), pgrid.getGreen(), pgrid.getBlue(), 0.45));
        gc.setLineWidth(1.2);
        gc.strokeRect(0.6, 0.6, size - 1.2, size - 1.2);
    }

    private FlowPane buildPaletteGrid(LibraryEntry e) {
        FlowPane g = new FlowPane(7, 7);
        g.setPrefWrapLength(318);
        g.setMaxWidth(318);
        List<String> keys = new ArrayList<>();
        for (String k : PALETTE_ORDER) if (e.packColors.containsKey(k)) keys.add(k);
        for (String k : e.packColors.keySet()) if (!keys.contains(k) && !"author".equals(k)) keys.add(k);
        for (String k : keys) {
            String hex = e.packColors.get(k);
            Color c = parseColorOrNull(hex);
            if (c == null) continue;
            VBox tile = new VBox(4);
            tile.setPrefWidth(152);
            tile.setMinWidth(152);
            tile.setMaxWidth(152);
            tile.setPadding(new Insets(6, 8, 6, 8));
            tile.setStyle("-fx-background-color: " + UiKit.toHex(soft(grid, 0.93)) + "; -fx-background-radius: 6;");
            HBox chip = new HBox(6);
            chip.setAlignment(Pos.CENTER_LEFT);
            Region sw = new Region();
            sw.setPrefSize(18, 18);
            sw.setMinSize(18, 18);
            sw.setStyle("-fx-background-color: " + UiKit.toHex(c) + "; -fx-background-radius: 4;"
                    + "-fx-border-color: " + UiKit.rgba(grid, 0.35) + "; -fx-border-radius: 4; -fx-border-width: 1;");
            Label l = UiKit.label(hex.toUpperCase(Locale.ROOT), Color.web(colors.getGrid(), 0.78), 10.5, true);
            chip.getChildren().addAll(sw, l);
            Label cap = UiKit.label(k, Color.web(colors.getGrid(), 0.68), 10, true);
            tile.getChildren().addAll(chip, cap);
            g.getChildren().add(tile);
        }
        return g;
    }

    // ============================================================
    // Действия библиотеки
    // ============================================================

    private void playMap(LibraryEntry e) {
        if (e == null || e.kind != ContentItem.Kind.MAP || !e.isLocal() || publishBusy) return;
        playMapStem(e.localStem());
    }

    private void playMapStem(String stem) {
        if (stem == null || stem.isEmpty()) return;
        nextState = new MainState(stem);
    }

    /**
     * Открывает редактор текстурпака. Для встроенного Classic сначала создаёт
     * редактируемую локальную копию в data/texturepacks, чтобы оригинал в коде не менялся.
     */
    private void editTexturePack(LibraryEntry e) {
        if (e == null || e.kind != ContentItem.Kind.TEXTUREPACK || !e.isLocal()
                || busyKey != null || publishBusy) return;
        if (e.builtIn) {
            try {
                String name = TexturePackIO.createCopyFromBuiltIn(ContentState.packsDir());
                String localKey = LibraryIndex.localKey(ContentItem.Kind.TEXTUREPACK, name);
                pendingScrollKey = localKey;
                reloadIndex(localKey);
                LibraryEntry copy = index == null ? null : index.findByKey(localKey);
                if (copy == null) {
                    setNotice("Could not create editable copy of \"" + e.displayTitle() + "\"", true);
                    refreshChrome();
                    return;
                }
                setNotice("Created editable local copy \"" + name + "\"", false);
                openTexturePackEditor(copy);
            } catch (Exception ex) {
                setNotice("Could not create editable copy: " + ex.getMessage(), true);
                refreshChrome();
            }
            return;
        }
        openTexturePackEditor(e);
    }

    private void openTexturePackEditor(LibraryEntry e) {
        if (e == null || e.kind != ContentItem.Kind.TEXTUREPACK || !e.isLocal() || e.builtIn
                || busyKey != null || publishBusy) return;
        if (e.localPath == null || !Files.isDirectory(e.localPath)) {
            setNotice("Texture pack folder not found.", true);
            refreshChrome();
            return;
        }
        Window w = window();
        Stage owner = w instanceof Stage ? (Stage) w : null;
        String packName = e.localFile;
        String key = e.key;
        boolean saved = TexturePackEditorDialog.show(owner, packName, e.localPath);
        if (!saved) {
            refreshChrome();
            return;
        }
        boolean active = packName.equalsIgnoreCase(config.getCurrentTexturepack());
        if (active) {
            try {
                // Перечитываем и colors.json, и PNG-спрайты активного пака (reloadSprites() один
                // только спрайты перезагружает, а палитра осталась бы старой).
                SpriteManager.getInstance().changeTexturepack(packName);
                config.save();
                StyleManager.generateCSS();
                Scene sc = root.getScene();
                if (sc != null) StyleManager.refresh(sc);
                initColors();
            } catch (Exception ex) {
                setNotice("Saved, but could not refresh the active theme: " + ex.getMessage(), true);
            }
        }
        reloadIndex(key);
        if (active) {
            savedScrollV = cardsScroll == null ? 0 : cardsScroll.getVvalue();
            buildRoot();
            restoreScrollSoon();
        }
        setNotice("Saved texture pack \"" + packName + "\"" + (active ? " and refreshed the active theme" : ""), false);
    }

    private void openScriptEditor(LibraryEntry e) {
        if (e == null || e.kind != ContentItem.Kind.SCRIPT || !e.isLocal() || busyKey != null || publishBusy) return;
        Window w = window();
        Stage owner = w instanceof Stage ? (Stage) w : null;
        String scriptName = e.localStem();
        String title = e.displayTitle();
        ScriptsDialog.show(owner, (code, delaySeconds) ->
                setNotice("Scripts run inside a map — open a map and press F2 to run \"" + title + "\"", false), scriptName);
        if (mode == Mode.LIBRARY) reloadIndex(e.key);
    }

    private void openCircuitEditor(LibraryEntry e) {
        if (e == null || e.kind != ContentItem.Kind.CIRCUIT || busyKey != null || publishBusy) return;
        String id = null;
        if (e.circuit != null) {
            id = e.circuit.id;
        } else if (e.localFile != null) {
            CircuitDefinition d = CircuitLibrary.findById(LibraryIndex.stemOf(e.localFile));
            if (d != null) id = d.id;
        }
        openCircuitEditor(id);
    }

    /** Открывает встроенный редактор схем (режим хаба). id может быть null. */
    public void openCircuitEditor(String circuitId) {
        if (mode == Mode.EDITOR) return;
        if (mode == Mode.SETTINGS) {
            config.save();
            AudioManager.getInstance().refreshVolumes();
        } else if (mode == Mode.LIBRARY) {
            rememberScroll();
        }
        mode = Mode.EDITOR;
        embeddedEditor = CircuitLibraryDialog.createEmbedded(null, this::closeCircuitEditor);
        if (circuitId != null && !circuitId.isEmpty()) embeddedEditor.selectCircuit(circuitId);
        buildRoot();
        rememberEditorSelection(circuitId);
    }

    private void rememberEditorSelection(String circuitId) {
        if (circuitId != null && !circuitId.isEmpty()) {
            lastEditorCircuitId = circuitId;
        }
    }

    private String lastEditorCircuitId = null;

    private void buildEditorModeRoot() {
        root.setLeft(null);
        root.setBottom(null);
        editorViewport = new Pane();
        editorViewport.setStyle(bgStyle());
        if (embeddedEditor != null && embeddedEditor.getRoot() != null) {
            Parent er = embeddedEditor.getRoot();
            if (er instanceof Region) {
                Region r = (Region) er;
                r.setPrefSize(EDITOR_W, EDITOR_H);
                r.setMinSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
                r.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            }
            Group holder = new Group(er);
            holder.setManaged(false);
            editorViewport.getChildren().add(holder);
            Runnable layout = () -> layoutEditor(holder);
            editorViewport.widthProperty().addListener((o, a, b) -> layout.run());
            editorViewport.heightProperty().addListener((o, a, b) -> layout.run());
        }
        root.setCenter(editorViewport);
        root.setStyle(bgStyle());
    }

    private void layoutEditor(Group holder) {
        double w = editorViewport.getWidth();
        double h = editorViewport.getHeight();
        if (w <= 0 || h <= 0) {
            w = EDITOR_W;
            h = EDITOR_H;
        }
        double pad = 10;
        double scale = Math.min((w - pad * 2) / EDITOR_W, (h - pad * 2) / EDITOR_H);
        if (scale <= 0) scale = 0.1;
        if (scale > 1.15) scale = 1.15;
        holder.setScaleX(scale);
        holder.setScaleY(scale);
        // Масштаб Group применяется вокруг центра, поэтому layoutX/Y задаём без учёта scale:
        // визуальный левый край = layoutX + W*(1-scale)/2 = (w - W*scale)/2.
        holder.setLayoutX((w - EDITOR_W) / 2.0);
        holder.setLayoutY((h - EDITOR_H) / 2.0);
    }

    /** Закрывает встроенный редактор и возвращается в библиотеку с обновлением индекса. */
    private void closeCircuitEditor() {
        if (mode != Mode.EDITOR) return;
        String keepCircuitId = lastEditorCircuitId;
        if (embeddedEditor != null) {
            try {
                CircuitDefinition sel = embeddedEditor.selectedCircuit();
                if (sel != null && sel.id != null) keepCircuitId = sel.id;
            } catch (Exception ignored) {
            }
        }
        embeddedEditor = null;
        editorViewport = null;
        mode = Mode.LIBRARY;
        index = LibraryIndex.load();
        String prefer = null;
        if (keepCircuitId != null) {
            for (LibraryEntry e : index.entries) {
                if (e.kind == ContentItem.Kind.CIRCUIT && e.circuit != null && keepCircuitId.equals(e.circuit.id)) {
                    prefer = e.key;
                    break;
                }
            }
        }
        selectedKey = prefer != null ? prefer : null;
        ensureSelection();
        pendingScrollKey = prefer != null ? selectedKey : null;
        buildRoot();
        if (pendingScrollKey == null) restoreScrollSoon();
    }

    private void applyTexturePack(LibraryEntry e) {
        if (e == null || e.kind != ContentItem.Kind.TEXTUREPACK || !e.isLocal()) return;
        if (busyKey != null || publishBusy) return;
        String local = e.localFile;
        try {
            SpriteManager.getInstance().changeTexturepack(local);
            config.save();
            StyleManager.generateCSS();
            Scene sc = root.getScene();
            if (sc != null) StyleManager.refresh(sc);
            setNotice("Applied texture pack \"" + e.displayTitle() + "\"", false);
            savedScrollV = cardsScroll == null ? 0 : cardsScroll.getVvalue();
            initColors();
            buildRoot();
            restoreScrollSoon();
        } catch (Exception ex) {
            setNotice("Could not apply texture pack: " + ex.getMessage(), true);
            refreshChrome();
        }
    }

    private void duplicateCircuit(LibraryEntry e) {
        if (e == null || e.kind != ContentItem.Kind.CIRCUIT || busyKey != null) return;
        CircuitDefinition src = e.circuit;
        if (src == null) {
            setNotice("Circuit could not be loaded.", true);
            refreshChrome();
            return;
        }
        CircuitDefinition copy = src.copy();
        copy.id = CircuitLibrary.newId();
        copy.name = uniqueCircuitCopyName(src.name == null || src.name.trim().isEmpty() ? "Circuit" : src.name);
        if (CircuitLibrary.save(copy)) {
            Path f = CircuitLibrary.fileOf(copy.id);
            String nf = f == null ? "" : f.getFileName().toString();
            setNotice("Duplicated as \"" + copy.name + "\"", false);
            reloadIndex(nf.isEmpty() ? null : LibraryIndex.localKey(ContentItem.Kind.CIRCUIT, nf));
        } else {
            setNotice("Failed to save the copy.", true);
            refreshChrome();
        }
    }

    private String uniqueCircuitCopyName(String base) {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (CircuitDefinition d : CircuitLibrary.loadAll()) {
            if (d.name != null) names.add(d.name.toLowerCase(Locale.ROOT));
        }
        String candidate = base + " (copy)";
        int n = 2;
        while (names.contains(candidate.toLowerCase(Locale.ROOT))) {
            candidate = base + " (copy " + n + ")";
            n++;
        }
        return candidate;
    }

    private void deleteEntry(LibraryEntry e) {
        if (e == null || !e.isLocal() || e.builtIn || e.item != null || busyKey != null || catalogBusyKey != null) return;
        removeLocalEntry(e, false);
    }

    private void removeLocalEntry(LibraryEntry e, boolean unsubscribe) {
        if (e == null || !e.isLocal() || e.builtIn || busyKey != null || catalogBusyKey != null) return;
        boolean ok;
        if (e.kind == ContentItem.Kind.MAP) {
            ok = MapManager.deleteMap(e.localStem());
        } else if (e.kind == ContentItem.Kind.CIRCUIT) {
            ok = e.circuit != null ? CircuitLibrary.delete(e.circuit.id)
                    : CircuitLibrary.delete(LibraryIndex.stemOf(e.localFile));
        } else if (e.kind == ContentItem.Kind.SCRIPT) {
            try {
                ok = e.localPath != null && Files.deleteIfExists(e.localPath);
            } catch (Exception ex) {
                ok = false;
            }
        } else {
            ok = false;
        }
        if (!ok) {
            setNotice("Failed to delete \"" + e.displayTitle() + "\"", true);
            refreshChrome();
            return;
        }
        boolean linked = e.item != null;
        String keep = linked && area == Area.ONLINE ? e.item.key() : null;
        state.unregisterByLocalFile(e.kind, e.localFile);
        if (e.key.equals(selectedKey)) selectedKey = null;
        if (unsubscribe) {
            setNotice("Unsubscribed from \"" + e.displayTitle() + "\" \u2014 local copy removed; item stays online", false);
        } else {
            setNotice(linked ? "Deleted local copy \"" + e.displayTitle() + "\" \u2014 item stays online"
                    : "Deleted \"" + e.displayTitle() + "\"", false);
        }
        if (linked && keep != null && mode == Mode.LIBRARY) {
            pendingScrollKey = null;
            reloadIndex(keep);
        } else {
            reloadIndex(null);
        }
        if (selectedKey == null) {
            fixSelectionAfterDelete();
        }
    }

    private void fixSelectionAfterDelete() {
        ensureSelection();
        for (Map.Entry<String, VBox> en : cardNodes.entrySet()) {
            applyCardStyle(en.getValue(), en.getKey().equals(selectedKey), false);
        }
        refreshDetail();
    }

    // ============================================================
    // Установка / обновление / сброс
    // ============================================================

    /** Скачать локальную копию без привязки к каталогу (не подписка). */
    private void requestDownloadLocal(LibraryEntry e) {
        if (e == null || e.item == null) return;
        ContentItem item = e.item;
        if (busyKey != null) {
            setNotice("Please wait for the current download to finish.", false);
            refreshChrome();
            return;
        }
        ContentState.Conflict cf = state.checkConflict(item);
        if (cf.alreadyInstalled && !cf.conflict) {
            setNotice("\"" + item.displayTitle() + "\" is already saved locally", false);
            refreshChrome();
            return;
        }
        ContentInstaller.ConflictPolicy policy = ContentInstaller.ConflictPolicy.REPLACE;
        if (cf.conflict) {
            ConflictChoice choice = askConflict(item, cf);
            if (choice == ConflictChoice.CANCEL) return;
            policy = choice == ConflictChoice.KEEP_BOTH
                    ? ContentInstaller.ConflictPolicy.KEEP_BOTH : ContentInstaller.ConflictPolicy.REPLACE;
        }
        startContentTask(item, policy, false, false);
    }

    /** Скачать и подписаться (или обновить подписанную копию). */
    private void requestDownload(LibraryEntry e) {
        if (e == null || e.item == null) return;
        ContentItem item = e.item;
        if (busyKey != null) {
            setNotice("Please wait for the current download to finish.", false);
            refreshChrome();
            return;
        }
        ContentState.Status st = state.status(item);
        if (st == ContentState.Status.INSTALLED) {
            refreshDetail();
            return;
        }
        ContentState.Conflict cf = state.checkConflict(item);
        if (st == ContentState.Status.UPDATE && cf.alreadyInstalled && !cf.conflict) {
            String lf = cf.existingLocalFile.isEmpty() ? ContentState.defaultLocalFile(item) : cf.existingLocalFile;
            state.markInstalled(item, lf);
            setNotice("\"" + item.displayTitle() + "\" is already up to date", false);
            reloadIndex(item.key());
            return;
        }
        ContentInstaller.ConflictPolicy policy = ContentInstaller.ConflictPolicy.REPLACE;
        if (cf.conflict) {
            ConflictChoice choice = askConflict(item, cf);
            if (choice == ConflictChoice.CANCEL) return;
            policy = choice == ConflictChoice.KEEP_BOTH
                    ? ContentInstaller.ConflictPolicy.KEEP_BOTH : ContentInstaller.ConflictPolicy.REPLACE;
        }
        startContentTask(item, policy, false, true);
    }

    private void requestReset(LibraryEntry e) {
        if (e == null || e.item == null) return;
        if (busyKey != null) {
            setNotice("Please wait for the current download to finish.", false);
            refreshChrome();
            return;
        }
        startContentTask(e.item, ContentInstaller.ConflictPolicy.REPLACE, true, true);
    }

    /** Видимое для тестов действие: скачать/обновить элемент по ключу. */
    public void requestDownloadByKey(String key) {
        LibraryEntry e = index == null ? null : index.findByKey(key);
        if (e != null) requestDownload(e);
    }

    public void requestResetByKey(String key) {
        LibraryEntry e = index == null ? null : index.findByKey(key);
        if (e != null) requestReset(e);
    }

    private void startContentTask(ContentItem item, ContentInstaller.ConflictPolicy policy, boolean reset,
                                  boolean subscribe) {
        final boolean wasSubscribed = state.entryFor(item) != null;
        busyKey = item.key();
        busyProgress = 0;
        busyMessage = "Starting...";
        setNotice("", false);
        selectedKey = item.key();
        newMapForm = false;
        renameKey = null;
        refreshAll();
        Thread t = new Thread(() -> {
            try {
                ContentInstaller.ProgressListener listener = (f, m) -> Platform.runLater(() -> {
                    if (!item.key().equals(busyKey)) return;
                    busyProgress = f;
                    busyMessage = m == null ? "" : m;
                    if (detailBar != null) detailBar.setProgress(f);
                    if (detailStatus != null) detailStatus.setText(busyMessage);
                    if (cardBar != null) cardBar.setProgress(f);
                    if (cardPct != null) cardPct.setText(progressText());
                });
                ContentInstaller.Result res;
                if (reset) {
                    res = ContentInstaller.resetToRepository(item, listener);
                } else if (subscribe) {
                    res = ContentInstaller.install(item, policy, listener);
                } else {
                    res = ContentInstaller.installLocal(item, policy, listener);
                }
                final String localFile = res == null ? "" : res.localFile;
                Platform.runLater(() -> onContentTaskSuccess(item, reset, subscribe, wasSubscribed, localFile));
            } catch (Throwable ex) {
                Platform.runLater(() -> onContentTaskError(ex));
            }
        }, "logica-content-install-" + item.id);
        t.setDaemon(true);
        t.start();
    }

    private void onContentTaskSuccess(ContentItem item, boolean reset, boolean subscribe,
                                      boolean wasSubscribed, String localFile) {
        busyKey = null;
        busyProgress = 1;
        boolean unlinked = !reset && !subscribe;
        boolean restyle = false;
        if (item.kind == ContentItem.Kind.TEXTUREPACK) {
            String local = unlinked ? localFile : state.localFileFor(item);
            if (local.equalsIgnoreCase(config.getCurrentTexturepack())) {
                try {
                    SpriteManager.getInstance().reloadSprites();
                    StyleManager.generateCSS();
                    Scene sc = root.getScene();
                    if (sc != null) StyleManager.refresh(sc);
                    restyle = true;
                } catch (Exception ignored) {
                }
            }
        }
        if (unlinked) {
            String noticeText = "Downloaded \"" + item.displayTitle() + "\" as a local copy (not subscribed)";
            String localKey = LibraryIndex.localKey(item.kind, localFile);
            if (restyle) {
                rememberScroll();
                initColors();
                area = Area.LIBRARY;
                kindFilter = KindFilter.ALL;
                originFilter = OriginFilter.ALL;
                updatesOnly = false;
                pendingScrollKey = localKey;
                reloadIndex(localKey);
                buildRoot();
                setNotice(noticeText, false);
                restoreScrollSoon();
                return;
            }
            pendingScrollKey = null;
            area = Area.LIBRARY;
            kindFilter = KindFilter.ALL;
            originFilter = OriginFilter.ALL;
            updatesOnly = false;
            pendingScrollKey = localKey;
            reloadIndex(localKey);
            if (!localKey.equals(selectedKey) || !isVisibleKey(localKey)) {
                pendingScrollKey = null;
                selectKeyByKey(localKey);
                pendingScrollKey = localKey;
                refreshAll();
            } else {
                refreshChrome();
            }
            setNotice(noticeText, false);
            return;
        }
        String noticeText = reset ? "Restored \"" + item.displayTitle() + "\" from the repository"
                : wasSubscribed ? "Updated \"" + item.displayTitle() + "\""
                : "Subscribed to \"" + item.displayTitle() + "\" \u2014 updates will arrive here";
        if (restyle) {
            rememberScroll();
            initColors();
            reloadIndex(item.key());
            buildRoot();
            setNotice(noticeText, false);
            restoreScrollSoon();
            return;
        }
        pendingScrollKey = null;
        pendingScrollKey = item.key();
        reloadIndex(item.key());
        if (!item.key().equals(selectedKey) || !isVisibleKey(item.key())) {
            pendingScrollKey = null;
            selectKeyByKey(item.key());
            pendingScrollKey = item.key();
            refreshAll();
        } else {
            refreshChrome();
        }
        setNotice(noticeText, false);
    }

    private void onContentTaskError(Throwable ex) {
        busyKey = null;
        busyProgress = 0;
        String msg = ex.getMessage();
        if (msg == null || msg.trim().isEmpty()) msg = ex.getClass().getSimpleName();
        setNotice("Download failed: " + msg, true);
        reloadIndex(selectedKey);
    }

    private ConflictChoice askConflict(ContentItem item, ContentState.Conflict cf) {
        final ConflictChoice[] choice = {ConflictChoice.CANCEL};
        Stage d = new Stage();
        d.setTitle("Replace existing file?");
        Window w = window();
        if (w != null) d.initOwner(w);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setResizable(false);

        Region stripe = new Region();
        stripe.setPrefHeight(4);
        stripe.setMinHeight(4);
        stripe.setStyle("-fx-background-color: " + UiKit.toHex(signal) + ";");

        Label title = UiKit.label("REPLACE EXISTING FILE?", grid, 17, true);
        Label existing = UiKit.label("Local file: " + cf.existingLocalFile, Color.web(colors.getGrid(), 0.68), 12, true);
        existing.setWrapText(true);
        existing.setMaxWidth(520);
        VBox head = new VBox(4, title, existing);
        head.setPadding(new Insets(14, 20, 10, 20));

        String msg = cf.localModified
                ? "The local copy was modified. Replace it with the repository version?"
                : "A different local file with the same name already exists.";
        Label message = UiKit.label(msg, Color.web(colors.getGrid(), 0.8), 12.5, false);
        message.setWrapText(true);
        message.setMaxWidth(520);
        message.setMinHeight(Region.USE_PREF_SIZE);

        String info = item.displayTitle() + "   \u00B7   " + sizeText(item.size);
        Label infoL = UiKit.label(info, Color.web(colors.getGrid(), 0.72), 12, true);
        Label hint = null;
        if (item.kind == ContentItem.Kind.MAP || item.kind == ContentItem.Kind.TEXTUREPACK) {
            hint = UiKit.label("KEEP BOTH saves the repository copy with a \" (2)\" suffix.", Color.web(colors.getGrid(), 0.68), 11.5, false);
            hint.setWrapText(true);
            hint.setMaxWidth(520);
        }

        Button cancel = UiKit.smallButton("CANCEL", colors, UiKit.ButtonKind.SECONDARY);
        Button keep = UiKit.smallButton("KEEP BOTH", colors, UiKit.ButtonKind.SECONDARY);
        Button replace = UiKit.smallButton("REPLACE", colors, UiKit.ButtonKind.PRIMARY);
        cancel.setOnAction(e -> d.close());
        keep.setOnAction(e -> {
            choice[0] = ConflictChoice.KEEP_BOTH;
            d.close();
        });
        replace.setOnAction(e -> {
            choice[0] = ConflictChoice.REPLACE;
            d.close();
        });
        if (item.kind == ContentItem.Kind.CIRCUIT) {
            keep.setVisible(false);
            keep.setManaged(false);
        }
        HBox buttons = new HBox(8, cancel, keep, replace);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        buttons.setPadding(new Insets(4, 0, 0, 0));

        VBox body = new VBox(8, message, infoL);
        if (hint != null) body.getChildren().add(hint);
        body.getChildren().add(buttons);
        body.setPadding(new Insets(6, 20, 18, 20));

        VBox rootBox = new VBox(stripe, head, body);
        rootBox.setStyle("-fx-background-color: " + UiKit.toHex(bg) + ";");
        rootBox.setPrefWidth(560);
        Scene scene = new Scene(rootBox);
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                d.close();
                e.consume();
            }
        });
        d.setOnCloseRequest(e -> {
            if (choice[0] == null) choice[0] = ConflictChoice.CANCEL;
        });
        d.setScene(scene);
        d.setOnShown(e -> replace.requestFocus());
        d.showAndWait();
        return choice[0] == null ? ConflictChoice.CANCEL : choice[0];
    }

    // ============================================================
    // Режим настроек
    // ============================================================

    /** Открыть настройки как режим хаба. */
    public void openSettings() {
        if (mode == Mode.EDITOR) return;
        if (mode == Mode.LIBRARY) rememberScroll();
        mode = Mode.SETTINGS;
        settingsSection = SettingsSection.ALL;
        setNotice("", false);
        buildRoot();
        restoreScrollSoon();
    }

    /** Вернуться из настроек в библиотеку. */
    public void leaveSettings() {
        if (mode != Mode.SETTINGS) return;
        config.save();
        AudioManager.getInstance().refreshVolumes();
        mode = Mode.LIBRARY;
        buildRoot();
        restoreScrollSoon();
    }

    /** Переключить в библиотеку с фильтром «текстурпаки». */
    public void showLibraryPacks() {
        if (mode == Mode.SETTINGS) {
            config.save();
            AudioManager.getInstance().refreshVolumes();
        }
        mode = Mode.LIBRARY;
        area = Area.ONLINE;
        kindFilter = KindFilter.PACKS;
        originFilter = OriginFilter.ALL;
        updatesOnly = false;
        query = "";
        newMapForm = false;
        renameKey = null;
        closeTransientPanels();
        selectedKey = null;
        savedScrollV = 0;
        pendingScrollKey = null;
        buildRoot();
        ensureSelection();
        refreshAll();
    }

    private VBox buildSettingsSidebar() {
        VBox side = sidebarBase();
        addBrand(side, "SETTINGS", "Tuned to your palette — changes save automatically");
        side.getChildren().add(sectionCaption("SECTIONS"));
        VBox nav = new VBox(4);
        for (SettingsSection s : SettingsSection.values()) {
            Button b = navLikeButton(s.title);
            b.setOnAction(e -> {
                if (settingsSection == s) return;
                settingsSection = s;
                buildRoot();
                refreshUpdateUi();
            });
            b.setOnMouseEntered(e -> { if (settingsSection != s) applyNavStyle(b, false, true); });
            b.setOnMouseExited(e -> { if (settingsSection != s) applyNavStyle(b, false, false); });
            b.setOnMousePressed(e -> applyNavStyle(b, true, false));
            b.setOnMouseReleased(e -> applyNavStyle(b, settingsSection == s, b.isHover() && settingsSection != s));
            applyNavStyle(b, settingsSection == s, false);
            nav.getChildren().add(b);
        }
        nav.setPadding(new Insets(4, 0, 12, 0));
        side.getChildren().add(nav);

        Region grow = new Region();
        VBox.setVgrow(grow, Priority.ALWAYS);

        Button back = UiKit.button("\u2190 BACK TO LIBRARY", colors, UiKit.ButtonKind.PRIMARY);
        back.setMaxWidth(Double.MAX_VALUE);
        back.setOnAction(e -> leaveSettings());
        Button help = UiKit.smallButton("HELP", colors, UiKit.ButtonKind.SECONDARY);
        help.setMaxWidth(Double.MAX_VALUE);
        help.setOnAction(e -> HelpDialog.show());
        VBox bottom = new VBox(8, divider(), back, help);
        side.getChildren().addAll(grow, bottom);
        return side;
    }

    private BorderPane buildSettingsMain() {
        BorderPane main = new BorderPane();
        main.setStyle(bgStyle());

        Label title = UiKit.label(settingsSection == SettingsSection.ALL ? "SETTINGS" : settingsSection.title, grid, 23, true);
        Label sub = UiKit.label("Changes save automatically   \u00B7   RESTART applies on relaunch",
                Color.web(colors.getGrid(), 0.62), 12, true);
        VBox titles = new VBox(3, title, sub);
        titles.setAlignment(Pos.CENTER_LEFT);
        HBox top = new HBox(14, titles, UiKit.spacer());
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(16, 20, 12, 20));
        top.setStyle("-fx-border-color: " + UiKit.rgba(grid, 0.12) + "; -fx-border-width: 0 0 1 0;");
        main.setTop(top);

        VBox groups = new VBox(18);
        groups.setAlignment(Pos.TOP_LEFT);
        groups.setPadding(new Insets(16, 18, 22, 18));
        if (settingsSection == SettingsSection.ALL || settingsSection == SettingsSection.GAMEPLAY) groups.getChildren().add(buildGameplayGroup());
        if (settingsSection == SettingsSection.ALL || settingsSection == SettingsSection.VIDEO) groups.getChildren().add(buildVideoGroup());
        if (settingsSection == SettingsSection.ALL || settingsSection == SettingsSection.AUDIO) groups.getChildren().add(buildAudioGroup());
        if (settingsSection == SettingsSection.ALL || settingsSection == SettingsSection.ADVANCED) groups.getChildren().add(buildAdvancedGroup());
        if (settingsSection == SettingsSection.ALL || settingsSection == SettingsSection.UPDATES) groups.getChildren().add(buildUpdatesGroup());

        ScrollPane scroll = UiKit.scroll(colors);
        scroll.setContent(groups);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        main.setCenter(scroll);

        VBox about = new VBox(11);
        about.setPadding(new Insets(16, 18, 12, 18));
        about.setFillWidth(true);
        about.getChildren().add(buildAboutPane());
        ScrollPane aboutScroll = UiKit.scroll(colors);
        aboutScroll.setContent(about);
        aboutScroll.setFitToWidth(true);
        aboutScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        aboutScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        aboutScroll.setStyle("-fx-background: " + UiKit.toHex(bg) + "; -fx-background-color: " + UiKit.toHex(bg)
                + "; -fx-border-color: transparent; -fx-padding: 0;");
        VBox aboutPane = new VBox(aboutScroll);
        aboutPane.setPrefWidth(DETAIL_PANE_W);
        aboutPane.setMinWidth(DETAIL_PANE_W);
        aboutPane.setMaxWidth(DETAIL_PANE_W);
        aboutPane.setStyle(bgStyle() + "-fx-border-color: " + UiKit.rgba(grid, 0.2)
                + "; -fx-border-width: 0 0 0 1.5;");
        main.setRight(aboutPane);
        return main;
    }

    private HBox buildSettingsBottomBar() {
        Label hint = UiKit.label("ESC — back to library  ·  H — help",
                Color.web(colors.getGrid(), 0.55), 11, false);
        HBox bar = new HBox(12, hint, UiKit.spacer());
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(9, 18, 9, 18));
        bar.setStyle("-fx-background-color: " + UiKit.toHex(soft(grid, 0.94)) + ";"
                + "-fx-border-color: " + UiKit.rgba(grid, 0.18) + "; -fx-border-width: 1 0 0 0;");
        return bar;
    }

    private VBox buildAboutPane() {
        List<Node> nodes = new ArrayList<>();
        nodes.add(detailCaption("ABOUT"));
        nodes.add(UiKit.label("LOGICA-SANDBOX", grid, 21, true));
        nodes.add(UiKit.label("Version " + AppVersion.current(), Color.web(colors.getGrid(), 0.68), 12.5, true));
        Label desc = UiKit.label("A logic sandbox: build maps from logic blocks, reuse integrated circuits and restyle the editor with texture packs.",
                Color.web(colors.getGrid(), 0.68), 12.5, false);
        desc.setWrapText(true);
        desc.setMaxWidth(318);
        nodes.add(desc);

        nodes.add(detailCaption("ACTIVE TEXTURE PACK"));
        String pack = config.getCurrentTexturepack();
        nodes.add(UiKit.label(pack, grid, 18, true));
        FlowPane swatches = new FlowPane(6, 6);
        swatches.setPrefWrapLength(318);
        swatches.setMaxWidth(318);
        String[] keys = {"background", "grid", "signal_on", "arrow", "bridge", "peg", "power", "not"};
        for (String k : keys) {
            Color c = keyColor(rawColors != null ? rawColors : colors, k);
            if (c == null) continue;
            Region sw = new Region();
            sw.setPrefSize(26, 26);
            sw.setMinSize(26, 26);
            sw.setStyle("-fx-background-color: " + UiKit.toHex(c) + "; -fx-background-radius: 5;"
                    + "-fx-border-color: " + UiKit.rgba(grid, 0.35) + "; -fx-border-radius: 5; -fx-border-width: 1;");
            Tooltip.install(sw, new Tooltip(k + " " + UiKit.toHex(c)));
            swatches.getChildren().add(sw);
        }
        nodes.add(swatches);
        Button packsBtn = UiKit.smallButton("BROWSE TEXTURE PACKS", colors, UiKit.ButtonKind.SECONDARY, 12.5, 32);
        packsBtn.setMaxWidth(Double.MAX_VALUE);
        packsBtn.setOnAction(e -> showLibraryPacks());
        Button repoBtn = UiKit.smallButton("OPEN ON GITHUB", colors, UiKit.ButtonKind.SECONDARY, 12.5, 32);
        repoBtn.setMaxWidth(Double.MAX_VALUE);
        repoBtn.setOnAction(e -> openInBrowser(ContentService.REPO_URL));
        HBox aboutButtons = new HBox(8, packsBtn, repoBtn);
        HBox.setHgrow(packsBtn, Priority.ALWAYS);
        HBox.setHgrow(repoBtn, Priority.ALWAYS);
        aboutButtons.setMaxWidth(Double.MAX_VALUE);
        nodes.add(aboutButtons);

        nodes.add(detailCaption("DATA FOLDER"));
        Label path = UiKit.label(String.valueOf(Config.getDataDir().toAbsolutePath()), Color.web(colors.getGrid(), 0.72), 11.5, false);
        path.setWrapText(true);
        path.setMaxWidth(318);
        nodes.add(path);

        nodes.add(detailCaption("SHORTCUTS"));
        for (String line : new String[]{
                "H — help",
                "F5 — refresh content library",
                "ESC — back / exit",
                "F4 — circuit library in the editor",
                "Ctrl+I — create circuit from selection"
        }) {
            nodes.add(UiKit.label(line, Color.web(colors.getGrid(), 0.72), 12, true));
        }

        VBox box = new VBox(11);
        box.getChildren().addAll(nodes);
        return box;
    }

    private static Color keyColor(ColorConfig cc, String key) {
        switch (key) {
            case "background": return Color.web(cc.getBackground());
            case "grid": return Color.web(cc.getGrid());
            case "signal_on": return Color.web(cc.getSignalOn());
            case "arrow": return Color.web(cc.getArrow());
            case "bridge": return Color.web(cc.getBridge());
            case "peg": return Color.web(cc.getPeg());
            case "power": return Color.web(cc.getPower());
            case "not": return Color.web(cc.getNot());
            default: return null;
        }
    }

    // ----- Группы настроек (портированы из SettingsState) -----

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
        return settingsGroup("GAMEPLAY", rows);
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
        return settingsGroup("VIDEO", rows);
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
        return settingsGroup("AUDIO", rows);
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
        return settingsGroup("ADVANCED", rows);
    }

    private VBox buildUpdatesGroup() {
        HBox autoRow = boolRow("Check for updates on launch",
                "Quietly checks GitHub releases when the app starts",
                config.isAutoCheckUpdates(), false, config::setAutoCheckUpdates);

        Label title = UiKit.label("Application version", Color.web(colors.getGrid()), 15, true);
        updateStatusLabel = UiKit.label("", Color.web(colors.getGrid(), 0.68), 13, false);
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
            UpdateDialog.show(window(), info);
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
        return settingsGroup("UPDATES", rows);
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
        refreshUpdateButton();
    }

    private VBox settingsGroup(String titleText, VBox rowsContainer) {
        Label title = UiKit.label(titleText, Color.web(colors.getGrid(), 0.68), 14, true);
        title.setPadding(new Insets(0, 2, 0, 2));

        rowsContainer.setFillWidth(true);
        rowsContainer.setStyle("-fx-background-color: " + colors.getBackground() + ";"
                + "-fx-border-color: " + UiKit.rgba(Color.web(colors.getGrid()), 0.55) + ";"
                + "-fx-border-width: 1.5; -fx-border-radius: 8; -fx-background-radius: 8;");

        VBox group = new VBox(8, title, rowsContainer);
        group.setAlignment(Pos.TOP_LEFT);
        group.setPrefWidth(SETTINGS_GROUP_W);
        group.setMaxWidth(SETTINGS_GROUP_W);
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
            Label marker = UiKit.label("RESTART", Color.web(colors.getPower()), 11, true);
            marker.setStyle(UiKit.fontCss(11, true)
                    + "-fx-text-fill: " + colors.getPower() + ";"
                    + "-fx-border-color: " + UiKit.rgba(Color.web(colors.getPower()), 0.55) + ";"
                    + "-fx-border-width: 1; -fx-border-radius: 3; -fx-background-radius: 3;"
                    + "-fx-padding: 1 5 1 5;");
            Tooltip.install(marker, new Tooltip("Applies after restart"));
            titleRow.getChildren().add(marker);
        }

        VBox texts = new VBox(3, titleRow);
        if (hintText != null && !hintText.isEmpty()) {
            Label hint = UiKit.label(hintText, Color.web(colors.getGrid(), 0.72), 12.5, false);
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

    private interface IntConsumer { void accept(int v); }
    private interface IntFormatter { String format(int v); }
    private interface BoolConsumer { void accept(boolean v); }

    private HBox intRow(String labelText, String hintText,
                        String initial, boolean speedMode, boolean restartRequired,
                        IntConsumer apply, IntFormatter formatter) {
        TextField field = createSettingsField(initial);

        Runnable commit = () -> {
            String text = field.getText().trim().toUpperCase(Locale.ROOT);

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

    private TextField createSettingsField(String initial) {
        TextField field = new TextField(initial);
        field.setPrefWidth(SETTINGS_FIELD_W);
        field.setMinWidth(SETTINGS_FIELD_W);
        field.setMaxWidth(SETTINGS_FIELD_W);
        field.setAlignment(Pos.CENTER);
        field.setStyle(fieldStyle(false));
        field.setFocusTraversable(true);

        field.focusedProperty().addListener((obs, was, is) -> field.setStyle(fieldStyle(is)));
        field.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                if (field.getParent() != null) field.getParent().requestFocus();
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
                } catch (NumberFormatException ignored) {
                }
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

        combo.setCellFactory(list -> {
            ListCell<String> cell = new ListCell<>() {
                @Override
                protected void updateItem(String item, boolean empty) {
                    super.updateItem(item, empty);
                    styleComboCell(this, item, empty);
                }
            };
            cell.hoverProperty().addListener((o, was, now) -> styleComboCell(cell, cell.getItem(), cell.isEmpty()));
            return cell;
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

    private void styleComboCell(ListCell<String> cell, String item, boolean empty) {
        if (empty || item == null) {
            cell.setText(null);
            cell.setStyle("");
            return;
        }
        cell.setText(item);
        Color bg = cell.isHover() ? Color.web(colors.getSignalOn()).interpolate(Color.web(colors.getBackground()), 0.82)
                : Color.web(colors.getBackground());
        cell.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 13.5px; -fx-font-weight: bold;"
                + "-fx-text-fill: " + UiKit.toHex(UiKit.readableOn(bg, Color.web(colors.getGrid()), 4.5)) + ";"
                + "-fx-background-color: " + UiKit.toHex(bg) + "; -fx-padding: 6 10 6 10;");
    }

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
        toggle.setOnMousePressed(e -> styleToggle(toggle, isOn(toggle), true, true));
        toggle.setOnMouseReleased(e -> styleToggle(toggle, isOn(toggle), false, toggle.isHover()));

        return rowBase(labelText, hintText, toggle, restartRequired);
    }

    private boolean isOn(Button toggle) {
        return "ON".equals(toggle.getText());
    }

    private void styleToggle(Button toggle, boolean on, boolean pressed, boolean hover) {
        String tbg;
        String fg;
        String border;
        if (pressed) {
            tbg = colors.getPower();
            fg = colors.getBackground();
            border = colors.getPower();
        } else if (hover) {
            tbg = on ? colors.getSignalOn() : colors.getBackground();
            fg = on ? colors.getBackground() : colors.getGrid();
            border = on ? colors.getSignalOn() : colors.getGrid();
        } else if (on) {
            tbg = colors.getSignalOn();
            fg = colors.getBackground();
            border = colors.getSignalOn();
        } else {
            tbg = colors.getBackground();
            fg = UiKit.rgba(Color.web(colors.getGrid()), 0.65);
            border = UiKit.rgba(Color.web(colors.getGrid()), 0.5);
        }
        toggle.setStyle("-fx-font-family: 'Monospaced'; -fx-font-size: 13px; -fx-font-weight: bold;"
                + "-fx-background-color: " + tbg + ";"
                + "-fx-text-fill: " + fg + ";"
                + "-fx-background-radius: 4; -fx-border-radius: 4;"
                + "-fx-border-width: 2; -fx-border-color: " + border + ";"
                + "-fx-padding: 5 16 5 16; -fx-min-width: 82; -fx-pref-height: 32;"
                + "-fx-cursor: hand; -fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
    }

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

        TextField field = createSettingsField(String.valueOf(initial));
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
        slider.setOnMouseEntered(e -> applySliderThumbState(slider, true, false));
        slider.setOnMouseExited(e -> applySliderThumbState(slider, false, false));
        slider.setOnMousePressed(e -> applySliderThumbState(slider, true, true));
        slider.setOnMouseReleased(e -> applySliderThumbState(slider, slider.isHover(), false));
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
        applySliderThumbState(slider, false, false);
    }

    private void applySliderThumbState(Slider slider, boolean hover, boolean pressed) {
        Node thumb = slider.lookup(".thumb");
        if (thumb == null) return;
        Color fill = pressed ? Color.web(colors.getPower())
                : hover ? Color.web(colors.getSignalOn()) : Color.web(colors.getSignalOn());
        double pad = pressed ? 8 : hover ? 8 : 7;
        thumb.setStyle("-fx-background-color: " + UiKit.toHex(fill) + ";"
                + "-fx-background-radius: 50%; -fx-padding: " + pad + ";");
    }

    // ============================================================
    // Клавиатура и служебное
    // ============================================================

    private boolean isTextInputFocused() {
        Scene sc = root.getScene();
        if (sc == null) return false;
        Node fo = sc.getFocusOwner();
        return fo instanceof TextInputControl || fo instanceof ComboBox;
    }

    @Override
    public void handleKeyPressed(KeyEvent event) {
        if (mode == Mode.EDITOR) return;
        KeyCode code = event.getCode();
        if (code == KeyCode.F5) {
            if (mode == Mode.LIBRARY) {
                setNotice("", false);
                refreshCatalog();
                refreshChrome();
            }
            event.consume();
            return;
        }
        if (event.isShortcutDown() && code == KeyCode.F) {
            if (mode == Mode.LIBRARY && searchField != null) searchField.requestFocus();
            event.consume();
            return;
        }
        if (isTextInputFocused()) {
            if (code == KeyCode.ESCAPE) {
                if (mode == Mode.LIBRARY && searchField != null && searchField.isFocused()) {
                    if (query != null && !query.isEmpty()) searchField.clear();
                    else if (detailBox != null) detailBox.requestFocus();
                    event.consume();
                    return;
                }
                if (detailBox != null) detailBox.requestFocus();
            } else {
                return;
            }
        }
        if (code == KeyCode.H) {
            HelpDialog.show();
            return;
        }
        if (code == KeyCode.ESCAPE) {
            if (mode == Mode.SETTINGS) {
                leaveSettings();
            } else if (mode == Mode.LIBRARY) {
                if (adminBusy || publishBusy || catalogBusyKey != null) {
                    // не закрываем панель во время сетевой операции
                } else if (adminPanelOpen) {
                    adminPanelOpen = false;
                    adminError = "";
                    ensureSelection();
                    refreshAll();
                } else if (publishKey != null) {
                    publishKey = null;
                    publishDraft = null;
                    publishError = "";
                    refreshAll();
                } else if (newMapForm || renameKey != null) {
                    newMapForm = false;
                    renameKey = null;
                    ensureSelection();
                    refreshAll();
                } else {
                    System.exit(0);
                }
            }
            event.consume();
        }
    }

    @Override
    public void handleKeyReleased(KeyEvent event) {
    }

    @Override
    public void handleMousePressed(MouseEvent event) {
    }

    @Override
    public void handleMouseReleased(MouseEvent event) {
    }

    @Override
    public void handleMouseDragged(MouseEvent event) {
    }

    @Override
    public void handleMouseMoved(MouseEvent event) {
    }

    @Override
    public void handleScroll(ScrollEvent event) {
    }

    @Override
    public State getNextState() {
        return nextState;
    }

    @Override
    public BorderPane getRoot() {
        return root;
    }

    private Window window() {
        Scene sc = root.getScene();
        return sc == null ? null : sc.getWindow();
    }

    private boolean openInBrowser(String url) {
        try {
            if (!Desktop.isDesktopSupported()) return false;
            Desktop d = Desktop.getDesktop();
            if (!d.isSupported(Desktop.Action.BROWSE)) return false;
            d.browse(URI.create(url));
            return true;
        } catch (Exception e) {
            setNotice("Could not open browser: " + url, true);
            refreshChrome();
            return false;
        }
    }

    // ============================================================
    // Публичные аксессоры (для тестов и интеграции)
    // ============================================================

    public LibraryIndex getIndex() {
        return index;
    }

    public String getSelectedKey() {
        return selectedKey;
    }

    public void selectKeyByKey(String key) {
        if (index == null) return;
        if (key != null && index.findByKey(key) == null) return;
        if (key != null) {
            LibraryEntry e = index.findByKey(key);
            // сбросить фильтры, если элемент скрыт
            if (e != null && !isVisibleKey(key)) {
                if (!(area == Area.ONLINE && e.item != null)) {
                    area = e.isLocal() ? Area.LIBRARY : Area.ONLINE;
                }
                kindFilter = KindFilter.ALL;
                originFilter = OriginFilter.ALL;
                updatesOnly = false;
                if (searchField != null) searchField.clear();
                query = "";
                styleAreaButtons();
                refreshChrome();
                refreshCards();
            }
        }
        selectKey(key);
    }

    public void setQueryText(String q) {
        if (searchField != null) {
            searchField.setText(q == null ? "" : q);
        } else {
            query = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
            onFilterChanged();
        }
    }

    public void setArea(Area a) {
        if (a == null || (area == a && !isPanelOpen())) return;
        area = a;
        newMapForm = false;
        renameKey = null;
        closeTransientPanels();
        onFilterChanged();
    }

    public void setKindFilter(KindFilter k) {
        if (k == null || kindFilter == k) return;
        kindFilter = k;
        onFilterChanged();
    }

    public void setOriginFilter(OriginFilter of) {
        if (of == null || (!updatesOnly && originFilter == of)) return;
        originFilter = of;
        updatesOnly = false;
        onFilterChanged();
    }

    public void setUpdatesOnly(boolean v) {
        if (updatesOnly == v) return;
        updatesOnly = v;
        onFilterChanged();
    }

    public boolean isUpdatesOnly() {
        return updatesOnly;
    }

    public Mode getMode() {
        return mode;
    }

    public CircuitLibraryDialog getEmbeddedEditor() {
        return embeddedEditor;
    }

    public List<LibraryEntry> getVisibleEntries() {
        return visibleEntries();
    }

    /** Закрыть встроенный редактор (как по кнопке BACK в редакторе). */
    public void closeEditorFromHub() {
        if (mode == Mode.EDITOR && embeddedEditor != null) embeddedEditor.requestClose();
    }

    private static Color parseColor(String hex, Color fallback) {
        Color c = parseColorOrNull(hex);
        return c == null ? fallback : c;
    }

    private static Color parseColorOrNull(String hex) {
        if (hex == null) return null;
        try {
            return Color.web(hex.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static String clip(String text, int max) {
        if (text == null) return "";
        String s = text.replaceAll("\\s+", " ").trim();
        if (s.length() <= max) return s;
        return s.substring(0, Math.max(0, max - 1)).trim() + "\u2026";
    }

    private static String sizeText(long bytes) {
        if (bytes <= 0) return "0 KB";
        if (bytes >= 1024L * 1024L) return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
        if (bytes >= 1024L) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        return bytes + " B";
    }
}
