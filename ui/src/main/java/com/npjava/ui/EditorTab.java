package com.npjava.ui;

import com.npjava.core.format.JavaFormatter;
import com.npjava.core.project.FoldRegions;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.control.Tab;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.model.TwoDimensional.Bias;
import org.fxmisc.undo.UndoManager;
import org.reactfx.Subscription;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** One editor tab: a RichTextFX CodeArea with Java highlighting, line numbers, auto-indent and dirty tracking. */
final class EditorTab extends Tab {

    private static final String INDENT = "    ";
    private static int untitledCounter = 1;

    /** The project folder, so the breadcrumb can show the path relative to it. */
    private static Supplier<Path> rootSupplier = () -> null;

    static void setRootSupplier(Supplier<Path> s) {
        rootSupplier = s;
    }

    private Runnable closeAction = () -> { };
    private static final java.util.concurrent.ExecutorService HIGHLIGHTER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "npjava-highlight");
        t.setDaemon(true);
        return t;
    });
    private static boolean autoSave;

    static void setAutoSave(boolean on) {
        autoSave = on;
    }

    private volatile long highlightGeneration;
    private Runnable autoSaveAction = () -> { };
    private final HBox crumbs = new HBox(6);
    private final CodeArea area = new CodeArea();
    private final FoldGutter foldGutter = new FoldGutter(area);
    private final CompletionPopup completion = new CompletionPopup(area);
    private final Label title = new Label();
    private final BooleanProperty dirty = new SimpleBooleanProperty(false);
    private final String untitledName;
    private Path path;
    private boolean crlf;
    private final Subscription highlighting;
    private final Subscription autoSaving;

    private EditorTab(Path path, String text, boolean crlf, int fontSize) {
        this.path = path;
        this.crlf = crlf;
        this.untitledName = path == null ? "Untitled" + untitledCounter++ + ".java" : null;

        area.setParagraphGraphicFactory(foldGutter);
        setFontSize(fontSize);
        highlighting = area.multiPlainChanges()
                .successionEnds(Duration.ofMillis(60))
                .subscribe(ignore -> rehighlight());
        area.replaceText(0, 0, text);
        area.moveTo(0);
        area.getUndoManager().forgetHistory();
        area.getUndoManager().mark();
        UndoManager<?> um = area.getUndoManager();
        um.atMarkedPositionProperty().addListener((obs, was, atMark) -> {
            dirty.set(!atMark);
            refreshTitle();
        });

        completion.setPathSupplier(() -> this.path);
        installKeyHandling();

        // round close button (circle with an X), a little apart from the file name
        javafx.scene.shape.SVGPath x = new javafx.scene.shape.SVGPath();
        x.setContent("M0 0 L6 6 M6 0 L0 6");
        x.getStyleClass().add("npj-close-x");
        javafx.scene.layout.StackPane close = new javafx.scene.layout.StackPane(x);
        close.getStyleClass().add("npj-close");
        close.setMinSize(18, 18);
        close.setPrefSize(18, 18);
        close.setMaxSize(18, 18);
        close.setOnMouseClicked(e -> {
            if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                closeAction.run();
                e.consume();
            }
        });
        HBox header = new HBox(10, title, close);
        header.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        setGraphic(header);
        setText(null);
        crumbs.getStyleClass().add("breadcrumb");
        crumbs.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        VirtualizedScrollPane<CodeArea> scroll = new VirtualizedScrollPane<>(area);
        VBox content = new VBox(crumbs, scroll);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        setContent(content);
        refreshTitle();
        Platform.runLater(this::rehighlight);

        // auto save (Settings): one second after the last edit, only for files that already have a name
        autoSaving = area.multiPlainChanges()
                .successionEnds(Duration.ofMillis(1000))
                .subscribe(ignore -> {
                    if (autoSave && dirty.get() && this.path != null) {
                        autoSaveAction.run();
                    }
                });
    }

    /** Colours are worked out on a background thread and applied when ready, so typing in a big file never stalls. */
    private void rehighlight() {
        final String text = area.getText();
        final long gen = ++highlightGeneration;
        HIGHLIGHTER.execute(() -> {
            if (gen != highlightGeneration) {
                return;
            }
            var spans = JavaHighlighter.compute(text);
            var folds = FoldRegions.compute(text);
            Platform.runLater(() -> {
                if (gen == highlightGeneration && area.getLength() == text.length()) {
                    area.setStyleSpans(0, spans);
                    foldGutter.setRegions(folds);
                }
            });
        });
    }

    // ------------------------------------------------------------------ construction / IO

    static EditorTab open(Path file, int fontSize) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("'" + file.getFileName() + "' is not valid UTF-8 text and was not opened, "
                    + "to avoid corrupting it when saving.");
        }
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        boolean crlf = text.contains("\r\n");
        return new EditorTab(file, text.replace("\r\n", "\n"), crlf, fontSize);
    }

    static EditorTab untitled(String template, int fontSize) {
        EditorTab t = new EditorTab(null, template, false, fontSize);
        t.dirty.set(false);
        return t;
    }

    /** What the round close button on the tab does (the window asks about unsaved changes first). */
    void setCloseAction(Runnable r) {
        closeAction = r;
    }

    /** What to do when the auto save timer fires (the window saves this tab). */
    void setAutoSaveAction(Runnable r) {
        autoSaveAction = r;
    }

    void requestClose() {
        closeAction.run();
    }

    Path path() {
        return path;
    }

    boolean isUntitled() {
        return path == null;
    }

    String displayName() {
        return path != null ? path.getFileName().toString() : untitledName;
    }

    boolean isDirty() {
        return dirty.get();
    }

    CodeArea area() {
        return area;
    }

    String text() {
        return area.getText();
    }

    /** Writes the buffer to {@code target} (atomically, UTF-8, original line endings) and adopts it as the file. */
    void saveTo(Path target) throws IOException {
        String out = crlf ? area.getText().replace("\n", "\r\n") : area.getText();
        Path dir = target.toAbsolutePath().getParent();
        Path tmp = Files.createTempFile(dir, ".npjava-", ".tmp");
        try {
            Files.writeString(tmp, out, StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
        this.path = target;
        area.getUndoManager().mark();
        dirty.set(false);
        refreshTitle();
    }

    void save() throws IOException {
        if (path == null) {
            throw new IllegalStateException("untitled");
        }
        saveTo(path);
    }

    /** Called after the file was renamed or moved on disk. */
    void pathChanged(Path newPath) {
        this.path = newPath;
        refreshTitle();
    }

    void dispose() {
        completion.hide();
        highlighting.unsubscribe();
        autoSaving.unsubscribe();
    }

    private void refreshTitle() {
        title.setText((dirty.get() ? "\u25CF " : "") + displayName());
        setText((dirty.get() ? "\u25CF " : "") + displayName());   // for the tab list; the header hides it (graphic-only)
        title.setTooltip(new Tooltip(path != null ? path.toString() : "Not saved yet"));
        title.setGraphic(Icons.forName(displayName(), false, 14));
        title.setGraphicTextGap(6);
        refreshCrumbs();
    }

    /** "BCASEM5 > DIVB > SEM5.class": the folders from the project folder down to this file. */
    private void refreshCrumbs() {
        crumbs.getChildren().clear();
        if (path == null) {
            crumbs.getChildren().add(crumb(displayName(), true));
            return;
        }
        Path abs = path.toAbsolutePath().normalize();
        Path root = rootSupplier.get();
        List<String> parts = new ArrayList<>();
        Path rel = abs;
        if (root != null && abs.startsWith(root) && !abs.equals(root)) {
            rel = root.relativize(abs);
        } else if (abs.getRoot() != null) {
            parts.add(abs.getRoot().toString());
        }
        for (Path n : rel) {
            parts.add(n.toString());
        }
        for (int i = 0; i < parts.size(); i++) {
            boolean last = i == parts.size() - 1;
            if (i > 0) {
                Label sep = new Label("\u203A");
                sep.getStyleClass().add("crumb-sep");
                crumbs.getChildren().add(sep);
            }
            crumbs.getChildren().add(crumb(parts.get(i), last));
        }
    }

    private static Label crumb(String text, boolean last) {
        Label l = new Label(text);
        l.getStyleClass().add(last ? "crumb-last" : "crumb");
        if (last) {
            l.setGraphic(Icons.forName(text, false, 14));
            l.setGraphicTextGap(6);
        }
        return l;
    }

    void setFontSize(int px) {
        area.setStyle(Fonts.style(px));
    }

    // ------------------------------------------------------------------ navigation

    void goToLine(int line, int column) {
        int p = Math.max(0, Math.min(line - 1, area.getParagraphs().size() - 1));
        int maxCol = area.getParagraphLength(p);
        area.moveTo(p, Math.max(0, Math.min(column - 1, maxCol)));
        area.requestFollowCaret();
        area.requestFocus();
    }

    /** Moves to line/column (1-based) and selects {@code length} characters: used by Find in Files. */
    void goToMatch(int line, int column, int length) {
        int p = Math.max(0, Math.min(line - 1, area.getParagraphs().size() - 1));
        int col = Math.max(0, Math.min(column - 1, area.getParagraphLength(p)));
        area.moveTo(p, col);
        int pos = area.getCaretPosition();
        area.selectRange(pos, Math.min(area.getLength(), pos + length));
        area.requestFollowCaret();
        area.requestFocus();
    }

    boolean hasSelection() {
        return area.getSelection().getLength() > 0;
    }

    void copy() {
        area.copy();
    }

    void cut() {
        area.cut();
    }

    void paste() {
        area.paste();
    }

    /** The menu shown on a right click in the code. */
    void setEditorMenu(javafx.scene.control.ContextMenu menu) {
        area.setContextMenu(menu);
    }

    String selectedText() {
        return area.getSelectedText();
    }

    void focusEditor() {
        area.requestFocus();
    }

    // ------------------------------------------------------------------ editing commands

    void format() {
        int para = area.getCurrentParagraph();
        int col = area.getCaretColumn();
        String formatted = JavaFormatter.format(area.getText());
        if (!formatted.equals(area.getText())) {
            area.replaceText(0, area.getLength(), formatted);
        }
        int p = Math.min(para, area.getParagraphs().size() - 1);
        area.moveTo(p, Math.min(col, area.getParagraphLength(p)));
        area.requestFollowCaret();
    }

    void toggleComment() {
        int[] range = selectedParagraphs();
        boolean allCommented = true;
        boolean any = false;
        for (int p = range[0]; p <= range[1]; p++) {
            String s = area.getText(p);
            if (s.isBlank()) {
                continue;
            }
            any = true;
            if (!s.stripLeading().startsWith("//")) {
                allCommented = false;
            }
        }
        if (!any) {
            return;
        }
        for (int p = range[1]; p >= range[0]; p--) {
            String s = area.getText(p);
            if (s.isBlank()) {
                continue;
            }
            int lead = s.length() - s.stripLeading().length();
            int abs = area.getAbsolutePosition(p, lead);
            if (allCommented) {
                int n = s.startsWith("// ", lead) ? 3 : 2;
                area.deleteText(abs, abs + n);
            } else {
                area.insertText(abs, "// ");
            }
        }
    }

    private int[] selectedParagraphs() {
        var sel = area.getSelection();
        int a = area.offsetToPosition(sel.getStart(), Bias.Forward).getMajor();
        int b = area.offsetToPosition(sel.getEnd(), Bias.Backward).getMajor();
        return new int[]{Math.min(a, b), Math.max(a, b)};
    }

    private void indentLines(boolean outdent) {
        int[] r = selectedParagraphs();
        for (int p = r[1]; p >= r[0]; p--) {
            int start = area.getAbsolutePosition(p, 0);
            if (outdent) {
                String s = area.getText(p);
                int n = 0;
                while (n < INDENT.length() && n < s.length() && s.charAt(n) == ' ') {
                    n++;
                }
                if (n > 0) {
                    area.deleteText(start, start + n);
                }
            } else if (!area.getText(p).isEmpty()) {
                area.insertText(start, INDENT);
            }
        }
    }

    // ------------------------------------------------------------------ key handling

    private void installKeyHandling() {
        KeyCodeCombination ctrlSpace = new KeyCodeCombination(KeyCode.SPACE, KeyCombination.CONTROL_DOWN);
        area.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (completion.handleKey(e)) {
                e.consume();
                return;
            }
            if (e.getCode() == KeyCode.BACK_SPACE && completion.isShowing()) {
                completion.scheduleRefresh();
            }
            if (ctrlSpace.match(e)) {
                completion.triggerManual();
                e.consume();
            } else if (e.getCode() == KeyCode.ENTER && !e.isControlDown() && !e.isAltDown() && !e.isMetaDown()) {
                autoIndentNewline();
                e.consume();
            } else if (e.getCode() == KeyCode.TAB && !e.isControlDown() && !e.isAltDown()) {
                // "sout" + Tab, "psvm" + Tab ... write the full code; otherwise Tab indents as before
                if (e.isShiftDown() || area.getSelection().getLength() > 0 || !completion.expandSnippetAtCaret()) {
                    handleTab(e.isShiftDown());
                }
                e.consume();
            }
        });
        area.addEventFilter(KeyEvent.KEY_TYPED, e -> {
            String ch = e.getCharacter();
            if (ch == null || ch.length() != 1 || (e.isControlDown() && !e.isAltDown()) || e.isMetaDown()) {
                return; // note: Ctrl+Alt together is AltGr on many keyboard layouts and must still type characters
            }
            char c = ch.charAt(0);
            int pos = area.getCaretPosition();
            String text = area.getText();
            char next = pos < text.length() ? text.charAt(pos) : '\0';
            boolean hasSelection = area.getSelection().getLength() > 0;
            if ((c == '(' || c == '[' || c == '{') && !hasSelection
                    && (next == '\0' || Character.isWhitespace(next) || next == ')' || next == ']' || next == '}')) {
                char close = c == '(' ? ')' : c == '[' ? ']' : '}';
                area.insertText(pos, "" + c + close);
                area.moveTo(pos + 1);
                e.consume();
            } else if ((c == ')' || c == ']' || c == '}') && !hasSelection) {
                if (next == c) {
                    area.moveTo(pos + 1); // type over an auto-inserted closing bracket
                    e.consume();
                } else if (c == '}') {
                    dedentClosingBrace(pos);
                }
            }
            completion.onTyped(c);
        });
    }

    /** Opens the suggestion popup (Ctrl+Space / Edit menu). */
    void completeWord() {
        completion.triggerManual();
    }

    private void dedentClosingBrace(int pos) {
        int para = area.getCurrentParagraph();
        int col = area.getCaretColumn();
        String before = area.getText(para).substring(0, col);
        if (!before.isEmpty() && before.isBlank() && before.length() >= INDENT.length()) {
            area.deleteText(pos - INDENT.length(), pos);
        }
    }

    private void handleTab(boolean shift) {
        boolean multi = area.getSelection().getLength() > 0 && selectedParagraphs()[0] != selectedParagraphs()[1];
        if (shift || multi) {
            indentLines(shift);
        } else {
            int col = area.getCaretColumn();
            area.replaceSelection(" ".repeat(INDENT.length() - (col % INDENT.length())));
        }
    }

    private void autoIndentNewline() {
        int para = area.getCurrentParagraph();
        int col = area.getCaretColumn();
        String line = area.getText(para);
        String before = line.substring(0, Math.min(col, line.length()));
        String after = line.substring(Math.min(col, line.length()));
        int lead = line.length() - line.stripLeading().length();
        String indent = line.substring(0, lead);
        boolean opens = before.stripTrailing().endsWith("{");
        boolean splitsBraces = opens && after.stripLeading().startsWith("}");
        StringBuilder ins = new StringBuilder("\n").append(indent);
        if (opens) {
            ins.append(INDENT);
        }
        int caretBack = 0;
        if (splitsBraces) {
            ins.append("\n").append(indent);
            caretBack = indent.length() + 1;
        }
        area.replaceSelection(ins.toString());
        if (caretBack > 0) {
            area.moveTo(area.getCaretPosition() - caretBack);
        }
        area.requestFollowCaret();
    }
}
