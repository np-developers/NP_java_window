package com.npjava.ui;

import com.npjava.core.project.DirectoryWatcher;
import com.npjava.core.project.JavaNames;
import javafx.application.Platform;
import javafx.collections.ObservableList;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.stage.Window;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** Folder tree of the open project. Folders load lazily; files open on double-click or Enter. */
final class ProjectExplorer extends BorderPane {

    private final TreeView<Path> tree = new TreeView<>();
    private final Label title = new Label("EXPLORER");
    private final javafx.scene.control.Button arrow = new javafx.scene.control.Button("\u25C0");
    private javafx.scene.layout.HBox header;
    private boolean collapsed;
    private Consumer<Boolean> onCollapse = c -> { };
    private final Window owner;
    private Path root;
    private DirectoryWatcher watcher;   // live updates; null if the platform cannot watch folders
    private boolean watchSyncScheduled;
    private Consumer<Path> onOpen = p -> { };
    private BiConsumer<Path, Path> onRenamed = (a, b) -> { };
    private Consumer<Path> onDeleted = p -> { };

    ProjectExplorer(Window owner) {
        this.owner = owner;
        try {
            watcher = new DirectoryWatcher(250, dirs -> Platform.runLater(() -> onDirectoriesChanged(dirs)));
        } catch (IOException e) {
            watcher = null;   // no live updates; the Refresh button and every file operation still refresh
        }
        tree.setShowRoot(true);
        tree.setCellFactory(tv -> new TreeCell<>() {
            @Override
            protected void updateItem(Path item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                    return;
                }
                boolean isRoot = getTreeItem() == tree.getRoot();
                String name = isRoot ? item.toAbsolutePath().toString() : item.getFileName().toString();
                setGraphic(Icons.forName(name, Files.isDirectory(item), 16));
                setGraphicTextGap(7);
                setText(name);
            }
        });
        tree.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2) {
                openSelected();
            }
        });
        tree.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                openSelected();
            } else if (e.getCode() == KeyCode.F2) {
                renameSelected();
            } else if (e.getCode() == KeyCode.DELETE) {
                deleteSelected();
            } else if (e.getCode() == KeyCode.F5) {
                refresh();
            }
        });
        ContextMenu menu = new ContextMenu();
        MenuItem newClass = new MenuItem("New Java Class\u2026");
        newClass.setOnAction(e -> newClass());
        MenuItem newFolder = new MenuItem("New Folder\u2026");
        newFolder.setOnAction(e -> newFolder());
        MenuItem rename = new MenuItem("Rename\u2026");
        rename.setOnAction(e -> renameSelected());
        MenuItem delete = new MenuItem("Delete\u2026");
        delete.setOnAction(e -> deleteSelected());
        MenuItem clearClasses = new MenuItem("Clear Class Files");
        clearClasses.setOnAction(e -> clearClassFiles());
        MenuItem refresh = new MenuItem("Refresh");
        refresh.setOnAction(e -> refresh());
        rename.setAccelerator(Shortcut.display("F2"));
        delete.setAccelerator(Shortcut.display("Delete"));
        refresh.setAccelerator(Shortcut.display("F5"));
        menu.getItems().addAll(newClass, newFolder, new SeparatorMenuItem(), rename, delete, clearClasses, new SeparatorMenuItem(), refresh);
        menu.setOnShowing(e -> {
            boolean hasSel = selectedPath() != null && selectedPath() != root;
            rename.setDisable(!hasSel);
            delete.setDisable(!hasSel);
            Path sel = selectedPath();
            clearClasses.setDisable(sel == null || !Files.isDirectory(sel));   // only for a folder
            newClass.setDisable(root == null);
            newFolder.setDisable(root == null);
        });
        menu.getStyleClass().add("compact-menu");
        tree.setContextMenu(menu);
        title.getStyleClass().add("panel-header");
        arrow.getStyleClass().add("explorer-arrow");
        arrow.setFocusTraversable(false);
        arrow.setTooltip(new javafx.scene.control.Tooltip("Hide / show file tree"));
        arrow.setOnAction(e -> setCollapsed(!collapsed));
        javafx.scene.layout.Region spacer = new javafx.scene.layout.Region();
        javafx.scene.layout.HBox.setHgrow(spacer, javafx.scene.layout.Priority.ALWAYS);
        header = new javafx.scene.layout.HBox(title, spacer, arrow);
        header.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        header.getStyleClass().add("explorer-header");
        setTop(header);
        setCenter(tree);
    }

    void setOnCollapse(Consumer<Boolean> h) {
        onCollapse = h;
    }

    /** Hides the tree (only a thin strip with the arrow stays) or shows it again. */
    void setCollapsed(boolean c) {
        collapsed = c;
        title.setVisible(!c);
        title.setManaged(!c);
        setCenter(c ? null : tree);
        arrow.setText(c ? "\u25B6" : "\u25C0");
        onCollapse.accept(c);
    }

    void setOnOpen(Consumer<Path> h) {
        onOpen = h;
    }

    void setOnRenamed(BiConsumer<Path, Path> h) {
        onRenamed = h;
    }

    void setOnDeleted(Consumer<Path> h) {
        onDeleted = h;
    }

    Path root() {
        return root;
    }

    void setRoot(Path dir) {
        this.root = dir == null ? null : dir.toAbsolutePath().normalize();
        if (root == null) {
            tree.setRoot(null);
            scheduleWatchSync();
            return;
        }
        PathItem item = new PathItem(root);
        tree.setRoot(item);
        item.setExpanded(true);
        scheduleWatchSync();
    }

    /** Re-reads every folder that is open in the tree, keeping what is expanded and selected. */
    void refresh() {
        if (tree.getRoot() == null) {
            return;
        }
        reloadAll((PathItem) tree.getRoot());
        scheduleWatchSync();
    }

    void shutdown() {
        if (watcher != null) {
            watcher.close();
        }
    }

    private void reloadAll(PathItem item) {
        item.reloadFromDisk();
        if (item.isLoaded()) {
            for (TreeItem<Path> c : new ArrayList<>(item.getChildren())) {
                reloadAll((PathItem) c);
            }
        }
    }

    // ------------------------------------------------------------------ live updates

    /** Called (on the FX thread) when the watcher saw files or folders appear or disappear in these folders. */
    private void onDirectoriesChanged(Set<Path> dirs) {
        if (tree.getRoot() == null) {
            return;
        }
        for (Path d : dirs) {
            PathItem it = find((PathItem) tree.getRoot(), d);
            if (it != null) {
                it.reloadFromDisk();
            }
        }
        scheduleWatchSync();
    }

    private PathItem find(PathItem item, Path target) {
        if (item.getValue().equals(target)) {
            return item;
        }
        if (!item.isLoaded() || !target.startsWith(item.getValue())) {
            return null;
        }
        for (TreeItem<Path> c : item.getChildren()) {
            PathItem r = find((PathItem) c, target);
            if (r != null) {
                return r;
            }
        }
        return null;
    }

    /** Watched folders = the root and every folder whose content the tree has loaded (opened at least once). */
    private void scheduleWatchSync() {
        if (watcher == null || watchSyncScheduled) {
            return;
        }
        watchSyncScheduled = true;
        Platform.runLater(() -> {
            watchSyncScheduled = false;
            Set<Path> dirs = new HashSet<>();
            if (tree.getRoot() != null) {
                collectLoaded((PathItem) tree.getRoot(), dirs);
            }
            watcher.setWatched(dirs);
        });
    }

    private void collectLoaded(PathItem item, Set<Path> out) {
        if (item.isLoaded() && item.isDirectoryItem()) {
            out.add(item.getValue());
            for (TreeItem<Path> c : item.getChildren()) {
                collectLoaded((PathItem) c, out);
            }
        }
    }

    private Path selectedPath() {
        TreeItem<Path> it = tree.getSelectionModel().getSelectedItem();
        return it == null ? null : it.getValue();
    }

    private Path targetDirectory() {
        Path sel = selectedPath();
        if (sel == null) {
            return root;
        }
        return Files.isDirectory(sel) ? sel : sel.getParent();
    }

    private void openSelected() {
        Path p = selectedPath();
        if (p != null && Files.isRegularFile(p)) {
            onOpen.accept(p);
        }
    }

    // ------------------------------------------------------------------ file operations

    private void newClass() {
        Path dir = targetDirectory();
        if (dir == null) {
            return;
        }
        String inferred = inferPackage(dir);
        String header = "Class name. Use dots to also create packages (e.g. com.example.Main)."
                + (inferred.isEmpty() ? "" : "\nPackage from folder: " + inferred);
        Dialogs.input(owner, "New Java Class", header, "Main").ifPresent(name -> {
            var error = JavaNames.validateQualifiedName(name);
            if (error.isPresent()) {
                Dialogs.error(owner, "Invalid name", error.get());
                return;
            }
            int dot = name.lastIndexOf('.');
            String simple = name.substring(dot + 1);
            String explicitPkg = dot < 0 ? "" : name.substring(0, dot);
            String pkg = inferred.isEmpty() ? explicitPkg : explicitPkg.isEmpty() ? inferred : inferred + "." + explicitPkg;
            Path folder = dir;
            if (!explicitPkg.isEmpty()) {
                folder = dir.resolve(explicitPkg.replace('.', java.io.File.separatorChar));
            }
            Path file = folder.resolve(simple + ".java");
            try {
                if (Files.exists(file)) {
                    Dialogs.error(owner, "Already exists", file + " already exists.");
                    return;
                }
                Files.createDirectories(folder);
                Files.writeString(file, JavaNames.newClassSource(pkg, simple), java.nio.charset.StandardCharsets.UTF_8);
            } catch (IOException ex) {
                Dialogs.error(owner, "Could not create file", ex.getMessage());
                return;
            }
            refresh();
            onOpen.accept(file);
        });
    }

    /** If the folder is below a folder named "src", the relative path is the package; otherwise none. */
    static String inferPackage(Path dir) {
        List<String> parts = new ArrayList<>();
        Path cur = dir.toAbsolutePath().normalize();
        while (cur != null && cur.getFileName() != null) {
            if (cur.getFileName().toString().equals("src")) {
                java.util.Collections.reverse(parts);
                String pkg = String.join(".", parts);
                return parts.isEmpty() || JavaNames.validateQualifiedName(pkg).isEmpty() ? pkg : "";
            }
            parts.add(cur.getFileName().toString());
            cur = cur.getParent();
        }
        return "";
    }

    private void newFolder() {
        Path dir = targetDirectory();
        if (dir == null) {
            return;
        }
        Dialogs.input(owner, "New Folder", "Folder name:", "").ifPresent(name -> {
            if (!validFileName(name)) {
                return;
            }
            try {
                Files.createDirectories(dir.resolve(name));
            } catch (IOException ex) {
                Dialogs.error(owner, "Could not create folder", ex.getMessage());
                return;
            }
            refresh();
        });
    }

    private void renameSelected() {
        Path p = selectedPath();
        if (p == null || p.equals(root)) {
            return;
        }
        Dialogs.input(owner, "Rename", "New name:", p.getFileName().toString()).ifPresent(name -> {
            if (!validFileName(name) || name.equals(p.getFileName().toString())) {
                return;
            }
            Path target = p.resolveSibling(name);
            if (Files.exists(target)) {
                Dialogs.error(owner, "Already exists", target + " already exists.");
                return;
            }
            try {
                Files.move(p, target);
            } catch (IOException ex) {
                Dialogs.error(owner, "Could not rename", ex.getMessage());
                return;
            }
            onRenamed.accept(p, target);
            refresh();
        });
    }

    /**
     * Deletes the .class files that lie directly in the selected folder. Folders inside it are not touched (their
     * .class files stay), and nothing else is deleted.
     */
    private void clearClassFiles() {
        Path dir = selectedPath();
        if (dir == null || !Files.isDirectory(dir)) {
            return;
        }
        List<Path> classes = new ArrayList<>();
        try (var stream = Files.list(dir)) {   // Files.list looks at one level only, not at subfolders
            stream.filter(f -> Files.isRegularFile(f) && f.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".class"))
                    .forEach(classes::add);
        } catch (IOException ex) {
            Dialogs.error(owner, "Could not read the folder", ex.getMessage());
            return;
        }
        String folder = "'" + (dir.getFileName() == null ? dir.toString() : dir.getFileName().toString()) + "'";
        if (classes.isEmpty()) {
            Dialogs.info(owner, "Clear Class Files", "There are no .class files directly in " + folder + ".");
            return;
        }
        String count = classes.size() == 1 ? "1 .class file" : classes.size() + " .class files";
        if (!Dialogs.confirm(owner, "Clear Class Files", "Delete " + count + " in " + folder
                + "? Folders inside it are not touched.", "Delete")) {
            return;
        }
        int failed = 0;
        for (Path f : classes) {
            try {
                Files.deleteIfExists(f);
            } catch (IOException ex) {
                failed++;   // e.g. a program that is still running holds the file
            }
        }
        refresh();
        if (failed > 0) {
            Dialogs.error(owner, "Clear Class Files", failed + " of " + classes.size() + " files could not be deleted (in use?).");
        }
    }

    private void deleteSelected() {
        Path p = selectedPath();
        if (p == null || p.equals(root)) {
            return;
        }
        String what = Files.isDirectory(p) ? "the folder '" + p.getFileName() + "' and everything in it" : "'" + p.getFileName() + "'";
        if (!Dialogs.confirm(owner, "Delete", "Permanently delete " + what + "? This cannot be undone.", "Delete")) {
            return;
        }
        try {
            deleteRecursively(p);
        } catch (IOException ex) {
            Dialogs.error(owner, "Could not delete", ex.getMessage());
        }
        onDeleted.accept(p);
        refresh();
    }

    private boolean validFileName(String name) {
        if (name.isBlank() || name.equals(".") || name.equals("..") || name.matches(".*[\\\\/:*?\"<>|].*")) {
            Dialogs.error(owner, "Invalid name", "A name cannot be empty or contain any of  \\ / : * ? \" < > |");
            return false;
        }
        return true;
    }

    private static void deleteRecursively(Path p) throws IOException {
        if (Files.isDirectory(p) && !Files.isSymbolicLink(p)) {
            try (Stream<Path> walk = Files.walk(p)) {
                List<Path> all = walk.sorted(Comparator.reverseOrder()).toList();
                for (Path x : all) {
                    Files.delete(x);
                }
            }
        } else {
            Files.delete(p);
        }
    }

    // ------------------------------------------------------------------ tree items

    private final class PathItem extends TreeItem<Path> {
        private final boolean directory;
        private boolean loaded;

        PathItem(Path path) {
            super(path);
            this.directory = Files.isDirectory(path);
        }

        boolean isLoaded() {
            return loaded;
        }

        boolean isDirectoryItem() {
            return directory;
        }

        @Override
        public boolean isLeaf() {
            return !directory;
        }

        @Override
        public ObservableList<TreeItem<Path>> getChildren() {
            if (!loaded) {
                loaded = true;
                List<TreeItem<Path>> kids = new ArrayList<>();
                for (Path p : listSorted()) {
                    kids.add(new PathItem(p));
                }
                super.getChildren().setAll(kids);
                scheduleWatchSync();   // a folder that was opened for the first time must be watched now
            }
            return super.getChildren();
        }

        /**
         * Brings the loaded children in line with the disk with the fewest changes (remove what vanished, insert what
         * is new), so expanded folders, the selection and the scroll position stay as they are.
         */
        void reloadFromDisk() {
            if (!loaded || !directory) {
                return;
            }
            List<Path> now = listSorted();
            Set<Path> nowSet = new HashSet<>(now);
            ObservableList<TreeItem<Path>> cur = super.getChildren();
            cur.removeIf(ti -> !nowSet.contains(ti.getValue())
                    || ((PathItem) ti).isDirectoryItem() != Files.isDirectory(ti.getValue()));
            for (int i = 0; i < now.size(); i++) {
                if (i >= cur.size() || !cur.get(i).getValue().equals(now.get(i))) {
                    cur.add(i, new PathItem(now.get(i)));
                }
            }
            while (cur.size() > now.size()) {
                cur.remove(cur.size() - 1);
            }
        }

        private List<Path> listSorted() {
            try (Stream<Path> s = Files.list(getValue())) {
                return s.filter(p -> !p.getFileName().toString().startsWith("."))
                        .sorted(Comparator.<Path, Boolean>comparing(p -> !Files.isDirectory(p))
                                .thenComparing(p -> p.getFileName().toString().toLowerCase()))
                        .toList();
            } catch (IOException e) {
                return List.of();
            }
        }
    }
}
