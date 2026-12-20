package com.npjava.ui;

import com.npjava.core.search.FileSearch;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.util.Duration;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * "Find in Files" (Ctrl+Shift+F): searches the open folder in the background and lists the matches, grouped by file.
 * Double-click or Enter on a match opens the file at that place.
 */
final class SearchPane extends BorderPane {

    /** What the window provides. */
    interface Host {
        /** The open project folder, or null. */
        Path root();

        void open(FileSearch.Match match);
    }

    private static final int MAX_MATCHES = 5000;
    private static final int PER_TICK = 300;

    private record FileGroup(Path file, String shown, int count) {}

    private final Host host;
    private final TextField query = new TextField();
    private final ToggleButton matchCase = toggle("Aa", "Match case");
    private final ToggleButton wholeWord = toggle("W", "Whole word");
    private final ToggleButton regex = toggle(".*", "Regular expression");
    private final TextField files = new TextField("*.java");
    private final Button go = new Button("Search");
    private final Button stop = new Button("Stop");
    private final Label status = new Label("Type what to find, then press Enter.");
    private final TreeView<Object> tree = new TreeView<>();
    private final Map<Path, TreeItem<Object>> groups = new HashMap<>();
    private AtomicBoolean current;   // cancel flag of the search that is running (or ran last)
    private int shownMatches;

    SearchPane(Host host) {
        this.host = host;
        getStyleClass().add("search-pane");

        query.setPromptText("Find in files");
        HBox.setHgrow(query, Priority.ALWAYS);
        files.setPromptText("*.java, *.txt (empty = all text files)");
        files.setPrefWidth(240);
        stop.setVisible(false);
        stop.setManaged(false);
        go.setDefaultButton(false);

        HBox row1 = new HBox(6, query, matchCase, wholeWord, regex, go, stop);
        row1.setAlignment(Pos.CENTER_LEFT);
        Label filesLabel = new Label("Files:");
        filesLabel.getStyleClass().add("search-label");
        status.getStyleClass().add("search-label");
        HBox.setHgrow(status, Priority.ALWAYS);
        HBox row2 = new HBox(8, filesLabel, files, status);
        row2.setAlignment(Pos.CENTER_LEFT);
        VBox top = new VBox(6, row1, row2);
        top.setPadding(new Insets(8, 12, 8, 12));
        setTop(top);

        tree.setShowRoot(false);
        tree.setRoot(new TreeItem<>());
        tree.setCellFactory(tv -> new ResultCell());
        tree.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                openSelected();
            }
        });
        tree.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                openSelected();
            }
        });
        setCenter(tree);

        query.setOnAction(e -> start());
        files.setOnAction(e -> start());
        go.setOnAction(e -> start());
        stop.setOnAction(e -> cancel());
    }

    /** Shows the search field ready for typing; with a word given, the search starts at once. */
    void focus(String prefill) {
        if (prefill != null && !prefill.isBlank() && !prefill.contains("\n")) {
            query.setText(prefill.strip());
            query.requestFocus();
            query.selectAll();
            start();
        } else {
            query.requestFocus();
            query.selectAll();
        }
    }

    // ------------------------------------------------------------------ running a search

    private void cancel() {
        if (current != null) {
            current.set(true);
        }
        stop.setVisible(false);
        stop.setManaged(false);
    }

    private void start() {
        Path root = host.root();
        if (root == null) {
            setStatus("Open a folder first (File > Open Folder).");
            return;
        }
        List<String> globs = new ArrayList<>();
        for (String g : files.getText().split("[,;]")) {
            if (!g.isBlank()) {
                globs.add(g.strip());
            }
        }
        FileSearch.Query q = new FileSearch.Query(query.getText(), matchCase.isSelected(), wholeWord.isSelected(),
                regex.isSelected(), globs);
        try {
            FileSearch.compile(q);
        } catch (IllegalArgumentException e) {
            setStatus(e.getMessage());
            return;
        }
        cancel();
        final AtomicBoolean cancelled = new AtomicBoolean();
        current = cancelled;
        tree.getRoot().getChildren().clear();
        groups.clear();
        shownMatches = 0;
        setStatus("Searching\u2026");
        stop.setVisible(true);
        stop.setManaged(true);

        final ConcurrentLinkedQueue<FileSearch.Match> queue = new ConcurrentLinkedQueue<>();
        Timeline flusher = new Timeline(new KeyFrame(Duration.millis(120), e -> {
            if (current == cancelled) {
                flush(root, queue, PER_TICK);
                setStatus("Searching\u2026  " + shownMatches + " results in " + groups.size() + " files");
            }
        }));
        flusher.setCycleCount(Timeline.INDEFINITE);
        flusher.play();

        Thread t = new Thread(() -> {
            FileSearch.Summary summary = null;
            String error = null;
            try {
                summary = FileSearch.search(root, q, queue::add, cancelled::get, MAX_MATCHES);
            } catch (RuntimeException ex) {
                error = ex.getMessage();
            }
            final FileSearch.Summary result = summary;
            final String err = error;
            Platform.runLater(() -> {
                flusher.stop();
                if (current != cancelled) {
                    return;   // a newer search has taken over
                }
                while (!queue.isEmpty()) {
                    flush(root, queue, Integer.MAX_VALUE);
                }
                stop.setVisible(false);
                stop.setManaged(false);
                if (err != null) {
                    setStatus("Search failed: " + err);
                } else if (result.matches() == 0) {
                    setStatus(result.cancelled() ? "Stopped." : "No results.");
                } else {
                    setStatus(result.matches() + " results in " + result.files() + " files"
                            + (result.truncated() ? "  (limit reached, narrow the search)" : "")
                            + (result.cancelled() ? "  (stopped)" : ""));
                }
            });
        }, "npjava-find-in-files");
        t.setDaemon(true);
        t.start();
    }

    private void flush(Path root, ConcurrentLinkedQueue<FileSearch.Match> queue, int limit) {
        int n = 0;
        FileSearch.Match m;
        while (n < limit && (m = queue.poll()) != null) {
            n++;
            shownMatches++;
            Path file = m.file();
            TreeItem<Object> group = groups.get(file);
            if (group == null) {
                String shown = file.startsWith(root) ? root.relativize(file).toString() : file.toString();
                group = new TreeItem<>(new FileGroup(file, shown, 0));
                group.setExpanded(true);
                groups.put(file, group);
                tree.getRoot().getChildren().add(group);
            }
            group.getChildren().add(new TreeItem<>(m));
            FileGroup old = (FileGroup) group.getValue();
            group.setValue(new FileGroup(old.file(), old.shown(), old.count() + 1));
        }
    }

    private void openSelected() {
        TreeItem<Object> sel = tree.getSelectionModel().getSelectedItem();
        if (sel != null && sel.getValue() instanceof FileSearch.Match m) {
            host.open(m);
        }
    }

    private void setStatus(String text) {
        status.setText(text);
    }

    private static ToggleButton toggle(String text, String tip) {
        ToggleButton b = new ToggleButton(text);
        b.getStyleClass().add("search-toggle");
        b.setTooltip(new Tooltip(tip));
        b.setFocusTraversable(false);
        return b;
    }

    // ------------------------------------------------------------------ one row of the results

    private static final class ResultCell extends TreeCell<Object> {
        @Override
        protected void updateItem(Object item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setText(null);
                setGraphic(null);
            } else if (item instanceof FileGroup g) {
                setText(g.shown() + "   (" + g.count() + ")");
                setGraphic(Icons.forName(g.file().getFileName().toString(), false, 14));
            } else if (item instanceof FileSearch.Match m) {
                setText(null);
                setGraphic(line(m));
            }
        }

        private static TextFlow line(FileSearch.Match m) {
            String text = m.lineText();
            int lead = 0;
            while (lead < text.length() && Character.isWhitespace(text.charAt(lead))) {
                lead++;
            }
            text = text.substring(lead);
            int start = Math.max(0, Math.min(text.length(), m.matchStart() - lead));
            int end = Math.max(start, Math.min(text.length(), start + m.matchLength()));
            String family = Fonts.usableFamily();
            Font font = Font.font(family == null ? "Consolas" : family, 12.5);

            Text number = new Text(String.format("%4d   ", m.line()));
            number.getStyleClass().add("search-number");
            Text before = new Text(text.substring(0, start));
            Text hit = new Text(text.substring(start, end));
            Text after = new Text(text.substring(end));
            before.getStyleClass().add("search-text");
            after.getStyleClass().add("search-text");
            hit.getStyleClass().add("search-hit");
            for (Text t : List.of(number, before, hit, after)) {
                t.setFont(font);
            }
            return new TextFlow(number, before, hit, after);
        }
    }
}
