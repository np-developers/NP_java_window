package com.npjava.ui;

import com.npjava.core.jdk.JdkLocator;
import com.npjava.core.completion.CompletionEngine;
import com.npjava.core.completion.JdkIndex;
import com.npjava.core.jdk.JdkInstallation;
import com.npjava.core.jdk.JdkNotFoundException;
import com.npjava.core.project.JavaNames;
import com.npjava.core.search.FileSearch;
import com.npjava.core.settings.AppSettings;
import com.npjava.core.settings.DataDirs;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ComboBox;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The IDE window: menus, toolbar, project explorer, editor tabs, console/problems and status bar. */
final class MainWindow {

    private static final Pattern PUBLIC_TYPE = Pattern.compile("public\\s+(?:final\\s+|abstract\\s+)*(?:class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)");

    private final Stage stage;
    private final AppSettings settings;
    private final EditorArea editors = new EditorArea();
    private final TabPane bottomTabs = new TabPane();
    private final javafx.scene.layout.StackPane bottomHost = new javafx.scene.layout.StackPane();
    private static final double BOTTOM_BAR_HEIGHT = 38;
    private final javafx.beans.property.BooleanProperty bottomCollapsed = new javafx.beans.property.SimpleBooleanProperty(false);
    private final Button bottomToggle = new Button("\u2212");
    private double bottomDivider = 0.68;
    private final ConsolePane console = new ConsolePane();
    private final ProblemsPane problems = new ProblemsPane();
    private final ProjectExplorer explorer;
    private final FindBar findBar = new FindBar(() -> currentTab().orElse(null));
    private final Label statusLabel = new Label("Ready");
    private final Label caretLabel = new Label("");
    private final Label jdkLabel = new Label();
    private final ComboBox<JdkLocator.Located> jdkBox = new ComboBox<>();
    private final ComboBox<String> releaseBox = new ComboBox<>();
    private boolean jdkUpdating;
    private MenuBar menuBar;
    private boolean splashDone;
    private boolean jdksLoaded;
    private String jdkProblem;
    private JdkLocator.Located bundledJdk;
    private final List<JdkLocator.Located> addedJdks = new ArrayList<>();
    private final List<String> jdkPaths = new ArrayList<>();   // every folder the user added, also ones not usable right now
    private javafx.scene.layout.StackPane host;
    private final Button runBtn = new Button("\u25B6 Run");
    private final Button compileBtn = new Button("\u2699 Compile");
    private final Button stopBtn = new Button("\u25A0 Stop");
    private final List<MenuItem> buildItems = new ArrayList<>();
    /** Build menu items that work on the current file (Compile / Run Current File): only enabled while a .java file is open. */
    private final List<MenuItem> fileBuildItems = new ArrayList<>();
    private boolean buildBusy;
    private final MenuItem stopItem = new MenuItem("Stop");
    private final BuildController build;
    private final Scene scene;
    private final Tab consoleTab = new Tab("Console", console);
    private java.util.function.Supplier<Path> searchRoot = () -> null;   // set once the explorer exists
    private final SearchPane searchPane = new SearchPane(new SearchPane.Host() {
        @Override
        public Path root() {
            return searchRoot.get();
        }

        @Override
        public void open(FileSearch.Match match) {
            openMatch(match);
        }
    });
    private final Tab searchTab = new Tab("Search", searchPane);
    private final Tab problemsTab = new Tab("Problems", problems);
    private final TerminalPane terminal = new TerminalPane();
    private final Tab terminalTab = new Tab("Terminal", terminal);
    private SplitPane vertical;
    private SplitPane horizontal;
    private StayOpenItem darkMenuItem;
    private javafx.scene.control.ContextMenu fontPopup;
    private final ProjectSources projectSources;
    private boolean dark;
    private int fontSize;
    private org.fxmisc.richtext.CodeArea caretSource;
    private javafx.beans.value.ChangeListener<Number> caretListener;

    MainWindow(Stage stage, AppSettings settings) {
        this.stage = stage;
        this.settings = settings;
        this.dark = !"light".equals(settings.get("theme", "dark"));
        this.fontSize = Math.max(8, Math.min(40, settings.getInt("editor.fontSize", 14)));
        Fonts.setFamily(settings.get("editor.fontFamily", ""));
        EditorTab.setAutoSave(settings.getBool("editor.autosave", false));

        explorer = new ProjectExplorer(stage);
        projectSources = new ProjectSources(explorer::root);
        EditorTab.setRootSupplier(explorer::root);
        searchRoot = explorer::root;
        explorer.setOnOpen(this::openFile);
        explorer.setOnRenamed(this::fileRenamed);
        explorer.setOnDeleted(this::fileDeleted);
        explorer.setOnCollapse(this::onExplorerCollapse);
        problems.setOnNavigate(d -> {
            if (d.hasLocation()) {
                openFile(d.file());
                currentTab().ifPresent(t -> t.goToLine(d.line(), Math.max(1, d.column())));
            }
        });

        // Finding the JDK means starting javac, which is slow: it is done in the background (see detectJdksInBackground)
        // so the window does not wait for it.
        JdkLocator.Located located = null;
        jdkLabel.setText("Detecting JDK\u2026");
        build = new BuildController(new HostImpl(), console, problems, settings, null,
                "The JDK is still being detected. Please try again in a moment.");
        console.setFontSize(fontSize);
        console.installMenu(() -> build.stop(), stopItem.disableProperty(), () -> setBottomCollapsed(true));   // right click: Clear, Stop, Copy, Hide
        terminal.setOnHide(() -> setBottomCollapsed(true));   // right click in a terminal: Copy, Paste, New, Close, Hide
        terminal.setFontSize(fontSize);
        terminal.configure(() -> this.explorer.root(), null);
        terminal.setSettings(settings);
        CompletionPopup.setSources(projectSources);

        editors.setOnSelection(this::onTabSelected);
        consoleTab.setClosable(false);
        problemsTab.setClosable(false);
        terminalTab.setClosable(false);
        searchTab.setClosable(false);
        bottomTabs.getTabs().addAll(consoleTab, terminalTab, searchTab, problemsTab);
        // The shell is started the first time its tab is shown (by then the project folder is known).
        bottomTabs.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
            if (b == terminalTab) {
                Platform.runLater(terminal::ensureStarted);
            }
        });

        VBox editorBox = new VBox(editors, findBar);
        VBox.setVgrow(editors, Priority.ALWAYS);
        // The terminal's buttons sit in the tab row, on the right, and only while the Terminal tab is selected.
        javafx.scene.Node termControls = terminal.controls();
        termControls.visibleProperty().bind(terminalTab.selectedProperty().and(bottomCollapsed.not()));
        termControls.managedProperty().bind(termControls.visibleProperty());
        // at the right end of the tab row: "-" hides the panel (only the tab row stays at the bottom), the box shows it again
        bottomToggle.getStyleClass().add("pane-button");
        bottomToggle.setFocusTraversable(false);
        bottomToggle.setTooltip(new Tooltip("Hide panel"));
        bottomToggle.setOnAction(e -> setBottomCollapsed(!bottomCollapsed.get()));
        HBox bottomBar = new HBox(4, termControls, bottomToggle);
        bottomBar.setAlignment(Pos.CENTER_RIGHT);
        bottomBar.setPadding(new Insets(0, 6, 0, 0));
        bottomBar.setMinHeight(BOTTOM_BAR_HEIGHT);
        bottomBar.setPrefHeight(BOTTOM_BAR_HEIGHT);
        bottomBar.setMaxSize(HBox.USE_PREF_SIZE, BOTTOM_BAR_HEIGHT);
        bottomBar.setPickOnBounds(false);
        javafx.scene.layout.StackPane.setAlignment(bottomBar, Pos.TOP_RIGHT);
        // clicking a tab name while the panel is hidden shows it again
        bottomTabs.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> {
            if (bottomCollapsed.get() && bottomTabs.sceneToLocal(e.getSceneX(), e.getSceneY()).getY() < BOTTOM_BAR_HEIGHT) {
                setBottomCollapsed(false);
            }
        });
        bottomHost.getChildren().addAll(bottomTabs, bottomBar);
        vertical = new SplitPane(editorBox, bottomHost);
        vertical.setOrientation(Orientation.VERTICAL);
        vertical.setDividerPositions(0.68);
        horizontal = new SplitPane(explorer, vertical);
        horizontal.setDividerPositions(0.2);
        SplitPane.setResizableWithParent(explorer, false);

        BorderPane root = new BorderPane();
        root.setTop(new VBox(buildMenuBar(), buildToolBar(located)));
        root.setCenter(horizontal);
        root.setBottom(buildStatusBar());

        host = new javafx.scene.layout.StackPane(root);   // the start screen is laid over this
        scene = new Scene(host, settings.getInt("window.width", 1200), settings.getInt("window.height", 780));
        Themes.apply(scene, dark);
        stage.setScene(scene);
        stage.setTitle("NPJAVA");
        stage.setX(settings.getInt("window.x", 100));
        stage.setY(settings.getInt("window.y", 60));
        stage.setMaximized(settings.getBool("window.maximized", false));
        // several sizes of the rounded logo, so Windows picks a sharp one for the title bar, taskbar and dialogs
        for (String n : new String[]{"icon-16.png", "icon-24.png", "icon-32.png", "icon-48.png", "icon-64.png",
                "icon-128.png", "icon.png"}) {
            var url = MainWindow.class.getResource(n);
            if (url != null) {
                stage.getIcons().add(new Image(url.toExternalForm()));
            }
        }
        stage.setOnCloseRequest(e -> {
            if (!confirmCloseAll()) {
                e.consume();
                return;
            }
            saveSession();
            build.shutdown();
            terminal.shutdown();
            explorer.shutdown();
        });
        setBusy(false);
        restoreSession();
        if (editors.tabs().isEmpty()) {
            setStatus("Ctrl+N: new file   |   Ctrl+O: open file   |   Ctrl+Shift+O: open folder");
        }
    }

    void show() {
        // The start screen goes on before the window is shown, so the very first frame is already the start screen
        // (not the half-laid-out editor).
        Splash.play(host, scene, dark, () -> {
            splashDone = true;
            currentTab().ifPresent(EditorTab::focusEditor);
            reportJdkProblem();
        });
        stage.show();
        Platform.runLater(this::hookJdkMenu);
    }

    /** A click on "JDK" in the menu bar opens the JDK window directly instead of a drop-down. */
    private void hookJdkMenu() {
        for (javafx.scene.Node n : menuBar.lookupAll(".menu")) {
            if (n instanceof javafx.scene.control.Labeled l && "JDK".equals(l.getText())) {
                n.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> e.consume());
                n.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, e -> e.consume());
                n.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_CLICKED, e -> {
                    e.consume();
                    if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                        Platform.runLater(this::openJdkManager);
                    }
                });
                return;
            }
        }
    }

    private void reportJdkProblem() {
        if (jdksLoaded && splashDone && jdkBox.getValue() == null) {
            String msg = jdkProblem == null ? "" : "\n\n" + jdkProblem;
            jdkProblem = null;
            Dialogs.error(stage, "No JDK set up", "You can edit files, but compiling and running need a full JDK.\n\n"
                    + "Open the JDK menu (just before Help) and add the folder of a JDK." + msg);
        }
    }

    // ------------------------------------------------------------------ UI construction

    private static KeyCombination ctrl(KeyCode c) {
        return new KeyCodeCombination(c, KeyCombination.SHORTCUT_DOWN);
    }

    private static KeyCombination ctrlShift(KeyCode c) {
        return new KeyCodeCombination(c, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN);
    }

    /**
     * A normal menu entry. It is a plain JavaFX MenuItem, so a click closes the menu and its shortcut is drawn on the
     * right edge by JavaFX itself. The command runs after the menu has closed (runLater): a dialog does not open
     * underneath a menu that is still showing, and a focus change (Find, Go to Line ...) is not undone when the menu
     * gives the focus back to the editor.
     */
    private MenuItem item(String text, KeyCombination accel, Runnable action) {
        MenuItem mi = new MenuItem(text);
        if (accel instanceof KeyCodeCombination kcc) {
            mi.setAccelerator(Shortcut.of(kcc));
        } else if (accel != null) {
            mi.setAccelerator(accel);
        }
        mi.setOnAction(e -> Platform.runLater(action));
        return mi;
    }

    /** Like item(), but the shortcut is only shown (the editor handles the key itself), never registered. */
    private MenuItem shownItem(String text, String shortcutText, Runnable action) {
        MenuItem mi = new MenuItem(text);
        mi.setAccelerator(Shortcut.display(shortcutText));
        mi.setOnAction(e -> Platform.runLater(action));
        return mi;
    }

    private MenuBar buildMenuBar() {
        // Auto Save: saves a file one second after typing stops (files without a name yet are not saved)
        StayOpenItem autoSaveItem = new StayOpenItem("Auto Save", null, null);
        autoSaveItem.setSelected(settings.getBool("editor.autosave", false));
        autoSaveItem.setOnAction(e -> {
            boolean on = !autoSaveItem.isSelected();
            autoSaveItem.setSelected(on);
            settings.setBool("editor.autosave", on);
            EditorTab.setAutoSave(on);
        });
        Menu file = new Menu("_File");
        file.getItems().addAll(
                item("New File", ctrl(KeyCode.N), this::newFile),
                item("Open File\u2026", ctrl(KeyCode.O), this::openFileDialog),
                item("Open Folder\u2026", ctrlShift(KeyCode.O), this::openFolderDialog),
                new SeparatorMenuItem(),
                item("Save", ctrl(KeyCode.S), () -> currentTab().ifPresent(this::save)),
                item("Save As\u2026", ctrlShift(KeyCode.S), () -> currentTab().ifPresent(this::saveAs)),
                item("Save All", new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN), this::saveAll),
                autoSaveItem,
                new SeparatorMenuItem(),
                item("Close Tab", ctrl(KeyCode.W), () -> currentTab().ifPresent(this::closeTab)),
                shownItem("Exit", "Alt+F4", () -> stage.fireEvent(new javafx.stage.WindowEvent(stage, javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST))));

        Menu edit = new Menu("_Edit");
        edit.getItems().addAll(
                shownItem("Undo", "Ctrl+Z", () -> currentTab().ifPresent(t -> t.area().undo())),
                shownItem("Redo", "Ctrl+Y", () -> currentTab().ifPresent(t -> t.area().redo())),
                new SeparatorMenuItem(),
                item("Find\u2026", ctrl(KeyCode.F), () -> findBar.open(false)),
                item("Replace\u2026", ctrl(KeyCode.H), () -> findBar.open(true)),
                item("Find Next", new KeyCodeCombination(KeyCode.F3), () -> findBar.findNext(true)),
                item("Find in Files\u2026", new KeyCodeCombination(KeyCode.F, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN), this::showSearch),
                item("Go to Line\u2026", ctrl(KeyCode.G), this::goToLine),
                new SeparatorMenuItem(),
                item("Format Code", new KeyCodeCombination(KeyCode.L, KeyCombination.SHORTCUT_DOWN, KeyCombination.ALT_DOWN), () -> currentTab().ifPresent(EditorTab::format)),
                item("Toggle Line Comment", ctrl(KeyCode.SLASH), () -> currentTab().ifPresent(EditorTab::toggleComment)),
                shownItem("Complete Word", "Ctrl+Space", () -> currentTab().ifPresent(EditorTab::completeWord)));

        Menu buildMenu = new Menu("_Build");
        MenuItem compile = item("Compile Current File", new KeyCodeCombination(KeyCode.F9), () -> build.compile(BuildController.Scope.FILE));
        MenuItem run = item("Run Current File", new KeyCodeCombination(KeyCode.F5), () -> build.run(BuildController.Scope.FILE));
        MenuItem compileAll = item("Compile Project", new KeyCodeCombination(KeyCode.F9, KeyCombination.SHIFT_DOWN), () -> build.compile(BuildController.Scope.PROJECT));
        MenuItem runAll = item("Run Project\u2026", new KeyCodeCombination(KeyCode.F5, KeyCombination.SHIFT_DOWN), () -> build.run(BuildController.Scope.PROJECT));
        buildItems.addAll(List.of(compile, run, compileAll, runAll));
        fileBuildItems.addAll(List.of(compile, run));
        stopItem.setAccelerator(Shortcut.of(new KeyCodeCombination(KeyCode.F2, KeyCombination.SHORTCUT_DOWN)));
        stopItem.setOnAction(e -> build.stop());
        buildMenu.getItems().addAll(run, compile, new SeparatorMenuItem(), runAll, compileAll, new SeparatorMenuItem(), stopItem,
                new SeparatorMenuItem(), item("Build Options\u2026", null, this::buildOptions));

        Menu view = new Menu("_View");
        StayOpenItem darkItem = darkMenuItem = new StayOpenItem("Dark Theme", null, null);
        darkItem.setSelected(dark);
        darkItem.setOnAction(e -> setTheme(!dark));
        view.getItems().addAll(darkItem,
                buildCodeFontEntry(),
                stayOpen("Increase Font", ctrl(KeyCode.EQUALS), () -> changeFont(1)),
                stayOpen("Decrease Font", ctrl(KeyCode.MINUS), () -> changeFont(-1)),
                new SeparatorMenuItem(),
                item("Split Editor Right", ctrl(KeyCode.BACK_SLASH), () -> editors.splitRight(currentTab().orElse(null))),
                item("Split Editor Down", null, () -> editors.splitDown(currentTab().orElse(null))),
                item("Move Tab to Other Split", null, () -> currentTab().ifPresent(editors::moveToOther)),
                item("Switch Side by Side / Stacked", null, editors::toggleOrientation),
                item("Close Split", null, editors::unsplit),
                new SeparatorMenuItem(),
                item("Show Console", ctrl(KeyCode.BACK_QUOTE), this::showConsole),
                item("Show Terminal", ctrlShift(KeyCode.BACK_QUOTE), this::showTerminal),
                item("Show Problems", null, this::showProblems),
                item("Refresh Explorer", null, explorer::refresh));

        // A mouse click on "JDK" opens the JDK window straight away (see hookJdkMenu). The drop-down with one entry is
        // for the keyboard (Alt, arrows, Enter) and for when the mouse only passes over "JDK" while another menu is
        // open: that must never pop up a window by itself.
        Menu jdkMenu = new Menu("JDK");
        jdkMenu.getItems().add(item("JDK Manager\u2026", null, this::openJdkManager));

        Menu help = new Menu("_Help");
        help.getItems().add(item("About NPJAVA", null, this::about));
        // a menu is a separate pop-up window: make sure it always has the current theme when it opens
        for (Menu m : List.of(file, edit, buildMenu, view, jdkMenu, help)) {
            m.setOnShown(e -> Platform.runLater(this::syncPopupTheme));
        }
        view.setOnHidden(e -> {
            if (fontPopup != null) {
                fontPopup.hide();
            }
        });
        menuBar = new MenuBar(file, edit, buildMenu, view, jdkMenu, help);
        return menuBar;
    }

    private ToolBar buildToolBar(JdkLocator.Located located) {
        runBtn.getStyleClass().add("run-button");
        runBtn.setOnAction(e -> build.run(BuildController.Scope.FILE));
        runBtn.setTooltip(new Tooltip("Compile and run the current file (F5)"));
        compileBtn.setOnAction(e -> build.compile(BuildController.Scope.FILE));
        compileBtn.setTooltip(new Tooltip("Compile the current file with javac (F9)"));
        stopBtn.setOnAction(e -> build.stop());
        stopBtn.setTooltip(new Tooltip("Stop the running program (Ctrl+F2)"));

        // JDK chooser: the bundled JDK first; installed JDKs (21, 25, ...) are found in the background.
        jdkBox.setTooltip(new Tooltip("JDK used to compile and run (bundled, or any JDK installed on this PC)"));
        jdkBox.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(JdkLocator.Located l) {
                return l == null ? "" : l.describe();
            }
            @Override public JdkLocator.Located fromString(String x) {
                return null;
            }
        });
        if (located != null) {
            jdkBox.getItems().add(located);
            jdkBox.setValue(located);
        }
        jdkBox.setOnAction(e -> onJdkChosen(jdkBox.getValue()));

        releaseBox.getItems().add("JDK default");
        releaseBox.setValue("JDK default");
        releaseBox.setOnAction(e -> {
            if (!jdkUpdating && releaseBox.getValue() != null) {
                settings.set("build.release", "JDK default".equals(releaseBox.getValue()) ? "" : releaseBox.getValue());
            }
        });
        releaseBox.setTooltip(new Tooltip("Java language level (javac --release). Choose one to check that your code also works on that Java version."));
        refreshReleaseList(located);
        jdkPaths.addAll(settings.getList("jdk.paths"));
        detectJdksInBackground();

        TextField args = new TextField(settings.get("run.args", ""));
        args.setPromptText("program arguments");
        args.setPrefColumnCount(18);
        args.textProperty().addListener((o, a, b) -> settings.set("run.args", b));
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return new ToolBar(runBtn, compileBtn, stopBtn,
                new javafx.scene.control.Separator(Orientation.VERTICAL), new Label("JDK:"), jdkBox, new Label("Release:"), releaseBox, new Label("Args:"), args, spacer);
    }

    /** Fills the Release list with what the selected JDK's javac supports (e.g. 8..25 for JDK 25). */
    private void refreshReleaseList(JdkLocator.Located jdk) {
        jdkUpdating = true;
        try {
            String wanted = settings.get("build.release", "");
            releaseBox.getItems().setAll("JDK default");
            if (jdk != null) {
                for (int r : jdk.jdk().supportedReleases()) {
                    releaseBox.getItems().add(String.valueOf(r));
                }
            }
            boolean ok = !wanted.isEmpty() && releaseBox.getItems().contains(wanted);
            releaseBox.setValue(ok ? wanted : "JDK default");
            if (!wanted.isEmpty() && !ok) {
                settings.set("build.release", "");
            }
        } finally {
            jdkUpdating = false;
        }
    }

    private void onJdkChosen(JdkLocator.Located chosen) {
        if (jdkUpdating || chosen == null) {
            return;
        }
        useJdk(chosen);
    }

    // ------------------------------------------------------------------ settings, search, auto save

    private final java.util.concurrent.ExecutorService indexer = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "npjava-jdk-index");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private Path indexedJdk;

    /** Reads the complete class list of the JDK in use (cached on disk) so every JDK class can be suggested. */
    private void loadJdkIndex(JdkLocator.Located jdk) {
        Path home = jdk.jdk().home();
        if (home.equals(indexedJdk)) {
            return;
        }
        indexedJdk = home;
        indexer.execute(() -> CompletionEngine.installJdkIndex(JdkIndex.loadOrBuild(home, DataDirs.dataDir().resolve("cache"))));
    }

    private void showSearch() {
        ensureBottomVisible();
        bottomTabs.getSelectionModel().select(searchTab);
        String selected = currentTab().map(EditorTab::selectedText).orElse("");
        searchPane.focus(selected);
    }

    private void openMatch(FileSearch.Match m) {
        openFile(m.file());
        Path wanted = m.file().toAbsolutePath().normalize();
        for (EditorTab t : editorTabs()) {
            if (t.path() != null && wanted.equals(t.path().toAbsolutePath().normalize())) {
                editors.select(t);
                Platform.runLater(() -> t.goToMatch(m.line(), m.column(), m.matchLength()));
                return;
            }
        }
    }

    /**
     * Right click in the code. With a selection: Copy, Cut, Paste, then Run, Compile, Format Code, Open in Split.
     * Without a selection (Copy / Cut make no sense): Run, Compile, Paste, then Format Code, Open in Split.
     */
    private javafx.scene.control.ContextMenu buildEditorMenu(EditorTab t) {
        MenuItem copy = new MenuItem("Copy");
        copy.setOnAction(e -> t.copy());
        MenuItem cut = new MenuItem("Cut");
        cut.setOnAction(e -> t.cut());
        MenuItem pasteTop = new MenuItem("Paste");
        pasteTop.setOnAction(e -> t.paste());
        MenuItem pasteAfterRun = new MenuItem("Paste");   // the same command, shown after Run / Compile when nothing is selected
        pasteAfterRun.setOnAction(e -> t.paste());
        MenuItem run = new MenuItem("Run");
        run.setOnAction(e -> {
            editors.select(t);
            build.run(BuildController.Scope.FILE);
        });
        run.disableProperty().bind(runBtn.disableProperty());
        MenuItem compile = new MenuItem("Compile");
        compile.setOnAction(e -> {
            editors.select(t);
            build.compile(BuildController.Scope.FILE);
        });
        compile.disableProperty().bind(compileBtn.disableProperty());
        MenuItem format = new MenuItem("Format Code");
        format.setOnAction(e -> t.format());
        MenuItem split = new MenuItem("Open in Split");
        split.setOnAction(e -> editors.splitRight(t));
        copy.setAccelerator(Shortcut.display("Ctrl+C"));
        cut.setAccelerator(Shortcut.display("Ctrl+X"));
        pasteTop.setAccelerator(Shortcut.display("Ctrl+V"));
        pasteAfterRun.setAccelerator(Shortcut.display("Ctrl+V"));
        run.setAccelerator(Shortcut.display("F5"));
        compile.setAccelerator(Shortcut.display("F9"));
        format.setAccelerator(Shortcut.display("Ctrl+Alt+L"));
        split.setAccelerator(Shortcut.display("Ctrl+\\"));
        SeparatorMenuItem sepClipboard = new SeparatorMenuItem();
        SeparatorMenuItem sepAfterPaste = new SeparatorMenuItem();
        javafx.scene.control.ContextMenu menu = new javafx.scene.control.ContextMenu(copy, cut, pasteTop, sepClipboard,
                run, compile, pasteAfterRun, sepAfterPaste, format, split);
        menu.setOnShowing(e -> {
            boolean selected = t.hasSelection();
            copy.setVisible(selected);
            cut.setVisible(selected);
            pasteTop.setVisible(selected);
            sepClipboard.setVisible(selected);
            pasteAfterRun.setVisible(!selected);
            sepAfterPaste.setVisible(!selected);
        });
        menu.getStyleClass().add("compact-menu");
        return menu;
    }

    private void autoSave(EditorTab t) {
        try {
            t.save();
        } catch (IOException e) {
            setStatus("Auto save failed: " + e.getMessage());
        }
    }

    private void applyFonts() {
        editorTabs().forEach(t -> t.setFontSize(fontSize));
        console.setFontSize(fontSize);
        terminal.setFontSize(fontSize);
    }

    /**
     * View > Code Font: the fonts for the editor, the console and the terminal; the one in use is ticked. The list opens
     * only when the entry is clicked (not when the mouse is just over it) and stays open while fonts are picked.
     */
    private StayOpenItem buildCodeFontEntry() {
        Fonts.loadAllBundled();   // so every name in the list can be drawn in its own font
        String current = settings.get("editor.fontFamily", "");
        List<String> names = new ArrayList<>();
        names.add("");   // the default font of the theme
        names.addAll(Fonts.CODING);
        if (!current.isEmpty() && !names.contains(current)) {
            names.add(current);
        }
        fontPopup = new javafx.scene.control.ContextMenu();
        List<StayOpenItem> fontItems = new ArrayList<>();
        for (String name : names) {
            boolean isDefault = name.isEmpty();
            boolean installed = isDefault || Fonts.isInstalled(name);
            StayOpenItem mi = new StayOpenItem(isDefault ? "Default" : installed ? name : name + "   (not installed)", null, null);
            mi.setSelected(name.equals(current));
            mi.setDisable(!installed);
            if (installed && !isDefault) {
                mi.setLabelStyle("-fx-font-family: '" + name + "';");
            }
            mi.setOnAction(e -> {
                fontItems.forEach(f -> f.setSelected(f == mi));
                settings.set("editor.fontFamily", name);
                Fonts.setFamily(name);
                applyFonts();
            });
            fontItems.add(mi);
            fontPopup.getItems().add(mi);
        }
        StayOpenItem entry = new StayOpenItem("Code Font", null, null);
        entry.setMark("\u25B8");
        entry.setOnAction(e -> {
            if (fontPopup.isShowing()) {
                fontPopup.hide();
                return;
            }
            javafx.scene.Node n = entry.rowNode();
            javafx.geometry.Bounds b = n.localToScreen(n.getBoundsInLocal());
            if (b == null || n.getScene() == null || n.getScene().getWindow() == null) {
                return;
            }
            Window menuWindow = n.getScene().getWindow();   // the View menu itself: the list goes next to it, never on top of it
            fontPopup.show(n, menuWindow.getX() + menuWindow.getWidth() - 6, b.getMinY() - 6);
            Platform.runLater(this::syncPopupTheme);
        });
        return entry;
    }

    /** A View menu entry that does its job but leaves the menu open, so it can be clicked again (e.g. Increase Font). */
    private static StayOpenItem stayOpen(String text, KeyCombination accel, Runnable action) {
        return new StayOpenItem(text, accel, action);
    }

    /**
     * A menu entry that does not close the menu when it is clicked. A plain MenuItem always closes the menu, a
     * CustomMenuItem with hideOnClick off does not. Only used where the entry is meant to be clicked again and again
     * (Dark Theme, Code Font, Increase / Decrease Font, Auto Save); every other entry is a normal MenuItem (see item()).
     * A tick on the right shows the entry is switched on; a shortcut (if any) is shown on the right edge, where the
     * shortcuts of the normal entries are.
     */
    private static final class StayOpenItem extends CustomMenuItem {
        private final Label text = new Label();
        private final Label tick = new Label();
        private boolean selected;
        private final HBox row;

        /** @param accel a real shortcut (registered with the window), or null */
        StayOpenItem(String name, KeyCombination accel, Runnable action) {
            text.setText(name);
            Region spacer = new Region();
            spacer.setMinWidth(28);
            HBox.setHgrow(spacer, Priority.ALWAYS);
            row = new HBox(text, spacer);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setMaxWidth(Double.MAX_VALUE);
            // JavaFX gives custom menu content only its preferred width; make the row as wide as the menu entry it sits
            // in, so the spacer pushes the shortcut / tick to the right edge
            row.parentProperty().addListener((obs, oldParent, parent) -> {
                row.minWidthProperty().unbind();
                if (parent instanceof Region box) {
                    row.minWidthProperty().bind(javafx.beans.binding.Bindings.createDoubleBinding(
                            () -> Math.max(0, box.getWidth() - box.snappedLeftInset() - box.snappedRightInset()),
                            box.widthProperty(), box.paddingProperty(), box.insetsProperty()));
                } else {
                    row.setMinWidth(Region.USE_COMPUTED_SIZE);
                }
            });
            if (accel != null) {
                KeyCombination shown = accel instanceof KeyCodeCombination kcc ? Shortcut.of(kcc) : accel;
                setAccelerator(shown);
                Label acc = new Label(shown.getDisplayText());
                acc.getStyleClass().add("accelerator-text");
                acc.setMinWidth(Region.USE_PREF_SIZE);
                row.getChildren().add(acc);
            }
            setContent(row);
            setHideOnClick(false);
            if (action != null) {
                setOnAction(e -> action.run());
            }
        }

        boolean isSelected() {
            return selected;
        }

        void setSelected(boolean on) {
            selected = on;
            showMark(on ? "\u2713" : "");
        }

        void setLabelStyle(String css) {
            text.setStyle(css);
        }

        /** Replaces the tick with another mark (the arrow of an entry that opens a list). */
        void setMark(String mark) {
            showMark(mark);
        }

        /** The mark column exists only on entries that use it, and has a fixed width so the menu does not change size when a tick appears. */
        private void showMark(String mark) {
            if (!row.getChildren().contains(tick)) {
                tick.setMinWidth(18);
                tick.setAlignment(Pos.CENTER_RIGHT);
                row.getChildren().add(tick);
            }
            tick.setText(mark);
        }

        javafx.scene.Node rowNode() {
            return row;
        }
    }

    // ------------------------------------------------------------------ JDKs: the bundled one + the ones the user added

    /**
     * Finds the bundled JDK (it ships with the app) and checks the JDK folders the user added earlier, off the UI
     * thread because both start javac. The PC is NOT searched for JDKs: only what the user adds in the JDK menu counts.
     */
    private void detectJdksInBackground() {
        List<String> saved = new ArrayList<>(jdkPaths);
        Thread t = new Thread(() -> {
            JdkLocator.Located bundled = null;
            String error = null;
            try {
                bundled = JdkLocator.locate();
            } catch (JdkNotFoundException e) {
                error = e.getMessage();
            }
            final JdkLocator.Located b = bundled;
            final String err = error;
            Platform.runLater(() -> applyBundledJdk(b, err));
            List<JdkLocator.Located> added = new ArrayList<>();
            for (String path : saved) {
                try {
                    added.add(JdkLocator.custom(JdkInstallation.validate(Path.of(path))));
                } catch (JdkNotFoundException | java.nio.file.InvalidPathException e) {
                    // folder is gone or no longer a JDK: it stays in the saved list but is not offered
                }
            }
            Platform.runLater(() -> applySavedJdks(added));
        }, "npjava-jdk-detect");
        t.setDaemon(true);
        t.start();
    }

    private void applyBundledJdk(JdkLocator.Located bundled, String error) {
        bundledJdk = bundled;
        if (bundled == null) {
            jdkLabel.setText("No JDK");
            jdkProblem = error;
            return;
        }
        jdkUpdating = true;
        try {
            jdkBox.getItems().setAll(bundled);
            jdkBox.setValue(bundled);
        } finally {
            jdkUpdating = false;
        }
        useJdk(bundled);
    }

    private void applySavedJdks(List<JdkLocator.Located> added) {
        jdkUpdating = true;
        try {
            for (JdkLocator.Located l : added) {
                addedJdks.add(l);
                jdkBox.getItems().add(l);
            }
        } finally {
            jdkUpdating = false;
        }
        // use the JDK chosen last time (if it is still there)
        String last = settings.get("jdk.home", "");
        for (JdkLocator.Located l : jdkBox.getItems()) {
            if (!last.isEmpty() && l.jdk().home().toString().equals(last) && !l.equals(jdkBox.getValue())) {
                jdkUpdating = true;
                try {
                    jdkBox.setValue(l);
                } finally {
                    jdkUpdating = false;
                }
                useJdk(l);
                break;
            }
        }
        if (jdkBox.getValue() == null && !jdkBox.getItems().isEmpty()) {
            JdkLocator.Located first = jdkBox.getItems().get(0);
            jdkUpdating = true;
            try {
                jdkBox.setValue(first);
            } finally {
                jdkUpdating = false;
            }
            useJdk(first);
        }
        if (jdkBox.getValue() == null) {
            build.setJdkError("No JDK is set up yet. Open the JDK menu (before Help) and add the folder of a JDK.");
        }
        jdksLoaded = true;
        reportJdkProblem();
    }

    /** Makes {@code jdk} the one used for compiling, running and new terminals. */
    private void useJdk(JdkLocator.Located jdk) {
        loadJdkIndex(jdk);
        build.setJdk(jdk);
        build.setJdkError(null);
        jdkProblem = null;
        jdkLabel.setText(jdk.describe());
        terminal.configure(() -> this.explorer.root(), jdk.jdk().home());
        settings.set("jdk.home", jdk.jdk().home().toString());
        refreshReleaseList(jdk);
    }

    /** The JDK menu: add and remove JDK folders. */
    private void openJdkManager() {
        JdkManagerDialog.show(stage, new JdkManagerDialog.Host() {
            @Override
            public List<JdkLocator.Located> jdks() {
                List<JdkLocator.Located> all = new ArrayList<>();
                if (bundledJdk != null) {
                    all.add(bundledJdk);
                }
                all.addAll(addedJdks);
                return all;
            }

            @Override
            public void added(JdkLocator.Located jdk) {
                addedJdks.add(jdk);
                String path = jdk.jdk().home().toString();
                if (!jdkPaths.contains(path)) {
                    jdkPaths.add(path);
                }
                settings.setList("jdk.paths", jdkPaths);
                jdkUpdating = true;
                try {
                    jdkBox.getItems().add(jdk);
                } finally {
                    jdkUpdating = false;
                }
                if (jdkBox.getValue() == null) {
                    // nothing was usable before: the first added JDK is used right away
                    jdkUpdating = true;
                    try {
                        jdkBox.setValue(jdk);
                    } finally {
                        jdkUpdating = false;
                    }
                    useJdk(jdk);
                }
            }

            @Override
            public void removed(JdkLocator.Located jdk) {
                addedJdks.remove(jdk);
                jdkPaths.remove(jdk.jdk().home().toString());
                settings.setList("jdk.paths", jdkPaths);
                boolean wasUsed = jdk.equals(jdkBox.getValue());
                jdkUpdating = true;
                try {
                    jdkBox.getItems().remove(jdk);
                    if (wasUsed) {
                        jdkBox.setValue(null);
                    }
                } finally {
                    jdkUpdating = false;
                }
                if (wasUsed) {
                    JdkLocator.Located next = bundledJdk != null ? bundledJdk : jdkBox.getItems().isEmpty() ? null : jdkBox.getItems().get(0);
                    if (next != null) {
                        jdkUpdating = true;
                        try {
                            jdkBox.setValue(next);
                        } finally {
                            jdkUpdating = false;
                        }
                        useJdk(next);
                    } else {
                        build.setJdk(null);
                        build.setJdkError("No JDK is set up yet. Open the JDK menu (before Help) and add the folder of a JDK.");
                        jdkLabel.setText("No JDK");
                        refreshReleaseList(null);
                    }
                }
            }
        });
    }

    private HBox buildStatusBar() {
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label spaces = new Label("Spaces: 4");
        Label encoding = new Label("UTF-8");
        Label language = new Label("Java");
        for (Label l : List.of(statusLabel, caretLabel, spaces, encoding, language, jdkLabel)) {
            l.getStyleClass().add("status-item");
        }
        HBox bar = new HBox(18, statusLabel, spacer, caretLabel, spaces, encoding, language, jdkLabel);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("status-bar");
        return bar;
    }

    private double explorerDivider = 0.2;

    private void onExplorerCollapse(boolean collapsed) {
        if (collapsed) {
            explorerDivider = horizontal.getDividerPositions().length > 0 ? horizontal.getDividerPositions()[0] : 0.2;
            explorer.setMinWidth(34);
            explorer.setPrefWidth(34);
            explorer.setMaxWidth(34);
            Platform.runLater(() -> horizontal.setDividerPositions(Math.min(0.2, 34.0 / Math.max(200, horizontal.getWidth()))));
        } else {
            explorer.setMinWidth(javafx.scene.layout.Region.USE_COMPUTED_SIZE);
            explorer.setPrefWidth(javafx.scene.layout.Region.USE_COMPUTED_SIZE);
            explorer.setMaxWidth(javafx.scene.layout.Region.USE_COMPUTED_SIZE);
            Platform.runLater(() -> horizontal.setDividerPositions(Math.max(0.12, explorerDivider)));
        }
    }

    /** Hides the panel (Console / Terminal / Search / Problems) so that only its tab row stays at the bottom, or shows it again. */
    private void setBottomCollapsed(boolean collapsed) {
        if (collapsed == bottomCollapsed.get()) {
            return;
        }
        boolean inWindow = vertical.getItems().contains(bottomHost);
        if (collapsed && !inWindow) {
            return;
        }
        bottomCollapsed.set(collapsed);
        bottomToggle.setText(collapsed ? "\u25A1" : "\u2212");
        bottomToggle.getTooltip().setText(collapsed ? "Show panel" : "Hide panel");
        if (collapsed) {
            double[] pos = vertical.getDividerPositions();
            if (pos.length > 0) {
                bottomDivider = pos[0];
            }
            bottomHost.setMinHeight(BOTTOM_BAR_HEIGHT);
            bottomHost.setPrefHeight(BOTTOM_BAR_HEIGHT);
            bottomHost.setMaxHeight(BOTTOM_BAR_HEIGHT);
            Platform.runLater(() -> vertical.setDividerPositions(1.0));   // the panel keeps just its own height
        } else {
            bottomHost.setMinHeight(javafx.scene.layout.Region.USE_COMPUTED_SIZE);
            bottomHost.setPrefHeight(javafx.scene.layout.Region.USE_COMPUTED_SIZE);
            bottomHost.setMaxHeight(javafx.scene.layout.Region.USE_COMPUTED_SIZE);
            if (inWindow) {
                Platform.runLater(() -> vertical.setDividerPositions(Math.min(0.9, bottomDivider)));
            }
        }
    }

    private void ensureBottomVisible() {
        setBottomCollapsed(false);
        if (!vertical.getItems().contains(bottomHost)) {
            vertical.getItems().add(bottomHost);
            vertical.setDividerPositions(0.68);
        }
    }

    // ------------------------------------------------------------------ tabs and files

    Optional<EditorTab> currentTab() {
        return editors.current();
    }

    private List<EditorTab> editorTabs() {
        return editors.tabs();
    }

    private void onTabSelected() {
        updateFileBuildState();
        if (caretSource != null && caretListener != null) {
            caretSource.caretPositionProperty().removeListener(caretListener);
        }
        caretSource = null;
        Optional<EditorTab> t = currentTab();
        if (t.isEmpty()) {
            caretLabel.setText("");
            stage.setTitle("NPJAVA");
            return;
        }
        var area = t.get().area();
        caretListener = (o, a, b) -> caretLabel.setText("Ln " + (area.getCurrentParagraph() + 1) + ", Col " + (area.getCaretColumn() + 1));
        area.caretPositionProperty().addListener(caretListener);
        caretSource = area;
        caretListener.changed(null, 0, 0);
        stage.setTitle("NPJAVA \u2014 " + t.get().displayName());
    }

    private void addTab(EditorTab t) {
        t.setOnCloseRequest(e -> {
            if (!confirmClose(t)) {
                e.consume();
            }
        });
        t.setCloseAction(() -> closeTab(t));
        t.setAutoSaveAction(() -> autoSave(t));
        t.setEditorMenu(buildEditorMenu(t));   // closing and moving between split groups are explicit, so no onClosed hook
        editors.add(t);
        Platform.runLater(t::focusEditor);
    }

    /** Asks for a file name (a dotted name creates package folders), creates the file on disk and opens it. */
    private void newFile() {
        Path base = explorer.root();
        if (base == null) {
            String last = settings.get("lastDir", System.getProperty("user.home"));
            base = Files.isDirectory(Path.of(last)) ? Path.of(last) : Path.of(System.getProperty("user.home"));
        }
        NewFileDialog.show(stage, base).ifPresent(r -> {
            try {
                Files.createDirectories(r.file().getParent());
                Files.writeString(r.file(), JavaNames.newClassSource(r.packageName(), r.className()),
                        java.nio.charset.StandardCharsets.UTF_8);
            } catch (IOException e) {
                Dialogs.error(stage, "Could not create file", e.getMessage());
                return;
            }
            settings.set("lastDir", r.base().toString());
            if (explorer.root() == null) {
                explorer.setRoot(r.base());
            } else {
                explorer.refresh();
            }
            openFile(r.file());
            setStatus("Created " + r.file());
        });
    }

    private void openFileDialog() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Open File");
        fc.getExtensionFilters().addAll(new FileChooser.ExtensionFilter("Java source", "*.java"), new FileChooser.ExtensionFilter("All files", "*.*"));
        initialDir(fc);
        var f = fc.showOpenMultipleDialog(stage);
        if (f != null) {
            f.forEach(x -> openFile(x.toPath()));
        }
    }

    private void initialDir(FileChooser fc) {
        Path last = Path.of(settings.get("lastDir", System.getProperty("user.home")));
        if (Files.isDirectory(last)) {
            fc.setInitialDirectory(last.toFile());
        }
    }

    private void openFolderDialog() {
        DirectoryChooser dc = new DirectoryChooser();
        dc.setTitle("Open Folder");
        Path last = Path.of(settings.get("lastDir", System.getProperty("user.home")));
        if (Files.isDirectory(last)) {
            dc.setInitialDirectory(last.toFile());
        }
        var d = dc.showDialog(stage);
        if (d != null) {
            openFolder(d.toPath());
        }
    }

    private void openFolder(Path dir) {
        explorer.setRoot(dir);
        settings.set("lastDir", dir.toString());
    }

    void openFile(Path file) {
        Path norm = file.toAbsolutePath().normalize();
        if (norm.getFileName() != null && norm.getFileName().toString().toLowerCase().endsWith(".class")) {
            setStatus(norm.getFileName() + " is a compiled class file and cannot be edited.");
            return;
        }
        for (EditorTab t : editorTabs()) {
            if (t.path() != null && t.path().equals(norm)) {
                editors.select(t);
                return;
            }
        }
        try {
            addTab(EditorTab.open(norm, fontSize));
            if (norm.getParent() != null) {
                settings.set("lastDir", norm.getParent().toString());
            }
            if (explorer.root() == null) {
                explorer.setRoot(norm.getParent());
            }
        } catch (IOException e) {
            Dialogs.error(stage, "Could not open file", e.getMessage());
        }
    }

    private boolean save(EditorTab t) {
        if (t.isUntitled()) {
            return saveAs(t);
        }
        try {
            t.save();
            setStatus("Saved " + t.displayName());
            return true;
        } catch (IOException e) {
            Dialogs.error(stage, "Could not save", e.getMessage());
            return false;
        }
    }

    private boolean saveAs(EditorTab t) {
        FileChooser fc = new FileChooser();
        fc.setTitle("Save As");
        initialDir(fc);
        if (explorer.root() != null) {
            fc.setInitialDirectory(explorer.root().toFile());
        }
        Matcher m = PUBLIC_TYPE.matcher(t.text());
        fc.setInitialFileName(t.isUntitled() ? (m.find() ? m.group(1) : "Main") + ".java" : t.displayName());
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Java source", "*.java"));
        var f = fc.showSaveDialog(stage);
        if (f == null) {
            return false;
        }
        Path target = f.toPath();
        if (!target.getFileName().toString().contains(".")) {
            target = target.resolveSibling(target.getFileName() + ".java");
        }
        try {
            t.saveTo(target.toAbsolutePath().normalize());
            settings.set("lastDir", target.toAbsolutePath().getParent().toString());
            if (explorer.root() == null) {
                explorer.setRoot(target.toAbsolutePath().getParent());
            } else {
                explorer.refresh();
            }
            onTabSelected();
            setStatus("Saved " + t.displayName());
            return true;
        } catch (IOException e) {
            Dialogs.error(stage, "Could not save", e.getMessage());
            return false;
        }
    }

    private boolean saveAll() {
        for (EditorTab t : editorTabs()) {
            if (t.isDirty() && !t.isUntitled() && !save(t)) {
                return false;
            }
        }
        return true;
    }

    private boolean confirmClose(EditorTab t) {
        if (!t.isDirty()) {
            return true;
        }
        editors.select(t);
        return switch (Dialogs.askSave(stage, t.displayName())) {
            case SAVE -> save(t);
            case DISCARD -> true;
            case CANCEL -> false;
        };
    }

    private void closeTab(EditorTab t) {
        if (confirmClose(t)) {
            editors.remove(t);
            t.dispose();
        }
    }

    private boolean confirmCloseAll() {
        for (EditorTab t : editorTabs()) {
            if (!confirmClose(t)) {
                return false;
            }
        }
        return true;
    }

    private void fileRenamed(Path from, Path to) {
        for (EditorTab t : editorTabs()) {
            if (t.path() != null && t.path().startsWith(from)) {
                t.pathChanged(to.resolve(from.relativize(t.path())).normalize());
            }
        }
        onTabSelected();
    }

    private void fileDeleted(Path gone) {
        for (EditorTab t : editorTabs()) {
            if (t.path() != null && t.path().startsWith(gone)) {
                editors.remove(t);
                t.dispose();
            }
        }
    }

    private void goToLine() {
        currentTab().ifPresent(t -> Dialogs.input(stage, "Go to Line", "Line number:", "").ifPresent(s -> {
            try {
                t.goToLine(Integer.parseInt(s.strip()), 1);
            } catch (NumberFormatException e) {
                Dialogs.error(stage, "Go to Line", "'" + s + "' is not a number.");
            }
        }));
    }

    // ------------------------------------------------------------------ settings / theme / dialogs

    private void setTheme(boolean darkTheme) {
        dark = darkTheme;
        Themes.apply(scene, dark);
        settings.set("theme", dark ? "dark" : "light");
        terminal.refreshTheme();
        if (darkMenuItem != null) {
            darkMenuItem.setSelected(dark);
        }
        // open menus (View stays open on click) change colour straight away
        syncPopupTheme();
        Platform.runLater(this::syncPopupTheme);
    }

    /**
     * Menus and sub-menus are separate pop-up windows with their own scene, so they do not always pick up a new theme
     * by themselves (an open menu kept the old colours, and font names turned invisible after switching to light).
     * This gives every menu pop-up the style sheets of the main window and forces a fresh CSS pass.
     */
    private void syncPopupTheme() {
        List<String> sheets = new ArrayList<>(scene.getStylesheets());
        for (Window w : new ArrayList<>(Window.getWindows())) {
            if (w instanceof javafx.scene.control.ContextMenu && w.getScene() != null) {
                if (!w.getScene().getStylesheets().equals(sheets)) {
                    w.getScene().getStylesheets().setAll(sheets);
                }
                if (w.getScene().getRoot() != null) {
                    w.getScene().getRoot().applyCss();
                }
            }
        }
    }

    private void changeFont(int delta) {
        fontSize = Math.max(8, Math.min(40, fontSize + delta));
        editorTabs().forEach(t -> t.setFontSize(fontSize));
        console.setFontSize(fontSize);
        terminal.setFontSize(fontSize);
        settings.setInt("editor.fontSize", fontSize);
    }

    private void buildOptions() {
        Optional<String> cp = Dialogs.input(stage, "Build Options",
                "Extra classpath entries (jars or folders, separated by ';').\nJars in <project>/lib are added automatically.",
                settings.get("build.classpath", ""));
        cp.ifPresent(v -> settings.set("build.classpath", v));
        if (cp.isEmpty() && !settings.get("build.classpath", "").isEmpty()
                && Dialogs.confirm(stage, "Build Options", "Clear the saved extra classpath?", "Clear")) {
            settings.set("build.classpath", "");
        }
    }

    private void about() {
        Dialogs.info(stage, "About NPJAVA",
                "NPJAVA for Windows 1.0.0\nA Java IDE that compiles and runs with a real JDK (javac / java).\n\n"
                        + jdkLabel.getText() + "\n\nBuilt with JavaFX and RichTextFX.\nSee THIRD_PARTY_NOTICES.md for licenses.");
    }

    void showConsole() {
        ensureBottomVisible();
        bottomTabs.getSelectionModel().select(consoleTab);
    }

    void showProblems() {
        ensureBottomVisible();
        bottomTabs.getSelectionModel().select(problemsTab);
    }

    void showTerminal() {
        ensureBottomVisible();
        bottomTabs.getSelectionModel().select(terminalTab);
        Platform.runLater(terminal::ensureStarted);
    }

    void setStatus(String s) {
        statusLabel.setText(s);
    }

    private void setBusy(boolean busy) {
        buildBusy = busy;
        stopBtn.setDisable(!busy);
        stopItem.setDisable(!busy);
        buildItems.forEach(i -> i.setDisable(busy));
        updateFileBuildState();
    }

    /**
     * Run and Compile (toolbar, Build menu, right-click menu, F5 / F9) work on the current file, so they are disabled
     * while a build is running and whenever no .java file is open (nothing open, or e.g. a .txt / .sql file is shown).
     * An untitled tab counts as Java: it is saved as a .java file when the build starts.
     */
    private void updateFileBuildState() {
        Optional<EditorTab> cur = currentTab();
        boolean javaFile = cur.isPresent() && (cur.get().isUntitled()
                || (cur.get().path() != null && cur.get().path().getFileName().toString().endsWith(".java")));
        boolean off = buildBusy || !javaFile;
        runBtn.setDisable(off);
        compileBtn.setDisable(off);
        fileBuildItems.forEach(i -> i.setDisable(off));
    }

    // ------------------------------------------------------------------ session persistence

    private void saveSession() {
        settings.setList("session.open", editorTabs().stream().filter(t -> t.path() != null).map(t -> t.path().toString()).toList());
        settings.setList("session.open2", editors.secondaryTabs().stream().filter(t -> t.path() != null).map(t -> t.path().toString()).toList());
        settings.set("session.split", !editors.isSplit() ? "" : editors.orientation() == Orientation.VERTICAL ? "v" : "h");
        Optional<EditorTab> cur = currentTab();
        settings.set("session.active", cur.map(t -> t.path() == null ? "" : t.path().toString()).orElse(""));
        settings.set("session.root", explorer.root() == null ? null : explorer.root().toString());
        settings.setBool("window.maximized", stage.isMaximized());
        if (!stage.isMaximized()) {
            settings.setInt("window.width", (int) stage.getWidth());
            settings.setInt("window.height", (int) stage.getHeight());
            settings.setInt("window.x", (int) stage.getX());
            settings.setInt("window.y", (int) stage.getY());
        }
        try {
            settings.save();
        } catch (IOException ignored) {
            // losing window geometry is not worth interrupting shutdown
        }
    }

    private void restoreSession() {
        String root = settings.get("session.root", "");
        if (!root.isEmpty() && Files.isDirectory(Path.of(root))) {
            explorer.setRoot(Path.of(root));
        }
        for (String p : settings.getList("session.open")) {
            if (Files.isRegularFile(Path.of(p))) {
                openFile(Path.of(p));
            }
        }
        String mode = settings.get("session.split", "");
        if (!mode.isEmpty()) {
            List<String> rightPaths = settings.getList("session.open2");
            List<EditorTab> right = new ArrayList<>();
            for (EditorTab t : editorTabs()) {
                if (t.path() != null && rightPaths.contains(t.path().toString())) {
                    right.add(t);
                }
            }
            editors.restoreSplit("v".equals(mode) ? Orientation.VERTICAL : Orientation.HORIZONTAL, right);
        }
        String active = settings.get("session.active", "");
        if (!active.isEmpty()) {
            for (EditorTab t : editorTabs()) {
                if (t.path() != null && t.path().toString().equals(active)) {
                    editors.select(t);
                }
            }
        }
    }

    // ------------------------------------------------------------------ host for the build controller

    private final class HostImpl implements BuildController.Host {
        @Override public Window owner() { return stage; }
        @Override public boolean saveAllForBuild() {
            if (!saveAll()) {
                return false;
            }
            Optional<EditorTab> cur = currentTab();
            return cur.isEmpty() || !cur.get().isUntitled() || saveAs(cur.get());
        }
        @Override public Optional<Path> activeFile() { return currentTab().map(EditorTab::path); }
        @Override public Optional<Path> projectRoot() { return Optional.ofNullable(explorer.root()); }
        @Override public void showConsole() { MainWindow.this.showConsole(); }
        @Override public void showProblems() { MainWindow.this.showProblems(); }
        @Override public void setBusy(boolean busy) { MainWindow.this.setBusy(busy); }
        @Override public void setStatus(String text) { MainWindow.this.setStatus(text); }
        @Override public void fileMoved(Path from, Path to) {
            fileRenamed(from, to);
            explorer.refresh();
        }
        @Override public void refreshExplorer() { explorer.refresh(); }
    }
}
