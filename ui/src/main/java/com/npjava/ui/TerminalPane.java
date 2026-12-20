package com.npjava.ui;

import com.npjava.core.settings.AppSettings;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The Terminal panel: any number of real shells (PowerShell, Command Prompt, Git Bash, ...) in tabs, each on a
 * pseudo terminal, started in the project folder with the bundled JDK first on PATH.
 */
final class TerminalPane extends BorderPane {

    record Shell(String name, List<String> command) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win");

    private final ComboBox<Shell> shells = new ComboBox<>();
    private final TabPane sessions = new TabPane();
    private Supplier<Path> workDir = () -> null;
    private Path jdkHome;
    private AppSettings settings;
    private int fontSize = 14;
    private final HBox controls;
    private Runnable onHide = () -> { };

    TerminalPane() {
        shells.getItems().addAll(detectShells());
        shells.setValue(shells.getItems().get(0));
        shells.setTooltip(new javafx.scene.control.Tooltip("Shell for new terminals"));
        shells.setOnAction(e -> {
            if (settings != null && shells.getValue() != null) {
                settings.set("terminal.shell", shells.getValue().name());
            }
        });

        Button add = new Button("+ New Terminal");
        add.setOnAction(e -> newSession());
        Button kill = new Button("Kill");
        kill.setTooltip(new javafx.scene.control.Tooltip("Stop the shell of the selected terminal"));
        kill.setOnAction(e -> {
            if (sessions.getSelectionModel().getSelectedItem() != null
                    && sessions.getSelectionModel().getSelectedItem().getContent() instanceof PtyTerminal t) {
                t.kill();
            }
        });
        Button external = new Button("Open in window");
        external.setTooltip(new javafx.scene.control.Tooltip("Open this shell in a normal console window"));
        external.setOnAction(e -> openExternal());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        // These controls live in the same row as the Console / Terminal / Problems tabs (MainWindow puts them there).
        controls = new HBox(8, shells, add, kill, external);
        controls.setAlignment(Pos.CENTER_RIGHT);
        controls.setPadding(new Insets(0, 8, 0, 8));
        controls.getStyleClass().add("terminal-controls");
        controls.setMinHeight(38);
        controls.setPrefHeight(38);
        controls.setMaxSize(Region.USE_PREF_SIZE, 38);

        sessions.setTabClosingPolicy(TabPane.TabClosingPolicy.ALL_TABS);
        sessions.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> focusCurrent());
        setCenter(sessions);
    }

    /** What "Hide" in the right-click menu does (MainWindow: collapse the bottom panel). */
    void setOnHide(Runnable onHide) {
        this.onHide = onHide;
    }

    /** Shell chooser, New Terminal, Kill and Open in window; shown in the tab row of the bottom panel. */
    Node controls() {
        return controls;
    }

    void configure(Supplier<Path> workDir, Path jdkHome) {
        this.workDir = workDir;
        this.jdkHome = jdkHome;
    }

    void setSettings(AppSettings settings) {
        this.settings = settings;
        String saved = settings.get("terminal.shell", "");
        for (Shell s : shells.getItems()) {
            if (s.name().equals(saved)) {
                shells.setValue(s);
            }
        }
    }

    void setFontSize(int px) {
        fontSize = px;
        for (Tab t : sessions.getTabs()) {
            Node n = t.getContent();
            if (n instanceof PtyTerminal p) {
                p.setFontSize(px);
            } else if (n instanceof PipeTerminal p) {
                p.setFontSize(px);
            }
        }
    }

    void refreshTheme() {
        for (Tab t : sessions.getTabs()) {
            if (t.getContent() instanceof PtyTerminal p) {
                p.repaint();
            }
        }
    }

    /** Opens the first terminal the first time the panel is shown (the project folder is known by then). */
    void ensureStarted() {
        if (sessions.getTabs().isEmpty()) {
            newSession();
        }
        focusCurrent();
    }

    void shutdown() {
        for (Tab t : sessions.getTabs()) {
            Node n = t.getContent();
            if (n instanceof PtyTerminal p) {
                p.kill();
            }
        }
    }

    // ------------------------------------------------------------------

    private Path directory() {
        Path d = workDir.get();
        return d != null && Files.isDirectory(d) ? d : Path.of(System.getProperty("user.home"));
    }

    private void newSession() {
        Shell shell = shells.getValue();
        int number = 1;
        while (numberInUse(shell.name(), number)) {
            number++;
        }
        Tab tab = new Tab(shell.name() + " " + number);
        tab.getProperties().put("shell", shell.name());
        tab.getProperties().put("number", number);
        PtyTerminal terminal = new PtyTerminal(fontSize);
        tab.setContent(terminal);
        terminal.installMenu(this::newSession, () -> closeSession(tab), () -> onHide.run());
        tab.setOnClosed(e -> terminal.kill());
        sessions.getTabs().add(tab);
        sessions.getSelectionModel().select(tab);
        terminal.start(shell.command(), directory(), jdkHome, failure -> useFallback(tab, failure));
        focusCurrent();
    }

    /** Closes one terminal: stops its shell and removes its tab (a tab removed by code does not fire onClosed). */
    private void closeSession(Tab tab) {
        if (tab.getContent() instanceof PtyTerminal p) {
            p.kill();
        }
        sessions.getTabs().remove(tab);
    }

    /** True if a terminal of this shell with this number is still open (closed ones free their number again). */
    private boolean numberInUse(String shellName, int number) {
        for (Tab t : sessions.getTabs()) {
            if (shellName.equals(t.getProperties().get("shell")) && Integer.valueOf(number).equals(t.getProperties().get("number"))) {
                return true;
            }
        }
        return false;
    }

    /** The native pseudo terminal could not be started: fall back to the simple pipe based command prompt. */
    private void useFallback(Tab tab, Throwable failure) {
        System.err.println("Native terminal unavailable, using the simple terminal: " + failure);
        PipeTerminal pipe = new PipeTerminal();
        pipe.configure(workDir, jdkHome);
        pipe.setFontSize(fontSize);
        tab.setContent(pipe);
        tab.setText("Command Prompt (basic)");
        pipe.ensureStarted();
    }

    private void focusCurrent() {
        Tab t = sessions.getSelectionModel().getSelectedItem();
        if (t != null && t.getContent() != null) {
            Platform.runLater(() -> t.getContent().requestFocus());
        }
    }

    private void openExternal() {
        if (!WINDOWS) {
            return;
        }
        List<String> cmd = new ArrayList<>(List.of("cmd.exe", "/c", "start", "NPJAVA Terminal"));
        cmd.addAll(shells.getValue().command());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(directory().toFile());
        if (jdkHome != null) {
            var env = pb.environment();
            env.put("JAVA_HOME", jdkHome.toString());
            String key = env.keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
            String old = env.get(key);
            env.put(key, jdkHome.resolve("bin") + (old == null ? "" : File.pathSeparator + old));
        }
        try {
            pb.start();
        } catch (IOException e) {
            Dialogs.error(getScene() == null ? null : getScene().getWindow(), "Could not open console", e.getMessage());
        }
    }

    // ------------------------------------------------------------------ shell detection

    private static List<Shell> detectShells() {
        List<Shell> list = new ArrayList<>();
        if (WINDOWS) {
            String root = System.getenv().getOrDefault("SystemRoot", "C:\\Windows");
            Path ps = Path.of(root, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
            if (Files.exists(ps)) {
                list.add(new Shell("PowerShell", List.of(ps.toString(), "-NoLogo")));
            }
            Path pwsh = findOnPath("pwsh.exe");
            if (pwsh == null && Files.exists(Path.of("C:\\Program Files\\PowerShell\\7\\pwsh.exe"))) {
                pwsh = Path.of("C:\\Program Files\\PowerShell\\7\\pwsh.exe");
            }
            if (pwsh != null) {
                list.add(new Shell("PowerShell 7", List.of(pwsh.toString(), "-NoLogo")));
            }
            Path cmd = Path.of(root, "System32", "cmd.exe");
            list.add(new Shell("Command Prompt", List.of(Files.exists(cmd) ? cmd.toString() : "cmd.exe")));
            for (String git : List.of("C:\\Program Files\\Git\\bin\\bash.exe", "C:\\Program Files (x86)\\Git\\bin\\bash.exe")) {
                if (Files.exists(Path.of(git))) {
                    list.add(new Shell("Git Bash", List.of(git, "--login", "-i")));
                    break;
                }
            }
        } else {
            String sh = System.getenv("SHELL");
            list.add(new Shell("Shell", List.of(sh == null || sh.isBlank() ? "/bin/bash" : sh, "-i")));
        }
        return list;
    }

    private static Path findOnPath(String exe) {
        String path = System.getenv("PATH");
        if (path == null) {
            return null;
        }
        for (String dir : path.split(File.pathSeparator)) {
            if (!dir.isBlank()) {
                Path p = Path.of(dir, exe);
                if (Files.exists(p)) {
                    return p;
                }
            }
        }
        return null;
    }
}
