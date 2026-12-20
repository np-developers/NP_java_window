package com.npjava.ui;

import com.npjava.core.completion.CompletionEngine;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.stage.Popup;
import org.fxmisc.richtext.CodeArea;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * VS Code style suggestion popup. Opens while typing (identifier characters and '.'), Up/Down to choose,
 * Enter or Tab to accept, Esc to close, Ctrl+Space to open manually. What to suggest comes from
 * {@link CompletionEngine}; this class only shows it and applies the resulting edits.
 */
final class CompletionPopup {

    private static final int ROW = 24;
    private static final int MAX_ROWS = 10;
    private static boolean dark = true;

    static void setDark(boolean isDark) {
        dark = isDark;
    }

    private static ProjectSources sources;

    static void setSources(ProjectSources projectSources) {
        sources = projectSources;
    }

    private Supplier<Path> pathSupplier = () -> null;

    void setPathSupplier(Supplier<Path> supplier) {
        this.pathSupplier = supplier;
    }

    private final CodeArea area;
    private final Popup popup = new Popup();
    private final ListView<CompletionEngine.Item> list = new ListView<>();
    private int replaceStart;
    private boolean refreshQueued;

    CompletionPopup(CodeArea area) {
        this.area = area;
        popup.setAutoHide(false);
        popup.setAutoFix(true);
        list.setFocusTraversable(false);
        list.setFixedCellSize(ROW);
        list.setPrefWidth(480);
        list.setCellFactory(lv -> new Cell());
        list.setOnMouseClicked(e -> {
            CompletionEngine.Item it = list.getSelectionModel().getSelectedItem();
            if (it != null) {
                accept(it);
            }
        });
        popup.getContent().add(list);
        area.focusedProperty().addListener((o, was, now) -> {
            if (!now) {
                hide();
            }
        });
        area.addEventHandler(MouseEvent.MOUSE_PRESSED, e -> hide());
    }

    boolean isShowing() {
        return popup.isShowing();
    }

    void hide() {
        generation++;   // an answer that is still on its way must not open the popup again
        popup.hide();
    }

    /** Called after a character was typed (the document is updated one event later, hence runLater). */
    void onTyped(char c) {
        if (Character.isJavaIdentifierPart(c) || c == '.') {
            scheduleRefresh();
        } else {
            hide();
        }
    }

    void scheduleRefresh() {
        if (refreshQueued) {
            return;
        }
        refreshQueued = true;
        Platform.runLater(() -> {
            refreshQueued = false;
            refresh(false);
        });
    }

    void triggerManual() {
        refresh(true);
    }

    /** @return true if the key was used by the popup and must not reach the editor */
    boolean handleKey(KeyEvent e) {
        if (!popup.isShowing()) {
            return false;
        }
        KeyCode code = e.getCode();
        if (code == KeyCode.DOWN) {
            move(1);
            return true;
        }
        if (code == KeyCode.UP) {
            move(-1);
            return true;
        }
        if (code == KeyCode.PAGE_DOWN) {
            move(MAX_ROWS);
            return true;
        }
        if (code == KeyCode.PAGE_UP) {
            move(-MAX_ROWS);
            return true;
        }
        if (code == KeyCode.ENTER || code == KeyCode.TAB) {
            CompletionEngine.Item it = list.getSelectionModel().getSelectedItem();
            if (it != null) {
                accept(it);
                return true;
            }
            hide();
            return false;
        }
        if (code == KeyCode.ESCAPE) {
            hide();
            return true;
        }
        if (code == KeyCode.LEFT || code == KeyCode.RIGHT || code == KeyCode.HOME || code == KeyCode.END) {
            hide();
        }
        return false;
    }

    // ------------------------------------------------------------------

    /** All suggestions are computed on this one background thread, so typing never waits for them. */
    private static final java.util.concurrent.ExecutorService WORKER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "npjava-completion");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    /** Bumped for every request and when the popup closes; an answer that arrives late is dropped. */
    private volatile long generation;

    private void refresh(boolean manual) {
        if (area.getScene() == null) {
            return;
        }
        final String text = area.getText();
        final int caret = area.getCaretPosition();
        final List<String> others = sources == null ? List.of() : sources.others(pathSupplier.get());
        final long gen = ++generation;
        WORKER.execute(() -> {
            if (gen != generation) {
                return;   // the user has typed on: a newer request is already queued
            }
            CompletionEngine.Result r;
            try {
                r = CompletionEngine.complete(text, caret, manual, others);
            } catch (RuntimeException ex) {
                r = null;   // completion must never get in the way of typing
            }
            final CompletionEngine.Result result = r;
            Platform.runLater(() -> show(gen, caret, text.length(), result));
        });
    }

    private void show(long gen, int caret, int length, CompletionEngine.Result r) {
        if (gen != generation) {
            return;
        }
        if (r == null || r.items().isEmpty() || area.getCaretPosition() != caret || area.getLength() != length) {
            popup.hide();
            return;
        }
        Optional<Bounds> bounds = area.getCaretBounds();
        if (bounds.isEmpty() || area.getScene() == null) {
            popup.hide();
            return;
        }
        replaceStart = r.replaceStart();
        list.getItems().setAll(r.items());
        list.getSelectionModel().select(0);
        list.scrollTo(0);
        list.setPrefHeight(Math.min(r.items().size(), MAX_ROWS) * ROW + 2);
        list.setStyle("-fx-background-color: " + (dark ? "#221f2c" : "#f3f3f3") + "; -fx-border-color: "
                + (dark ? "#2c2838" : "#c8c8c8") + "; -fx-padding: 0;");
        double x = bounds.get().getMinX();
        double y = bounds.get().getMaxY() + 2;
        if (popup.isShowing()) {
            popup.setAnchorX(x);
            popup.setAnchorY(y);
        } else {
            popup.show(area, x, y);
        }
    }

    /**
     * Tab right after an abbreviation such as {@code sout} or {@code psvm} writes the full code, at once and without
     * waiting for the suggestion list. @return true if something was expanded
     */
    boolean expandSnippetAtCaret() {
        String text = area.getText();
        int caret = area.getCaretPosition();
        int start = caret;
        while (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        if (start == caret || start > 0 && text.charAt(start - 1) == '.') {
            return false;
        }
        Optional<CompletionEngine.Item> snippet = CompletionEngine.snippetFor(text.substring(start, caret));
        if (snippet.isEmpty()) {
            return false;
        }
        replaceStart = start;
        accept(snippet.get());
        return true;
    }

    private void move(int delta) {
        int n = list.getItems().size();
        if (n == 0) {
            return;
        }
        int idx = Math.max(0, Math.min(n - 1, list.getSelectionModel().getSelectedIndex() + delta));
        list.getSelectionModel().select(idx);
        list.scrollTo(Math.max(0, idx - MAX_ROWS + 1));
    }

    private void accept(CompletionEngine.Item item) {
        CompletionEngine.Applied applied = CompletionEngine.apply(area.getText(), area.getCaretPosition(), replaceStart, item);
        hide();
        for (CompletionEngine.Edit edit : applied.edits()) {
            area.replaceText(edit.from(), edit.to(), edit.text());
        }
        area.moveTo(applied.newCaret());
        area.requestFollowCaret();
        if (item.retrigger()) {
            scheduleRefresh();
        }
    }

    private static String letter(CompletionEngine.Kind k) {
        return switch (k) {
            case METHOD -> "m";
            case FIELD -> "f";
            case CLASS -> "C";
            case KEYWORD -> "k";
            case SNIPPET -> "s";
            case WORD -> "w";
            case PACKAGE -> "p";
        };
    }

    private static String color(CompletionEngine.Kind k) {
        return switch (k) {
            case METHOD -> "#b180d7";
            case FIELD -> "#75beff";
            case CLASS -> "#ee9d28";
            case KEYWORD -> dark ? "#e0905a" : "#0000ff";
            case SNIPPET -> "#89d185";
            case WORD -> dark ? "#8b86a0" : "#6e6e6e";
            case PACKAGE -> "#d7ba7d";
        };
    }

    private final class Cell extends ListCell<CompletionEngine.Item> {
        private final Label icon = new Label();
        private final Label name = new Label();
        private final Label detail = new Label();
        private final HBox box;

        Cell() {
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            box = new HBox(8, icon, name, spacer, detail);
            box.setAlignment(Pos.CENTER_LEFT);
            icon.setMinWidth(14);
            setPadding(new Insets(0, 8, 0, 8));
            selectedProperty().addListener((o, a, b) -> restyle());
        }

        @Override
        protected void updateItem(CompletionEngine.Item item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setGraphic(null);
                setText(null);
                setStyle("-fx-background-color: transparent;");
                return;
            }
            icon.setText(letter(item.kind()));
            icon.setStyle("-fx-text-fill: " + color(item.kind()) + "; -fx-font-weight: bold;");
            name.setText(item.label());
            detail.setText(item.detail());
            setText(null);
            setGraphic(box);
            restyle();
        }

        private void restyle() {
            if (getItem() == null) {
                return;
            }
            boolean sel = isSelected();
            String selBg = dark ? "#3b2f66" : "#0060c0";
            setStyle("-fx-background-color: " + (sel ? selBg : "transparent") + ";");
            name.setStyle("-fx-text-fill: " + (sel ? "#ffffff" : dark ? "#d4d0e0" : "#333333") + ";");
            detail.setStyle("-fx-text-fill: " + (sel ? "#d0d0d0" : dark ? "#8b86a0" : "#6e6e6e") + "; -fx-font-size: 11px;");
        }
    }
}
