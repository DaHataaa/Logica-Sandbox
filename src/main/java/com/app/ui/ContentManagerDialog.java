package com.app.ui;

import com.app.Config;
import com.app.content.ContentCatalog;
import com.app.content.ContentInstaller;
import com.app.content.ContentItem;
import com.app.content.ContentPreviewLoader;
import com.app.content.ContentService;
import com.app.content.ContentState;
import com.app.graphics.ColorConfig;
import com.app.graphics.SpriteManager;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.image.PixelReader;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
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

import java.awt.Desktop;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Менеджер загрузок: единый каталог карт, интегральных схем и текстурпаков из
 * репозитория Logica-Sandbox-Content.
 */
public final class ContentManagerDialog {
    public enum Filter {
        ALL("ALL CONTENT", "Maps, circuits and texture packs"),
        MAPS("MAPS", "Ready-to-play maps from the community"),
        CIRCUITS("CIRCUITS", "Integrated circuits for the Circuit Library"),
        PACKS("TEXTURE PACKS", "Visual themes for the editor"),
        INSTALLED("INSTALLED", "Content already available locally"),
        UPDATES("UPDATES", "Installed items with a newer version in the repository");

        final String title;
        final String subtitle;

        Filter(String title, String subtitle) {
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    public static final class Result {
        public String openMap;
        public boolean texturepackChanged;
        public boolean installedAny;
        public ContentItem lastInstalled;
    }

    private final Window owner;
    private final ColorConfig colors;
    private final Color bg, grid, signal, power, peg, bridge;
    private final ContentService service = ContentService.get();
    private final ContentState state = ContentState.get();
    private final Result result = new Result();
    private final Runnable serviceListener = () -> Platform.runLater(this::onCatalogChanged);

    private Stage stage;
    private Filter filter;
    private ContentItem selected;
    private String query = "";
    private String busyKey = null;
    private double busyProgress = 0;
    private String busyMessage = "";
    private String notice = "";
    private boolean noticeError = false;
    private boolean closed = false;

    private Label headerTitle;
    private Label headerSubtitle;
    private Label onlineDot;
    private Label onlineText;
    private Label syncText;
    private Label noticeLabel;
    private Button refreshBtn;
    private TextField searchField;

    private final Map<Filter, Button> navButtons = new EnumMap<>(Filter.class);
    private final Map<Filter, Label> navCounts = new EnumMap<>(Filter.class);
    private final Map<String, VBox> cardNodes = new java.util.LinkedHashMap<>();

    private FlowPane cardsPane;
    private VBox cardsHost;
    private ScrollPane cardsScroll;
    private VBox stateBox;
    private VBox detailBox;
    private VBox detailFooter;
    private ScrollPane detailScroll;

    private ProgressBar detailBar;
    private Label detailStatus;
    private ProgressBar cardBar;
    private Label cardPct;

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final double CARD_W = 342, CARD_BAND_H = 139;
    private static final double DETAIL_W = 318, DETAIL_BAND_H = 129;

    private ContentManagerDialog(Window owner, Filter initial) {
        this.owner = owner;
        this.filter = initial == null ? Filter.ALL : initial;
        this.colors = SpriteManager.getInstance().getColors();
        this.bg = Color.web(colors.getBackground());
        this.grid = Color.web(colors.getGrid());
        this.signal = Color.web(colors.getSignalOn());
        this.power = Color.web(colors.getPower());
        this.peg = Color.web(colors.getPeg());
        this.bridge = Color.web(colors.getBridge());
    }

    public static Result show(Window owner, Filter initial) {
        ContentManagerDialog d = new ContentManagerDialog(owner, initial);
        d.build();
        d.stage.showAndWait();
        return d.result;
    }

    private Color soft(Color tint, double amount) {
        return tint.interpolate(bg, amount);
    }

    private String bgStyle() {
        return "-fx-background-color: " + UiKit.toHex(bg) + ";";
    }

    private void build() {
        stage = new Stage();
        stage.setTitle("Content Library - Logica-Sandbox");
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) stage.initOwner(owner);
        stage.setResizable(false);

        BorderPane root = new BorderPane();
        root.setStyle(bgStyle());
        root.setLeft(buildSidebar());
        root.setCenter(buildMain());
        root.setBottom(buildBottomBar());

        Scene scene = new Scene(root, 1380, 860);
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                closeDialog();
                e.consume();
            } else if (e.getCode() == KeyCode.F5) {
                service.refresh(r -> {});
                refreshChrome();
                e.consume();
            }
        });
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> closed = true);
        stage.setOnHidden(e -> {
            closed = true;
            service.removeListener(serviceListener);
        });

        service.addListener(serviceListener);
        ContentCatalog cat = service.getCatalog();
        if (selected == null && cat != null) selected = firstItem(cat);
        refreshAll();
        service.refresh(r -> Platform.runLater(this::onCatalogChanged));
    }

    // ============================================================
    // Sidebar
    // ============================================================

    private VBox buildSidebar() {
        VBox side = new VBox(0);
        side.setPrefWidth(248);
        side.setMinWidth(248);
        side.setMaxWidth(248);
        side.setPadding(new Insets(20, 16, 16, 18));
        side.setStyle("-fx-background-color: " + UiKit.toHex(soft(grid, 0.94)) + ";"
                + "-fx-border-color: " + UiKit.rgba(grid, 0.22) + "; -fx-border-width: 0 1.5 0 0;");

        Label kicker = UiKit.label("LOGICA-SANDBOX", Color.web(colors.getGrid(), 0.5), 9.5, true);
        Label title = UiKit.label("CONTENT LIBRARY", grid, 20, true);
        Label sub = UiKit.label("Maps, circuits & texture packs", Color.web(colors.getGrid(), 0.6), 10.5, false);
        sub.setWrapText(true);
        sub.setMaxWidth(210);
        VBox brand = new VBox(3, kicker, title, sub);
        brand.setPadding(new Insets(0, 0, 14, 0));

        Label catCaption = sectionCaption("CATALOG");
        VBox navCatalog = new VBox(4,
                navButton(Filter.ALL, "All content"),
                navButton(Filter.MAPS, "Maps"),
                navButton(Filter.CIRCUITS, "Circuits"),
                navButton(Filter.PACKS, "Texture packs"));
        navCatalog.setPadding(new Insets(4, 0, 12, 0));

        Label libCaption = sectionCaption("MY LIBRARY");
        VBox navLibrary = new VBox(4,
                navButton(Filter.INSTALLED, "Installed"),
                navButton(Filter.UPDATES, "Updates"));

        Region grow = new Region();
        VBox.setVgrow(grow, Priority.ALWAYS);

        Region sep = new Region();
        sep.setPrefHeight(1);
        sep.setMinHeight(1);
        sep.setMaxHeight(1);
        sep.setStyle("-fx-background-color: " + UiKit.rgba(grid, 0.16) + ";");
        VBox.setMargin(sep, new Insets(8, 0, 10, 0));

        onlineDot = new Label("\u25CF");
        onlineDot.setStyle(UiKit.fontCss(9, true) + "-fx-text-fill: " + UiKit.rgba(grid, 0.45) + ";");
        onlineText = UiKit.label("", Color.web(colors.getGrid(), 0.7), 10.5, true);
        syncText = UiKit.label("", Color.web(colors.getGrid(), 0.5), 10, false);
        syncText.setWrapText(true);
        HBox statusRow = new HBox(6, onlineDot, onlineText);
        statusRow.setAlignment(Pos.CENTER_LEFT);
        VBox statusBox = new VBox(3, statusRow, syncText);

        refreshBtn = UiKit.smallButton("REFRESH", colors, UiKit.ButtonKind.SECONDARY);
        refreshBtn.setMaxWidth(Double.MAX_VALUE);
        refreshBtn.setOnAction(e -> {
            setNotice("", false);
            ContentPreviewLoader.clearFailures();
            service.refresh(r -> Platform.runLater(this::onCatalogChanged));
            refreshChrome();
        });
        Button repoBtn = UiKit.smallButton("OPEN ON GITHUB", colors, UiKit.ButtonKind.SECONDARY);
        repoBtn.setMaxWidth(Double.MAX_VALUE);
        repoBtn.setOnAction(e -> openInBrowser(ContentService.REPO_URL));
        Button closeBtn = UiKit.button("CLOSE", colors, UiKit.ButtonKind.SECONDARY);
        closeBtn.setMaxWidth(Double.MAX_VALUE);
        closeBtn.setPrefHeight(36);
        closeBtn.setMinHeight(36);
        closeBtn.setOnAction(e -> closeDialog());

        VBox bottom = new VBox(8, sep, statusBox, refreshBtn, repoBtn, closeBtn);
        side.getChildren().addAll(brand, catCaption, navCatalog, libCaption, navLibrary, grow, bottom);
        return side;
    }

    private Label sectionCaption(String text) {
        Label l = UiKit.label(text, Color.web(colors.getGrid(), 0.48), 9.5, true);
        l.setPadding(new Insets(0, 0, 2, 4));
        return l;
    }

    private Button navButton(Filter f, String text) {
        Label name = UiKit.label(text, grid, 12.5, true);
        Label count = UiKit.label("0", Color.web(colors.getGrid(), 0.6), 10.5, true);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox box = new HBox(8, name, spacer, count);
        box.setAlignment(Pos.CENTER_LEFT);
        box.setMouseTransparent(true);

        Button b = new Button();
        b.setGraphic(box);
        b.setMaxWidth(Double.MAX_VALUE);
        b.setMinHeight(34);
        b.setPrefHeight(34);
        b.setAlignment(Pos.CENTER_LEFT);
        b.setFocusTraversable(false);
        b.setOnAction(e -> {
            if (filter == f) return;
            filter = f;
            setNotice("", false);
            ContentCatalog cat = service.getCatalog();
            if (selected == null || !isVisible(selected, cat)) {
                selected = cat == null ? null : firstItem(cat);
            }
            refreshAll();
        });
        b.setOnMouseEntered(e -> { if (filter != f) applyNavStyle(b, name, count, false, true); });
        b.setOnMouseExited(e -> { if (filter != f) applyNavStyle(b, name, count, false, false); });
        navButtons.put(f, b);
        navCounts.put(f, count);
        return b;
    }

    private void applyNavStyle(Button b, Label name, Label count, boolean active, boolean hover) {
        String bgCol;
        String fgCol;
        if (active) {
            bgCol = UiKit.toHex(bridge);
            fgCol = UiKit.toHex(bg);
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
                + "-fx-background-insets: 0; -fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
        name.setStyle(UiKit.fontCss(12.5, true) + "-fx-text-fill: " + fgCol + ";");
        double alpha = active ? 0.75 : 0.55;
        count.setStyle(UiKit.fontCss(10.5, true) + "-fx-text-fill: "
                + (active ? UiKit.rgba(bg, 0.78) : UiKit.rgba(grid, alpha)) + ";");
    }

    private void styleNavButtons() {
        for (Filter f : Filter.values()) {
            Button b = navButtons.get(f);
            if (b == null) continue;
            HBox box = (HBox) b.getGraphic();
            Label name = (Label) box.getChildren().get(0);
            Label count = (Label) box.getChildren().get(2);
            applyNavStyle(b, name, count, f == filter, false);
        }
    }

    // ============================================================
    // Main area: header + cards + details
    // ============================================================

    private BorderPane buildMain() {
        BorderPane main = new BorderPane();
        main.setStyle(bgStyle());

        headerTitle = UiKit.label("ALL CONTENT", grid, 22, true);
        headerSubtitle = UiKit.label("", Color.web(colors.getGrid(), 0.58), 11, true);
        VBox titles = new VBox(3, headerTitle, headerSubtitle);
        titles.setAlignment(Pos.CENTER_LEFT);

        searchField = UiKit.field(colors, "", 80);
        searchField.setPromptText("Search maps, circuits, packs...");
        searchField.setPrefWidth(300);
        searchField.setMinWidth(300);
        searchField.textProperty().addListener((o, a, b) -> {
            query = b == null ? "" : b.trim().toLowerCase(Locale.ROOT);
            setNotice("", false);
            onFilterChanged();
        });
        HBox top = new HBox(14, titles, UiKit.spacer(), searchField);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(18, 20, 14, 20));
        top.setStyle("-fx-border-color: " + UiKit.rgba(grid, 0.12) + "; -fx-border-width: 0 0 1 0;");
        main.setTop(top);

        cardsPane = new FlowPane();
        cardsPane.setHgap(12);
        cardsPane.setVgap(12);
        cardsPane.setPadding(new Insets(14, 14, 18, 16));
        cardsPane.setAlignment(Pos.TOP_LEFT);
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
        main.setCenter(cardsScroll);

        detailBox = new VBox(11);
        detailBox.setPadding(new Insets(16, 18, 12, 18));
        detailBox.setFillWidth(true);
        detailBox.setStyle(bgStyle());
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
        detailPane.setPrefWidth(372);
        detailPane.setMinWidth(372);
        detailPane.setMaxWidth(372);
        detailPane.setStyle(bgStyle() + "-fx-border-color: " + UiKit.rgba(grid, 0.2)
                + "; -fx-border-width: 0 0 0 1.5;");
        main.setRight(detailPane);
        return main;
    }

    private HBox buildBottomBar() {
        Label hint = UiKit.label("F5 - refresh   \u00B7   ESC - close   \u00B7   Click an item to see details",
                Color.web(colors.getGrid(), 0.48), 10, false);
        noticeLabel = UiKit.label("", Color.web(colors.getGrid(), 0.7), 10.5, true);
        noticeLabel.setMaxWidth(560);
        HBox bar = new HBox(12, hint, UiKit.spacer(), noticeLabel);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(8, 18, 8, 18));
        bar.setStyle("-fx-background-color: " + UiKit.toHex(soft(grid, 0.94)) + ";"
                + "-fx-border-color: " + UiKit.rgba(grid, 0.18) + "; -fx-border-width: 1 0 0 0;");
        return bar;
    }

    // ============================================================
    // Data/filtering
    // ============================================================

    private List<ContentItem> visibleItems() {
        List<ContentItem> out = new ArrayList<>();
        ContentCatalog cat = service.getCatalog();
        if (cat == null) return out;
        for (ContentItem it : cat.items) {
            if (!matchesFilter(it)) continue;
            if (!matchesQuery(it)) continue;
            out.add(it);
        }
        return out;
    }

    private boolean matchesFilter(ContentItem it) {
        switch (filter) {
            case MAPS: return it.kind == ContentItem.Kind.MAP;
            case CIRCUITS: return it.kind == ContentItem.Kind.CIRCUIT;
            case PACKS: return it.kind == ContentItem.Kind.TEXTUREPACK;
            case INSTALLED: return state.status(it) == ContentState.Status.INSTALLED;
            case UPDATES: return state.status(it) == ContentState.Status.UPDATE;
            default: return true;
        }
    }

    private boolean matchesQuery(ContentItem it) {
        if (query.isEmpty()) return true;
        String hay = (it.displayTitle() + " " + it.name + " " + it.description + " " + it.author + " "
                + String.join(" ", it.tags)).toLowerCase(Locale.ROOT);
        for (String part : query.split("\\s+")) {
            if (!part.isEmpty() && !hay.contains(part)) return false;
        }
        return true;
    }

    private boolean isVisible(ContentItem it, ContentCatalog cat) {
        if (it == null || cat == null || !cat.items.contains(it)) return false;
        return matchesFilter(it) && matchesQuery(it);
    }

    private ContentItem firstItem(ContentCatalog cat) {
        if (cat == null) return null;
        for (ContentItem it : cat.items) {
            if (matchesFilter(it) && matchesQuery(it)) return it;
        }
        return null;
    }

    private void onFilterChanged() {
        ContentCatalog cat = service.getCatalog();
        if (selected == null || !isVisible(selected, cat)) selected = firstItem(cat);
        refreshAll();
    }

    private void onCatalogChanged() {
        if (closed) return;
        ContentCatalog cat = service.getCatalog();
        if (selected == null || !isVisible(selected, cat)) {
            selected = firstItem(cat);
        }
        if (selected == null) {
            List<ContentItem> vis = visibleItems();
            if (!vis.isEmpty()) selected = vis.get(0);
        }
        refreshAll();
    }

    private void refreshAll() {
        if (closed) return;
        refreshChrome();
        refreshCards();
        refreshDetail();
    }

    private void refreshChrome() {
        if (headerTitle == null) return;
        ContentCatalog cat = service.getCatalog();
        headerTitle.setText(filter.title);
        int shown = visibleItems().size();
        int total = cat == null ? 0 : cat.items.size();
        headerSubtitle.setText(filter.subtitle + "   \u00B7   " + shown + " of " + total);

        styleNavButtons();
        for (Filter f : Filter.values()) {
            Label c = navCounts.get(f);
            if (c != null) c.setText(String.valueOf(countFor(f, cat)));
        }

        boolean loading = service.isLoading();
        refreshBtn.setDisable(loading);
        refreshBtn.setText(loading ? "REFRESHING..." : "REFRESH");

        if (loading) {
            onlineDot.setStyle(UiKit.fontCss(9, true) + "-fx-text-fill: " + UiKit.toHex(signal) + ";");
            onlineText.setText("SYNCING...");
            onlineText.setTextFill(Color.web(colors.getGrid(), 0.7));
            syncText.setText("Checking " + ContentService.REPO + "...");
        } else if (!service.getLastError().isEmpty()) {
            boolean hasCatalog = cat != null;
            onlineDot.setStyle(UiKit.fontCss(9, true) + "-fx-text-fill: " + UiKit.toHex(hasCatalog ? signal : power) + ";");
            onlineText.setText(hasCatalog ? "OFFLINE / CACHED" : "OFFLINE");
            onlineText.setTextFill(Color.web(colors.getGrid(), 0.7));
            syncText.setText(hasCatalog
                    ? "Showing cached catalog. " + service.getLastError()
                    : "Could not reach " + ContentService.REPO + ". " + service.getLastError());
        } else if (cat != null) {
            onlineDot.setStyle(UiKit.fontCss(9, true) + "-fx-text-fill: " + UiKit.toHex(peg) + ";");
            onlineText.setText("CONNECTED");
            onlineText.setTextFill(Color.web(colors.getGrid(), 0.7));
            long t = service.getLastRefreshAt();
            syncText.setText(t > 0 ? "Synced with GitHub at " + TIME_FMT.format(Instant.ofEpochMilli(t)) : "Catalog loaded");
        } else {
            onlineDot.setStyle(UiKit.fontCss(9, true) + "-fx-text-fill: " + UiKit.rgba(grid, 0.45) + ";");
            onlineText.setText("NOT LOADED");
            onlineText.setTextFill(Color.web(colors.getGrid(), 0.6));
            syncText.setText("Press REFRESH to load the catalog.");
        }

        if (noticeLabel != null) {
            noticeLabel.setText(notice == null ? "" : notice);
            noticeLabel.setTextFill(noticeError ? power : Color.web(colors.getGrid(), 0.72));
        }
    }

    private int countFor(Filter f, ContentCatalog cat) {
        if (cat == null) return 0;
        if (f == Filter.ALL) return cat.items.size();
        if (f == Filter.MAPS) return cat.count(ContentItem.Kind.MAP);
        if (f == Filter.CIRCUITS) return cat.count(ContentItem.Kind.CIRCUIT);
        if (f == Filter.PACKS) return cat.count(ContentItem.Kind.TEXTUREPACK);
        int n = 0;
        for (ContentItem it : cat.items) {
            ContentState.Status st = state.status(it);
            if (f == Filter.INSTALLED && st == ContentState.Status.INSTALLED) n++;
            if (f == Filter.UPDATES && st == ContentState.Status.UPDATE) n++;
        }
        return n;
    }

    // ============================================================
    // Cards
    // ============================================================

    private void refreshCards() {
        if (cardsPane == null) return;
        cardsPane.getChildren().clear();
        cardNodes.clear();
        stateBox.getChildren().clear();
        stateBox.setVisible(false);
        stateBox.setManaged(false);
        cardBar = null;
        cardPct = null;

        ContentCatalog cat = service.getCatalog();
        if (cat == null) {
            cardsPane.setVisible(false);
            cardsPane.setManaged(false);
            stateBox.setVisible(true);
            stateBox.setManaged(true);
            if (service.isLoading()) {
                Label t = UiKit.label("Loading content catalog...", grid, 16, true);
                Label s = UiKit.label("Fetching index from " + ContentService.REPO, Color.web(colors.getGrid(), 0.55), 11, false);
                stateBox.getChildren().addAll(t, s);
            } else {
                Label t = UiKit.label("Could not load the content library", grid, 17, true);
                String err = service.getLastError().isEmpty() ? "No connection" : service.getLastError();
                Label s = UiKit.label(err, Color.web(colors.getGrid(), 0.6), 11, false);
                s.setWrapText(true);
                s.setMaxWidth(360);
                s.setTextAlignment(TextAlignment.CENTER);
                Button retry = UiKit.button("RETRY", colors, UiKit.ButtonKind.PRIMARY);
                retry.setOnAction(e -> {
                    ContentPreviewLoader.clearFailures();
                    service.refresh(r -> Platform.runLater(this::onCatalogChanged));
                    refreshAll();
                });
                stateBox.getChildren().addAll(t, s, retry);
            }
            return;
        }

        List<ContentItem> vis = visibleItems();
        if (vis.isEmpty()) {
            cardsPane.setVisible(false);
            cardsPane.setManaged(false);
            stateBox.setVisible(true);
            stateBox.setManaged(true);
            String title;
            String sub;
            if (!query.isEmpty()) {
                title = "Nothing found";
                sub = "No items match \"" + query + "\". Try a different search or category.";
            } else if (filter == Filter.INSTALLED) {
                title = "Your library is empty";
                sub = "Open All content or Maps and download something from the repository.";
            } else if (filter == Filter.UPDATES) {
                title = "Everything is up to date";
                sub = "There are no updates for your installed items right now.";
            } else {
                title = "No items here yet";
                sub = "The catalog has no items in this section.";
            }
            Label t = UiKit.label(title, grid, 17, true);
            Label s = UiKit.label(sub, Color.web(colors.getGrid(), 0.58), 11.5, false);
            s.setWrapText(true);
            s.setMaxWidth(380);
            s.setTextAlignment(TextAlignment.CENTER);
            stateBox.getChildren().addAll(t, s);
            if (!query.isEmpty() || filter == Filter.INSTALLED || filter == Filter.UPDATES) {
                Button b = UiKit.smallButton("SHOW ALL CONTENT", colors, UiKit.ButtonKind.SECONDARY);
                b.setOnAction(e -> {
                    searchField.clear();
                    query = "";
                    filter = Filter.ALL;
                    selected = firstItem(service.getCatalog());
                    refreshAll();
                });
                stateBox.getChildren().add(b);
            }
            return;
        }

        cardsPane.setVisible(true);
        cardsPane.setManaged(true);
        for (ContentItem it : vis) {
            cardsPane.getChildren().add(buildCard(it));
        }
    }

    private VBox buildCard(ContentItem item) {
        boolean isSel = selected != null && selected.key().equals(item.key());
        ContentState.Status st = state.status(item);
        Color accent = accentFor(item.kind);
        boolean busy = item.key().equals(busyKey);

        VBox card = new VBox(0);
        card.setPrefWidth(CARD_W);
        card.setMinWidth(CARD_W);
        card.setMaxWidth(CARD_W);

        Canvas band = buildBand(item, CARD_W, CARD_BAND_H);
        VBox body = new VBox(6);
        body.setPadding(new Insets(10, 12, 10, 12));

        Label type = pill(item.kindLabel(), accent, bg);
        Label size = UiKit.label(ContentInstallerFormat.size(item.size), Color.web(colors.getGrid(), 0.5), 10, true);
        HBox top = new HBox(6, type, UiKit.spacer(), size);
        top.setAlignment(Pos.CENTER_LEFT);

        Label title = UiKit.label(item.displayTitle(), grid, 15.5, true);
        title.setWrapText(true);
        title.setMaxWidth(316);

        Label desc = UiKit.label(clip(item.description, 112), Color.web(colors.getGrid(), 0.62), 11, false);
        desc.setWrapText(true);
        desc.setMaxWidth(316);
        desc.setMinHeight(30);

        Label stats = UiKit.label(statsLine(item), Color.web(colors.getGrid(), 0.55), 10.5, true);
        stats.setWrapText(false);

        HBox footer = new HBox(8);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.setPadding(new Insets(2, 0, 0, 0));
        Node statusNode = statusBadge(st, item);
        footer.getChildren().add(statusNode);
        footer.getChildren().add(UiKit.spacer());

        if (busy) {
            cardBar = new ProgressBar(busyProgress);
            cardBar.setPrefWidth(88);
            cardBar.setMinWidth(88);
            cardBar.setMaxWidth(88);
            cardBar.setPrefHeight(8);
            cardBar.setStyle("-fx-accent: " + UiKit.toHex(signal) + ";");
            cardPct = UiKit.label(progressText(), Color.web(colors.getGrid(), 0.72), 10, true);
            footer.getChildren().addAll(cardBar, cardPct);
        } else {
            Button act = UiKit.smallButton(cardActionText(item, st), colors,
                    st == ContentState.Status.UPDATE ? UiKit.ButtonKind.PRIMARY : UiKit.ButtonKind.SECONDARY);
            boolean installed = st == ContentState.Status.INSTALLED;
            if (installed) act.setDisable(true);
            if (busyKey != null) act.setDisable(true);
            act.setOnAction(e -> {
                e.consume();
                selected = item;
                requestAction(item);
            });
            footer.getChildren().add(act);
        }

        body.getChildren().addAll(top, title, desc, stats, footer);
        card.getChildren().addAll(band, body);
        applyCardStyle(card, isSel, false);

        card.setOnMouseEntered(e -> applyCardStyle(card, isSelected(item), true));
        card.setOnMouseExited(e -> applyCardStyle(card, isSelected(item), false));
        card.setOnMouseClicked(e -> {
            if (e.getButton() != MouseButton.PRIMARY) return;
            if (e.getClickCount() >= 2) {
                selectItem(item);
                requestAction(item);
            } else {
                selectItem(item);
            }
            e.consume();
        });
        cardNodes.put(item.key(), card);
        return card;
    }

    private void selectItem(ContentItem item) {
        if (selected == null || !selected.key().equals(item.key())) setNotice("", false);
        selected = item;
        for (Map.Entry<String, VBox> en : cardNodes.entrySet()) {
            applyCardStyle(en.getValue(), en.getKey().equals(item.key()), false);
        }
        refreshDetail();
    }

    private boolean isSelected(ContentItem item) {
        return selected != null && selected.key().equals(item.key());
    }

    private void applyCardStyle(VBox card, boolean sel, boolean hover) {
        String border;
        String width;
        String fill;
        if (sel) {
            border = UiKit.toHex(signal);
            width = "2";
            fill = UiKit.toHex(soft(signal, 0.94));
        } else if (hover) {
            border = UiKit.rgba(grid, 0.55);
            width = "1.5";
            fill = UiKit.toHex(bg);
        } else {
            border = UiKit.rgba(grid, 0.22);
            width = "1.5";
            fill = UiKit.toHex(bg);
        }
        card.setStyle("-fx-background-color: " + fill + ";"
                + "-fx-border-color: " + border + "; -fx-border-width: " + width + ";"
                + "-fx-border-radius: 9; -fx-background-radius: 9; -fx-cursor: hand;");
    }

    private String cardActionText(ContentItem item, ContentState.Status st) {
        if (st == ContentState.Status.UPDATE) return "UPDATE";
        if (st == ContentState.Status.INSTALLED) {
            return "INSTALLED";
        }
        return "GET";
    }

    private Node statusBadge(ContentState.Status st, ContentItem item) {
        if (st == ContentState.Status.INSTALLED) {
            if (state.isLocallyModified(item)) {
                return pillOutline("INSTALLED \u00B7 MODIFIED", grid, 0.68, soft(grid, 0.93));
            }
            return pill("INSTALLED", peg, bg);
        }
        if (st == ContentState.Status.UPDATE) return pill("UPDATE", power, bg);
        if (st == ContentState.Status.LOCAL) return pillOutline("LOCAL", grid, 0.72, soft(grid, 0.92));
        return pillOutline("AVAILABLE", grid, 0.5, null);
    }

    private Label pill(String text, Color fill, Color fg) {
        Label l = new Label(text);
        l.setStyle(UiKit.fontCss(9.5, true)
                + "-fx-text-fill: " + UiKit.toHex(fg) + ";"
                + "-fx-background-color: " + UiKit.toHex(fill) + ";"
                + "-fx-background-radius: 4; -fx-padding: 3 7 3 7;");
        return l;
    }

    private Label pillOutline(String text, Color color, double textAlpha, Color fill) {
        Label l = new Label(text);
        l.setStyle(UiKit.fontCss(9.5, true)
                + "-fx-text-fill: " + UiKit.rgba(color, textAlpha) + ";"
                + "-fx-background-color: " + (fill == null ? "transparent" : UiKit.toHex(fill)) + ";"
                + "-fx-border-color: " + UiKit.rgba(color, 0.30) + "; -fx-border-width: 1; -fx-border-radius: 4;"
                + "-fx-background-radius: 4; -fx-padding: 2 6 2 6;");
        return l;
    }

    private String progressText() {
        int pct = (int) Math.round(Math.max(0, Math.min(1, busyProgress)) * 100);
        return pct + "%";
    }

    private String statsLine(ContentItem item) {
        if (item.kind == ContentItem.Kind.MAP) {
            return item.logicGates + " gates \u00B7 " + item.arrows + " arrows \u00B7 " + item.layers + " layers";
        }
        if (item.kind == ContentItem.Kind.CIRCUIT) {
            int w = item.width + 2;
            int h = item.height + 2;
            return item.ports + " ports (" + item.inputs + " IN / " + item.outputs + " OUT) \u00B7 " + w + "\u00D7" + h;
        }
        return item.files.size() + " files \u00B7 " + item.sprites.size() + " sprites";
    }

    private String clip(String text, int max) {
        if (text == null) return "";
        String s = text.replaceAll("\\s+", " ").trim();
        if (s.length() <= max) return s;
        return s.substring(0, Math.max(0, max - 1)).trim() + "\u2026";
    }

    // ============================================================
    // Preview band drawing
    // ============================================================

    private Canvas buildBand(ContentItem item, double w, double h) {
        Canvas c = new Canvas(w, h);
        Image cached = ContentPreviewLoader.getPreview(item);
        if (cached != null) {
            drawPreviewImage(c.getGraphicsContext2D(), cached, w, h);
        } else {
            drawBand(c.getGraphicsContext2D(), item, w, h);
            if (item.preview != null && !item.preview.isEmpty()) {
                ContentPreviewLoader.requestPreview(item, loaded -> {
                    if (closed) return;
                    drawPreviewImage(c.getGraphicsContext2D(), loaded, w, h);
                });
            }
        }
        return c;
    }

    private void drawPreviewImage(GraphicsContext gc, Image img, double w, double h) {
        gc.clearRect(0, 0, w, h);
        gc.save();
        try {
            roundRectPath(gc, 0, 0, w, h, 10);
            gc.clip();
            gc.drawImage(img, 0, 0, w, h);
        } finally {
            gc.restore();
        }
        gc.setStroke(UiKitColor(grid, 0.18));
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

    private void drawBand(GraphicsContext gc, ContentItem item, double w, double h) {
        gc.clearRect(0, 0, w, h);
        if (item.kind == ContentItem.Kind.TEXTUREPACK) {
            Color pbg = parseColor(item.colors.get("background"), bg);
            Color pgrid = parseColor(item.colors.get("grid"), grid);
            Color parrow = parseColor(item.colors.get("arrow"), grid);
            Color pbridge = parseColor(item.colors.get("bridge"), bridge);
            Color pnot = parseColor(item.colors.get("not"), power);
            Color ppower = parseColor(item.colors.get("power"), power);
            Color psig = parseColor(item.colors.get("signal_on"), signal);
            Color ppeg = parseColor(item.colors.get("peg"), peg);
            gc.setFill(pbg);
            gc.fillRoundRect(0, 0, w, h, 10, 10);
            // grid
            gc.setStroke(Color.color(pgrid.getRed(), pgrid.getGreen(), pgrid.getBlue(), 0.22));
            gc.setLineWidth(1);
            double step = Math.max(12, h / 3.0);
            for (double x = step; x < w; x += step) gc.strokeLine(x, 0, x, h);
            for (double y = step; y < h; y += step) gc.strokeLine(0, y, w, y);
            // sample blocks
            double size = Math.min(26, h * 0.26);
            double cy = h / 2.0;
            double startX = Math.max(16, w * 0.16);
            double gap = size * 1.55;
            gc.setFill(psig);
            gc.fillRoundRect(startX - 8, cy - size * 0.95, w * 0.44, size * 1.9, 5, 5);
            // arrow triangle
            double ax = startX + size * 0.5;
            gc.setFill(parrow);
            gc.fillPolygon(new double[]{ax - size * 0.35, ax - size * 0.35, ax + size * 0.55},
                    new double[]{cy - size * 0.55, cy + size * 0.55, cy}, 3);
            // bridge square
            double bx = startX + size * 0.5 + gap;
            gc.setFill(pbridge);
            gc.fillRoundRect(bx - size * 0.5, cy - size * 0.5, size, size, 3, 3);
            // not diamond
            double nx = bx + gap;
            gc.setFill(pnot);
            gc.fillPolygon(new double[]{nx, nx + size * 0.55, nx, nx - size * 0.55},
                    new double[]{cy - size * 0.55, cy, cy + size * 0.55, cy}, 4);
            // peg circle
            double px = nx + gap;
            gc.setFill(ppeg);
            gc.fillOval(px - size * 0.42, cy - size * 0.42, size * 0.84, size * 0.84);
            // power
            double wx = px + gap;
            gc.setFill(ppower);
            gc.fillRoundRect(wx - size * 0.5, cy - size * 0.5, size, size, 3, 3);
            // lab-style lines on right
            gc.setStroke(Color.color(parrow.getRed(), parrow.getGreen(), parrow.getBlue(), 0.55));
            gc.setLineWidth(2);
            double lx = Math.min(w - 22, wx + gap * 0.9);
            gc.strokeLine(lx, cy - size * 0.5, lx + 24, cy - size * 0.5);
            gc.strokeLine(lx, cy, lx + 24, cy);
            gc.strokeLine(lx, cy + size * 0.5, lx + 24, cy + size * 0.5);
            gc.setStroke(UiKitColor(grid, 0.18));
            gc.setLineWidth(1.5);
            gc.strokeRoundRect(0.75, 0.75, w - 1.5, h - 1.5, 10, 10);
            return;
        }
        Color accent = accentFor(item.kind);
        gc.setFill(soft(accent, 0.87));
        gc.fillRoundRect(0, 0, w, h, 10, 10);
        // subtle grid pattern
        gc.setStroke(Color.color(accent.getRed(), accent.getGreen(), accent.getBlue(), 0.16));
        gc.setLineWidth(1);
        double cell = Math.max(14, h / 3.2);
        for (double x = cell; x < w; x += cell) gc.strokeLine(x, 0, x, h);
        for (double y = cell; y < h; y += cell) gc.strokeLine(0, y, w, y);
        // accent stripe
        gc.setFill(accent);
        gc.fillRect(0, h - 3, w, 3);
        // Название крупно в полосе превью
        String bandLabel = bandText(item);
        double fs = Math.max(10, Math.min(44, Math.min(h * 0.36, (w - 34) / (0.62 * Math.max(1, bandLabel.length())))));
        gc.setFont(Font.font("Monospaced", FontWeight.BOLD, fs));
        gc.setFill(grid);
        gc.setTextAlign(TextAlignment.LEFT);
        gc.setTextBaseline(javafx.geometry.VPos.CENTER);
        gc.fillText(bandLabel, 16, h / 2.0 - 1);
        gc.setStroke(UiKitColor(grid, 0.16));
        gc.setLineWidth(1.5);
        gc.strokeRoundRect(0.75, 0.75, w - 1.5, h - 1.5, 10, 10);
    }

    private String bandText(ContentItem item) {
        String s;
        if (item.kind == ContentItem.Kind.CIRCUIT && item.label != null && !item.label.trim().isEmpty()) {
            s = item.label.trim();
        } else {
            s = item.displayTitle();
        }
        return s.toUpperCase(Locale.ROOT);
    }

    private Color accentFor(ContentItem.Kind kind) {
        switch (kind) {
            case MAP: return bridge;
            case CIRCUIT: return signal;
            default: return power;
        }
    }

    private Color parseColor(String hex, Color fallback) {
        if (hex == null) return fallback;
        try {
            return Color.web(hex);
        } catch (Exception e) {
            return fallback;
        }
    }

    private Color UiKitColor(Color c, double alpha) {
        return Color.color(c.getRed(), c.getGreen(), c.getBlue(), alpha);
    }

    // ============================================================
    // Detail panel
    // ============================================================

    private void refreshDetail() {
        if (detailBox == null) return;
        detailBox.getChildren().clear();
        detailFooter.getChildren().clear();
        detailBar = null;
        detailStatus = null;
        if (selected == null) {
            detailFooter.setVisible(false);
            detailFooter.setManaged(false);
            Label cap = detailCaption("DETAILS");
            Label t = UiKit.label("Select an item", Color.web(colors.getGrid(), 0.6), 14, true);
            Label s = UiKit.label("Pick a map, circuit or texture pack on the left to read its description and download it.",
                    Color.web(colors.getGrid(), 0.5), 11, false);
            s.setWrapText(true);
            s.setMaxWidth(310);
            detailBox.getChildren().addAll(cap, t, s);
            return;
        }
        detailFooter.setVisible(true);
        detailFooter.setManaged(true);
        ContentItem item = selected;
        ContentState.Status st = state.status(item);
        Color accent = accentFor(item.kind);
        boolean busy = item.key().equals(busyKey);

        detailBox.getChildren().add(detailCaption("DETAILS"));
        Canvas prev = buildBand(item, DETAIL_W, DETAIL_BAND_H);
        detailBox.getChildren().add(prev);

        Label title = UiKit.label(item.displayTitle(), grid, 20, true);
        title.setWrapText(true);
        title.setMaxWidth(318);
        detailBox.getChildren().add(title);

        String meta = item.author + "   \u00B7   v" + item.version;
        if (item.updated != null && !item.updated.isEmpty()) meta += "   \u00B7   " + item.updated;
        Label metaL = UiKit.label(meta, Color.web(colors.getGrid(), 0.55), 10.5, true);
        metaL.setWrapText(true);
        metaL.setMaxWidth(318);
        detailBox.getChildren().add(metaL);

        HBox badges = new HBox(6, pill(item.kindLabel(), accent, bg), statusBadge(st, item));
        badges.setAlignment(Pos.CENTER_LEFT);
        detailBox.getChildren().add(badges);

        if (item.description != null && !item.description.trim().isEmpty()) {
            Label desc = UiKit.label(item.description, Color.web(colors.getGrid(), 0.76), 12, false);
            desc.setWrapText(true);
            desc.setMaxWidth(318);
            desc.setLineSpacing(2);
            detailBox.getChildren().add(desc);
        }

        if (!item.tags.isEmpty()) {
            FlowPane tags = new FlowPane(5, 5);
            tags.setPrefWrapLength(318);
            for (String tag : item.tags) {
                Label chip = new Label(tag);
                chip.setStyle(UiKit.fontCss(9.5, true)
                        + "-fx-text-fill: " + UiKit.rgba(grid, 0.7) + ";"
                        + "-fx-background-color: " + UiKit.toHex(soft(grid, 0.9)) + ";"
                        + "-fx-background-radius: 4; -fx-padding: 3 7 3 7;");
                tags.getChildren().add(chip);
            }
            detailBox.getChildren().add(tags);
        }

        if (item.kind == ContentItem.Kind.TEXTUREPACK) {
            detailBox.getChildren().add(detailCaption("SPRITES"));
            detailBox.getChildren().add(buildSpritesGrid(item));
            detailBox.getChildren().add(detailCaption("PALETTE"));
            detailBox.getChildren().add(buildStats(item));
        } else {
            detailBox.getChildren().add(buildStats(item));
        }

        Label fileInfo = UiKit.label(fileInfoText(item, st), Color.web(colors.getGrid(), 0.52), 10.5, false);
        fileInfo.setWrapText(true);
        fileInfo.setMaxWidth(318);
        detailBox.getChildren().add(fileInfo);

        buildDetailFooter(item, st, busy);
        detailScroll.setVvalue(0);
    }

    private void buildDetailFooter(ContentItem item, ContentState.Status st, boolean busy) {
        detailFooter.getChildren().clear();
        if (busy) {
            detailStatus = UiKit.label(busyMessage == null || busyMessage.isEmpty() ? "Working..." : busyMessage,
                    Color.web(colors.getGrid(), 0.68), 10.5, true);
            detailStatus.setWrapText(true);
            detailStatus.setMaxWidth(318);
            detailBar = new ProgressBar(busyProgress);
            detailBar.setPrefWidth(318);
            detailBar.setMaxWidth(318);
            detailBar.setPrefHeight(10);
            detailBar.setStyle("-fx-accent: " + UiKit.toHex(signal) + ";");
            Button waitBtn = UiKit.button("WORKING...", colors, UiKit.ButtonKind.PRIMARY);
            waitBtn.setMaxWidth(Double.MAX_VALUE);
            waitBtn.setDisable(true);
            detailFooter.getChildren().addAll(detailBar, detailStatus, waitBtn);
        } else {
            detailFooter.getChildren().add(buildDetailAction(item, st));
        }
    }

    private Label detailCaption(String text) {
        return UiKit.label(text, Color.web(colors.getGrid(), 0.46), 9.5, true);
    }

    private String fileInfoText(ContentItem item, ContentState.Status st) {
        String size = ContentInstallerFormat.size(item.size);
        if (st == ContentState.Status.INSTALLED) {
            String local = state.localFileFor(item);
            String s = "Installed locally" + (local.isEmpty() ? "" : " as " + local)
                    + (item.kind == ContentItem.Kind.TEXTUREPACK ? " (" + size + ")" : " (" + size + ")");
            if (state.isLocallyModified(item)) s += "  \u00B7  local changes detected";
            if (item.kind == ContentItem.Kind.TEXTUREPACK
                    && local.equalsIgnoreCase(Config.getInstance().getCurrentTexturepack())) {
                s += "  \u00B7  active now";
            }
            return s;
        }
        if (st == ContentState.Status.UPDATE) {
            return "Update available \u00B7 " + size + " \u00B7 your local copy is replaced by the new version";
        }
        if (st == ContentState.Status.LOCAL) {
            String local = state.localFileFor(item);
            return size + " \u00B7 a different local file with this name exists"
                    + (local.isEmpty() ? "" : " (" + local + ")");
        }
        return "Download size " + size + " \u00B7 SHA-256 verified \u00B7 from " + ContentService.REPO;
    }

    private Button buildDetailAction(ContentItem item, ContentState.Status st) {
        Button action = UiKit.button("", colors, UiKit.ButtonKind.PRIMARY);
        action.setMaxWidth(Double.MAX_VALUE);
        action.setPrefHeight(40);
        action.setMinHeight(40);
        action.setStyle(action.getStyle() + "-fx-font-size: 14px;");

        if (st == ContentState.Status.INSTALLED) {
            if (item.kind == ContentItem.Kind.MAP) {
                action.setText("PLAY MAP");
                action.setOnAction(e -> {
                    String lf = state.localFileFor(item);
                    if (lf.toLowerCase(Locale.ROOT).endsWith(".logicmap")) {
                        result.openMap = lf.substring(0, lf.length() - ".logicmap".length());
                    }
                    closeDialog();
                });
                return action;
            }
            if (item.kind == ContentItem.Kind.TEXTUREPACK) {
                String local = state.localFileFor(item);
                if (local.equalsIgnoreCase(Config.getInstance().getCurrentTexturepack())) {
                    action.setText("ACTIVE TEXTURE PACK");
                    action.setDisable(true);
                    return action;
                }
                action.setText("APPLY TEXTURE PACK");
                action.setOnAction(e -> applyTexturePack(local));
                return action;
            }
            action.setText("INSTALLED");
            action.setDisable(true);
            return action;
        }

        if (busyKey != null) {
            action.setText(st == ContentState.Status.UPDATE ? "UPDATE" : "DOWNLOAD");
            action.setDisable(true);
            return action;
        }
        action.setText(st == ContentState.Status.UPDATE ? "UPDATE TO v" + item.version : "DOWNLOAD");
        if (st != ContentState.Status.UPDATE && st != ContentState.Status.LOCAL) {
            action.setText("DOWNLOAD  \u00B7  " + ContentInstallerFormat.size(item.size));
        }
        action.setOnAction(e -> requestAction(item));
        return action;
    }

    private void applyTexturePack(String localFile) {
        try {
            SpriteManager.getInstance().changeTexturepack(localFile);
            Config.getInstance().save();
            result.texturepackChanged = true;
            closeDialog();
        } catch (Exception ex) {
            setNotice("Could not apply texture pack: " + ex.getMessage(), true);
            refreshChrome();
        }
    }

    private GridPaneStats buildStats(ContentItem item) {
        GridPaneStats g = new GridPaneStats(2, 152);
        if (item.kind == ContentItem.Kind.MAP) {
            g.add("Logic gates", String.valueOf(item.logicGates));
            g.add("Transistors", "\u2248 " + item.approxTransistors);
            g.add("Arrows", String.valueOf(item.arrows));
            g.add("Pegs", String.valueOf(item.pegs));
            g.add("Layers", String.valueOf(item.layers));
            g.add("Map size", item.width + "\u00D7" + item.height);
            g.add("Text blocks", String.valueOf(item.texts));
            g.add("Total blocks", String.valueOf(item.totalBlocks));
        } else if (item.kind == ContentItem.Kind.CIRCUIT) {
            g.add("Ports", String.valueOf(item.ports));
            g.add("Inputs / Outputs", item.inputs + " IN / " + item.outputs + " OUT");
            g.add("Snapshot", item.width + "\u00D7" + item.height);
            g.add("Layers", String.valueOf(item.layers));
            if (item.label != null && !item.label.isEmpty()) g.add("Label", item.label);
            g.add("File size", ContentInstallerFormat.size(item.size));
        } else {
            // все цвета палитры
            String[] keys = {"background", "grid", "signal_on", "arrow", "getter", "bridge", "peg",
                    "power", "not", "or", "and", "xor", "text"};
            for (String k : keys) {
                String hex = item.colors.get(k);
                if (hex == null) continue;
                Color c = parseColor(hex, grid);
                HBox chip = new HBox(6);
                chip.setAlignment(Pos.CENTER_LEFT);
                Region sw = new Region();
                sw.setPrefSize(18, 18);
                sw.setMinSize(18, 18);
                sw.setStyle("-fx-background-color: " + UiKit.toHex(c) + "; -fx-background-radius: 4;"
                        + "-fx-border-color: " + UiKit.rgba(grid, 0.35) + "; -fx-border-radius: 4; -fx-border-width: 1;");
                Label l = UiKit.label(k + "  " + hex.toUpperCase(Locale.ROOT), Color.web(colors.getGrid(), 0.72), 9, true);
                chip.getChildren().addAll(sw, l);
                g.addNode(chip);
            }
        }
        return g;
    }

    private FlowPane buildSpritesGrid(ContentItem pack) {
        final String[] sprites = {"arrow", "getter", "bridge", "peg", "power", "not", "or", "and", "xor", "text"};
        final String[] labels = {"ARROW", "GETTER", "BRIDGE", "PEG", "POWER", "NOT", "OR", "AND", "XOR", "TEXT"};
        FlowPane fp = new FlowPane(4, 6);
        fp.setPrefWrapLength(316);
        fp.setMaxWidth(318);
        for (int i = 0; i < sprites.length; i++) {
            final String sprite = sprites[i];
            final Canvas tile = new Canvas(40, 40);
            drawSpritePlaceholder(tile, pack, sprite);
            Image cached = ContentPreviewLoader.getSprite(pack, sprite);
            if (cached != null) {
                drawSpriteTile(tile, cached, pack, sprite);
            } else {
                ContentPreviewLoader.requestSprite(pack, sprite, img -> {
                    if (closed) return;
                    drawSpriteTile(tile, img, pack, sprite);
                });
            }
            Label name = UiKit.label(labels[i], Color.web(colors.getGrid(), 0.58), 8, true);
            VBox cell = new VBox(3, tile, name);
            cell.setAlignment(Pos.CENTER);
            cell.setPrefWidth(60);
            cell.setMinWidth(60);
            fp.getChildren().add(cell);
        }
        return fp;
    }

    private void drawSpritePlaceholder(Canvas c, ContentItem pack, String sprite) {
        GraphicsContext gc = c.getGraphicsContext2D();
        double size = c.getWidth();
        gc.clearRect(0, 0, size, size);
        Color pbg = parseColor(pack.colors.get("background"), bg);
        Color pgrid = parseColor(pack.colors.get("grid"), grid);
        Color tint = parseColor(pack.colors.get(sprite), grid);
        gc.setFill(pbg);
        gc.fillRoundRect(0.5, 0.5, size - 1, size - 1, 7, 7);
        gc.setStroke(UiKitColor(pgrid, 0.35));
        gc.setLineWidth(1);
        gc.strokeRoundRect(0.5, 0.5, size - 1, size - 1, 7, 7);
        gc.setFill(UiKitColor(tint, 0.65));
        gc.fillRoundRect(size * 0.32, size * 0.32, size * 0.36, size * 0.36, 4, 4);
    }

    private void drawSpriteTile(Canvas c, Image img, ContentItem pack, String sprite) {
        GraphicsContext gc = c.getGraphicsContext2D();
        double size = c.getWidth();
        gc.clearRect(0, 0, size, size);
        Color pbg = parseColor(pack.colors.get("background"), bg);
        Color pgrid = parseColor(pack.colors.get("grid"), grid);
        Color tint = parseColor(pack.colors.get(sprite), grid);
        gc.setFill(pbg);
        gc.fillRoundRect(0.5, 0.5, size - 1, size - 1, 7, 7);
        gc.setStroke(UiKitColor(pgrid, 0.35));
        gc.setLineWidth(1);
        gc.strokeRoundRect(0.5, 0.5, size - 1, size - 1, 7, 7);
        PixelReader pr = img.getPixelReader();
        int iw = (int) img.getWidth(), ih = (int) img.getHeight();
        if (pr == null || iw <= 0 || ih <= 0) return;
        double inset = 5, avail = size - inset * 2;
        for (int y = 0; y < ih; y++) {
            for (int x = 0; x < iw; x++) {
                int argb = pr.getArgb(x, y);
                int a = (argb >>> 24) & 255;
                if (a < 16) continue;
                int r = (argb >> 16) & 255, g = (argb >> 8) & 255, b = argb & 255;
                if (r > 248 && g > 248 && b > 248) continue; // белый фон спрайта -> прозрачный
                Color col;
                if (r < 40 && g < 40 && b < 40) {
                    col = tint; // чёрный рисунок перекрашиваем в цвет блока из пака
                } else {
                    col = Color.rgb(r, g, b, a / 255.0);
                }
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

    /** Небольшая сетка плиточек статистики. */
    private final class GridPaneStats extends FlowPane {
        private final double w;

        GridPaneStats(int cols, double w) {
            super(7, 7);
            this.w = w;
            setPrefWrapLength(cols * (int) w + (cols - 1) * 7);
            setMaxWidth(cols * w + (cols - 1) * 7);
        }

        void add(String caption, String value) {
            VBox tile = new VBox(2);
            tile.setPrefWidth(w);
            tile.setMinWidth(w);
            tile.setMaxWidth(w);
            tile.setPadding(new Insets(7, 9, 7, 9));
            tile.setStyle("-fx-background-color: " + UiKit.toHex(soft(grid, 0.93)) + ";"
                    + "-fx-background-radius: 6;");
            Label v = UiKit.label(value == null ? "-" : value, grid, 13, true);
            Label c = UiKit.label(caption, Color.web(colors.getGrid(), 0.5), 9, true);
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

    // ============================================================
    // Actions
    // ============================================================

    private enum ConflictChoice { REPLACE, KEEP_BOTH, CANCEL }

    private void requestAction(ContentItem item) {
        if (closed) return;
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
            // Локальный файл уже совпадает с версией из репозитория — просто обновляем запись реестра.
            String lf = cf.existingLocalFile.isEmpty()
                    ? ContentState.defaultLocalFile(item) : cf.existingLocalFile;
            state.markInstalled(item, lf);
            setNotice("\"" + item.displayTitle() + "\" is already up to date", false);
            refreshAll();
            return;
        }
        ContentInstaller.ConflictPolicy policy = ContentInstaller.ConflictPolicy.REPLACE;
        if (cf.conflict) {
            ConflictChoice choice = askConflict(item, cf);
            if (choice == ConflictChoice.CANCEL) return;
            policy = choice == ConflictChoice.KEEP_BOTH
                    ? ContentInstaller.ConflictPolicy.KEEP_BOTH : ContentInstaller.ConflictPolicy.REPLACE;
        }
        startInstall(item, policy);
    }

    private ConflictChoice askConflict(ContentItem item, ContentState.Conflict cf) {
        final ConflictChoice[] choice = {ConflictChoice.CANCEL};
        Stage d = new Stage();
        d.setTitle("Replace existing file?");
        d.initOwner(stage);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setResizable(false);

        Region stripe = new Region();
        stripe.setPrefHeight(4);
        stripe.setMinHeight(4);
        stripe.setStyle("-fx-background-color: " + UiKit.toHex(signal) + ";");

        Label title = UiKit.label("REPLACE EXISTING FILE?", grid, 17, true);
        Label existing = UiKit.label("Local file: " + cf.existingLocalFile, Color.web(colors.getGrid(), 0.62), 11, true);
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

        String info = item.displayTitle() + "   \u00B7   " + ContentInstallerFormat.size(item.size);
        Label infoL = UiKit.label(info, Color.web(colors.getGrid(), 0.58), 11, true);
        Label hint = null;
        if (item.kind == ContentItem.Kind.MAP || item.kind == ContentItem.Kind.TEXTUREPACK) {
            hint = UiKit.label("KEEP BOTH saves the repository copy with a \" (2)\" suffix.", Color.web(colors.getGrid(), 0.5), 10.5, false);
            hint.setWrapText(true);
            hint.setMaxWidth(520);
        }

        Button cancel = UiKit.smallButton("CANCEL", colors, UiKit.ButtonKind.SECONDARY);
        Button keep = UiKit.smallButton("KEEP BOTH", colors, UiKit.ButtonKind.SECONDARY);
        Button replace = UiKit.smallButton("REPLACE", colors, UiKit.ButtonKind.PRIMARY);
        cancel.setOnAction(e -> d.close());
        keep.setOnAction(e -> { choice[0] = ConflictChoice.KEEP_BOTH; d.close(); });
        replace.setOnAction(e -> { choice[0] = ConflictChoice.REPLACE; d.close(); });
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

        VBox root = new VBox(stripe, head, body);
        root.setStyle("-fx-background-color: " + UiKit.toHex(bg) + ";");
        root.setPrefWidth(560);
        Scene scene = new Scene(root);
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

    private void startInstall(ContentItem item, ContentInstaller.ConflictPolicy policy) {
        busyKey = item.key();
        busyProgress = 0;
        busyMessage = "Starting...";
        setNotice("", false);
        selected = item;
        refreshAll();
        Thread t = new Thread(() -> {
            try {
                ContentInstaller.install(item, policy, (f, m) -> Platform.runLater(() -> {
                    if (!item.key().equals(busyKey)) return;
                    busyProgress = f;
                    busyMessage = m == null ? "" : m;
                    if (detailBar != null) detailBar.setProgress(f);
                    if (detailStatus != null) detailStatus.setText(busyMessage);
                    if (cardBar != null) cardBar.setProgress(f);
                    if (cardPct != null) cardPct.setText(progressText());
                }));
                Platform.runLater(() -> {
                    if (closed) return;
                    busyKey = null;
                    busyProgress = 1;
                    result.installedAny = true;
                    result.lastInstalled = item;
                    if (item.kind == ContentItem.Kind.TEXTUREPACK) {
                        String local = state.localFileFor(item);
                        if (local.equalsIgnoreCase(Config.getInstance().getCurrentTexturepack())) {
                            try {
                                SpriteManager.getInstance().reloadSprites();
                                com.app.StyleManager.generateCSS();
                                result.texturepackChanged = true;
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    ContentCatalog cat = service.getCatalog();
                    if (selected == null || !isVisible(selected, cat)) selected = firstItem(cat);
                    setNotice("Installed \"" + item.displayTitle() + "\"", false);
                    refreshAll();
                });
            } catch (Throwable ex) {
                Platform.runLater(() -> {
                    if (closed) return;
                    busyKey = null;
                    busyProgress = 0;
                    String msg = ex.getMessage();
                    if (msg == null || msg.trim().isEmpty()) msg = ex.getClass().getSimpleName();
                    setNotice("Download failed: " + msg, true);
                    refreshAll();
                });
            }
        }, "logica-content-install-" + item.id);
        t.setDaemon(true);
        t.start();
    }

    private void setNotice(String text, boolean error) {
        notice = text == null ? "" : text;
        noticeError = error;
        if (noticeLabel != null) {
            noticeLabel.setText(notice);
            noticeLabel.setTextFill(error ? power : Color.web(colors.getGrid(), 0.72));
        }
    }

    private void closeDialog() {
        closed = true;
        service.removeListener(serviceListener);
        if (stage != null) stage.close();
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

    /** Локальный формат размера, чтобы не тянуть зависимость от модуля обновлений. */
    private static final class ContentInstallerFormat {
        static String size(long bytes) {
            if (bytes <= 0) return "0 KB";
            if (bytes >= 1024L * 1024L) return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
            if (bytes >= 1024L) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
            return bytes + " B";
        }
    }
}
