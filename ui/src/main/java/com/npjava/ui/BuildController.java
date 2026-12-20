package com.npjava.ui;

import com.npjava.core.build.CompileRequest;
import com.npjava.core.build.CompileResult;
import com.npjava.core.build.Diagnostic;
import com.npjava.core.build.JavacCompiler;
import com.npjava.core.jdk.JdkLocator;
import com.npjava.core.project.AppletFinder;
import com.npjava.core.project.MainClassFinder;
import com.npjava.core.project.SourceScanner;
import com.npjava.core.run.ArgumentSplitter;
import com.npjava.core.run.AppletHostSource;
import com.npjava.core.run.RunRequest;
import com.npjava.core.run.RunSession;
import com.npjava.core.settings.AppSettings;
import javafx.application.Platform;
import javafx.stage.Window;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Orchestrates compile and run. All heavy work (javac, java, directory scans) happens on a background thread; every
 * UI update is marshalled back to the JavaFX Application Thread. Only one build/run is active at a time.
 */
final class BuildController {

    enum Scope { FILE, PROJECT }

    /** What the controller needs from the main window. Methods are called on the FX thread. */
    interface Host {
        Window owner();
        boolean saveAllForBuild();
        Optional<Path> activeFile();
        Optional<Path> projectRoot();
        void showConsole();
        void showProblems();
        void setBusy(boolean busy);
        void setStatus(String text);
        /** A source file was moved on disk (to match its package); open tabs must follow it. FX thread. */
        void fileMoved(Path from, Path to);
        /** Class files were just written next to the sources; show them in the explorer. FX thread. */
        void refreshExplorer();
    }

    private final Host host;
    private final ConsolePane console;
    private final ProblemsPane problems;
    private final AppSettings settings;
    private volatile JdkLocator.Located jdk;   // null if no JDK could be found; the user can switch it in the toolbar
    private volatile String jdkError;
    private final ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "npjava-build");
        t.setDaemon(true);
        return t;
    });
    private volatile RunSession session;
    private volatile Future<?> task;
    private boolean busy;

    BuildController(Host host, ConsolePane console, ProblemsPane problems, AppSettings settings,
                    JdkLocator.Located jdk, String jdkError) {
        this.host = host;
        this.console = console;
        this.problems = problems;
        this.settings = settings;
        this.jdk = jdk;
        this.jdkError = jdkError;
        console.setOnInput(line -> {
            RunSession s = session;
            if (s != null) {
                s.sendInput(line + "\n");
            }
        });
        console.setOnEndOfInput(() -> {
            RunSession s = session;
            if (s != null) {
                s.closeInput();
                console.info("[end of input]");
            }
        });
    }

    boolean isBusy() {
        return busy;
    }

    void compile(Scope scope) {
        start(scope, false);
    }

    void run(Scope scope) {
        start(scope, true);
    }

    void stop() {
        RunSession s = session;
        if (s != null) {
            console.info("[stopping program\u2026]");
            s.stop();
            return;
        }
        Future<?> t = task;
        if (t != null) {
            t.cancel(true);
        }
    }

    void shutdown() {
        RunSession s = session;
        if (s != null) {
            s.stop();
        }
        pool.shutdownNow();
    }

    // ------------------------------------------------------------------ FX thread part

    /** What to tell the user if there is no JDK (null once one is found). */
    void setJdkError(String message) {
        this.jdkError = message;
    }

    /** Switches the JDK used for the next compile / run. */
    void setJdk(JdkLocator.Located located) {
        this.jdk = located;
    }

    private void start(Scope scope, boolean run) {
        if (busy) {
            return;
        }
        if (jdk == null) {
            Dialogs.error(host.owner(), "No JDK available", jdkError);
            return;
        }
        if (!host.saveAllForBuild()) {
            return;
        }
        Optional<Path> active = host.activeFile();
        Path file = null;
        Path root;
        if (scope == Scope.FILE) {
            if (active.isEmpty() || !active.get().getFileName().toString().endsWith(".java")) {
                Dialogs.info(host.owner(), "Nothing to build", "Open or create a .java file first.");
                return;
            }
            file = active.get().toAbsolutePath().normalize();
            root = host.projectRoot().filter(file::startsWith).orElse(file.getParent());
        } else {
            root = host.projectRoot().orElse(null);
            if (root == null) {
                Dialogs.info(host.owner(), "No project open", "Use File \u25B8 Open Folder to open a project first.");
                return;
            }
        }
        List<String> programArgs;
        try {
            programArgs = ArgumentSplitter.split(settings.get("run.args", ""));
        } catch (IllegalArgumentException e) {
            Dialogs.error(host.owner(), "Invalid program arguments", e.getMessage());
            return;
        }
        Integer release = null;
        String relSetting = settings.get("build.release", "").trim();
        if (!relSetting.isEmpty()) {
            try {
                release = Integer.valueOf(relSetting);
            } catch (NumberFormatException ignored) {
                // "default" or unparsable: use the JDK default
            }
        }
        List<Path> userClasspath = new ArrayList<>();
        for (String s : settings.get("build.classpath", "").split("[;" + File.pathSeparator + "]")) {
            if (!s.isBlank()) {
                userClasspath.add(Path.of(s.strip()));
            }
        }
        final Path fFile = file;
        final Path fRoot = root;
        final Integer fRelease = release;
        final List<String> fArgs = programArgs;

        setBusy(true);
        problems.clear();
        console.clear();
        host.showConsole();
        task = pool.submit(() -> {
            boolean handedOff = false;
            try {
                handedOff = buildAndMaybeRun(scope, run, fFile, fRoot, fRelease, userClasspath, fArgs);
            } catch (InterruptedException e) {
                console.info("[cancelled]");
            } catch (Exception e) {
                console.append(ConsolePane.Kind.STDERR, "Internal error: " + e + "\n");
            } finally {
                if (!handedOff) {
                    Platform.runLater(() -> {
                        setBusy(false);
                        host.setStatus("Ready");
                    });
                }
            }
        });
    }

    private void setBusy(boolean b) {
        busy = b;
        host.setBusy(b);
    }

    // ------------------------------------------------------------------ background part

    /** @return true if a run session took over responsibility for resetting the busy state */
    private boolean buildAndMaybeRun(Scope scope, boolean run, Path file, Path root, Integer release,
                                     List<Path> userClasspath, List<String> programArgs) throws Exception {
        List<Path> found;
        if (scope == Scope.FILE) {
            found = List.of(file);
        } else {
            found = SourceScanner.collectSources(root);
            if (found.isEmpty()) {
                console.append(ConsolePane.Kind.STDERR, "No .java files found in " + root + "\n");
                return false;
            }
        }
        // The .java files stay exactly where they are. Class files go to <root>/<package folders>/Name.class, where
        // <root> is the source root (the folder above the package folders), or the file's own folder if it does not
        // sit in package folders. javac creates the package folders itself.
        List<Path> sources = found;
        final Path activeFile = scope == Scope.FILE ? sources.get(0) : null;

        LinkedHashMap<Path, List<Path>> groups = new LinkedHashMap<>();
        for (Path s : sources) {
            groups.computeIfAbsent(SourceScanner.sourceRootOf(s), k -> new ArrayList<>()).add(s);
        }
        List<Path> classRoots = List.copyOf(groups.keySet());
        boolean multi = groups.size() > 1;
        List<Path> classpath = new ArrayList<>(SourceScanner.libraryJars(root));
        classpath.addAll(userClasspath);
        // Like running javac from inside the folder: the source roots are on the class path, so classes compiled
        // earlier (P1/C1.class) are found, and so are sources there. No -sourcepath: it would make javac treat a
        // file such as C1.java (package P1) as the default-package class C1 ("bad source file").
        List<Path> sourcePath = List.of();
        List<Path> compileCp = new ArrayList<>(classRoots);
        compileCp.addAll(classpath);

        Platform.runLater(() -> host.setStatus("Compiling\u2026"));

        final JdkLocator.Located usedJdk = jdk;
        JavacCompiler compiler = new JavacCompiler(usedJdk.jdk());
        List<CompileResult> parts = new ArrayList<>();
        for (var g : groups.entrySet()) {
            parts.add(compiler.compile(new CompileRequest(g.getValue(), sourcePath, compileCp, null, root, release,
                    settings.getBool("build.lintAll", false), g.getKey(), multi)));
        }
        CompileResult result = parts.size() == 1 ? parts.get(0) : merge(parts);

        if (!result.rawOutput().isBlank()) {
            console.append(result.success() ? ConsolePane.Kind.WARN : ConsolePane.Kind.STDERR, result.rawOutput().stripTrailing() + "\n");
        }
        List<Diagnostic> diagnostics = result.diagnostics();
        Platform.runLater(() -> {
            problems.show(diagnostics);
            host.refreshExplorer();
            if (result.errorCount() > 0) {
                host.showProblems();
            }
        });
        if (!result.success()) {
            console.info("Compilation failed: " + result.errorCount() + " error(s), " + result.warningCount() + " warning(s).");
            return false;
        }
        if (!run) {
            console.info("Compilation succeeded" + (result.warningCount() > 0 ? " with " + result.warningCount() + " warning(s)." : "."));
            return false;
        }

        // Java 25 launches void main() / instance main / classless files without any flag
        boolean modernMain = usedJdk.jdk().featureVersion() >= 25;
        List<MainClassFinder.Candidate> mains = scope == Scope.FILE ? MainClassFinder.find(activeFile, modernMain) : MainClassFinder.findAll(sources, modernMain);
        // An applet has no main method: it is shown in NPJAVA's applet viewer (the old appletviewer tool is gone)
        boolean applet = false;
        if (mains.isEmpty()) {
            mains = scope == Scope.FILE ? AppletFinder.find(activeFile) : AppletFinder.findAll(sources);
            applet = !mains.isEmpty();
        }
        if (mains.isEmpty()) {
            console.append(ConsolePane.Kind.STDERR, "No main method found in "
                    + (scope == Scope.FILE ? activeFile.getFileName() : "this project") + ".\n");
            return false;
        }
        MainClassFinder.Candidate main = chooseMain(mains);
        if (main == null) {
            console.info("[cancelled]");
            return false;
        }

        RunRequest request;
        try {
            if (applet) {
                console.info("Applet: opening " + main.binaryName() + " in the NPJAVA applet viewer (init, start; close the window to stop).");
                request = RunRequest.forApplet(result, main.binaryName(), main.file(), AppletHostSource.install(), classRoots,
                        classpath, root);
            } else {
                request = RunRequest.forSourceBuild(result, main.binaryName(), classRoots, classpath, programArgs, root);
            }
        } catch (IllegalStateException | java.io.IOException e) {
            console.append(ConsolePane.Kind.STDERR, e.getMessage() + "\n");
            return false;
        }
        Platform.runLater(() -> {
            host.setStatus("Running " + main.binaryName());
            console.setInputEnabled(true);
        });
        session = RunSession.start(usedJdk.jdk(), request, new RunSession.Listener() {
            @Override
            public void onOutput(RunSession.Stream stream, String text) {
                console.append(stream == RunSession.Stream.STDOUT ? ConsolePane.Kind.STDOUT : ConsolePane.Kind.STDERR, text);
            }

            @Override
            public void onExit(RunSession.Exit exit) {
                console.append(ConsolePane.Kind.INFO, "\nProcess finished with exit code " + exit.exitCode()
                        + (exit.stoppedByUser() ? " (stopped by user)" : "") + " in " + exit.elapsed().toMillis() + " ms\n");
                Platform.runLater(() -> {
                    session = null;
                    console.setInputEnabled(false);
                    setBusy(false);
                    host.setStatus(exit.stoppedByUser() ? "Stopped" : "Finished with exit code " + exit.exitCode());
                });
            }
        });
        return true;
    }

    /** Combines the results of one javac run per source root into a single result. */
    private static CompileResult merge(List<CompileResult> parts) {
        boolean ok = true;
        int exit = 0;
        List<Diagnostic> diags = new ArrayList<>();
        StringBuilder raw = new StringBuilder();
        java.time.Duration time = java.time.Duration.ZERO;
        for (CompileResult r : parts) {
            ok &= r.success();
            if (exit == 0) {
                exit = r.exitCode();
            }
            diags.addAll(r.diagnostics());
            raw.append(r.rawOutput());
            time = time.plus(r.elapsed());
        }
        return new CompileResult(ok, exit, diags, raw.toString(), parts.get(0).command(), null, time);
    }

    private MainClassFinder.Candidate chooseMain(List<MainClassFinder.Candidate> mains) throws Exception {
        if (mains.size() == 1) {
            return mains.get(0);
        }
        CompletableFuture<MainClassFinder.Candidate> answer = new CompletableFuture<>();
        Platform.runLater(() -> answer.complete(
                Dialogs.choose(host.owner(), "Select main class", "Several classes have a main method:", mains).orElse(null)));
        return answer.get();
    }
}
