package com.npjava.ui;

import javafx.application.Platform;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.Caret;
import org.fxmisc.richtext.StyleClassedTextArea;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A console-like text area where program output and the user's typing live in the SAME area (no separate input box).
 *
 * <p>The text is split into two parts: everything before {@code outEnd} is output / already-sent input and can never be
 * edited; everything after it is the line the user is typing right now. Output that arrives while the user is typing is
 * inserted before the half-typed line, so prompts like {@code Enter a number: } never swallow what was typed.
 *
 * <p>The area itself stays non-editable; typing, Backspace, Enter and paste are handled here, so the protected part
 * cannot be damaged. Output may be written from any thread; it is coalesced so heavy output cannot flood the FX queue.
 */
abstract class InlineTerminal extends BorderPane {

    private static final int MAX_CHARS = 1_500_000;
    private static final int KEEP_CHARS = 1_000_000;

    private record Chunk(String style, String text) {}

    protected final StyleClassedTextArea area = new StyleClassedTextArea();
    private final List<Chunk> pending = new ArrayList<>();
    private final AtomicBoolean flushScheduled = new AtomicBoolean();
    private int outEnd;
    private boolean inputEnabled;

    InlineTerminal() {
        area.getStyleClass().add("console");
        area.setEditable(false);
        area.setWrapText(true);
        area.setShowCaret(Caret.CaretVisibility.ON);
        setCenter(new VirtualizedScrollPane<>(area));
        area.addEventFilter(KeyEvent.KEY_TYPED, this::onTyped);
        area.addEventFilter(KeyEvent.KEY_PRESSED, this::onPressed);
        area.setOnMouseClicked(e -> area.requestFocus());
    }

    // ------------------------------------------------------------------ hooks for subclasses

    /** The user pressed Enter; {@code line} is what they typed (without the line break). FX thread. */
    protected abstract void handleLine(String line);

    /** Ctrl+D. */
    protected void handleEndOfInput() { }

    /** Ctrl+C while nothing is selected. */
    protected void handleInterrupt() { }

    // ------------------------------------------------------------------ public API

    void setInputEnabled(boolean enabled) {
        inputEnabled = enabled;
        if (enabled) {
            area.requestFocus();
        } else if (area.getLength() > outEnd) {
            area.deleteText(outEnd, area.getLength());   // drop a half-typed line nobody will read
        }
    }

    void focusInput() {
        area.requestFocus();
        follow();
    }

    /** Right click menu of the output: Clear, Stop (while a program runs), Copy (the selection, or all output) and Hide (the bottom panel). */
    void installMenu(Runnable stop, javafx.beans.value.ObservableBooleanValue stopDisabled, Runnable hide) {
        javafx.scene.control.MenuItem clear = new javafx.scene.control.MenuItem("Clear");
        clear.setOnAction(e -> clear());
        javafx.scene.control.MenuItem stopItem = new javafx.scene.control.MenuItem("Stop");
        stopItem.setOnAction(e -> stop.run());
        stopItem.disableProperty().bind(stopDisabled);
        javafx.scene.control.MenuItem copy = new javafx.scene.control.MenuItem("Copy");
        copy.setOnAction(e -> {
            String text = area.getSelection().getLength() > 0 ? area.getSelectedText() : area.getText();
            javafx.scene.input.ClipboardContent content = new javafx.scene.input.ClipboardContent();
            content.putString(text);
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(content);
        });
        javafx.scene.control.MenuItem hideItem = new javafx.scene.control.MenuItem("Hide");
        hideItem.setOnAction(e -> hide.run());
        javafx.scene.control.ContextMenu menu = new javafx.scene.control.ContextMenu(clear, stopItem, copy,
                new javafx.scene.control.SeparatorMenuItem(), hideItem);
        menu.setOnShowing(e -> copy.setDisable(area.getLength() == 0));
        menu.getStyleClass().add("compact-menu");
        area.setContextMenu(menu);
    }

    void setFontSize(int px) {
        area.setStyle(Fonts.style(px));
    }

    /** Thread-safe. {@code style} is a CSS class from common.css (stdout, stderr, info, warn, stdin). */
    protected void write(String style, String text) {
        String clean = text.replace("\r\n", "\n").replace("\r", "").replace("\f", "");
        if (clean.isEmpty()) {
            return;
        }
        synchronized (pending) {
            pending.add(new Chunk(style, clean));
        }
        if (flushScheduled.compareAndSet(false, true)) {
            Platform.runLater(this::flush);
        }
    }

    void clear() {
        synchronized (pending) {
            pending.clear();
        }
        if (Platform.isFxApplicationThread()) {
            clearNow();
        } else {
            Platform.runLater(this::clearNow);
        }
    }

    // ------------------------------------------------------------------ internals

    private void clearNow() {
        area.clear();
        outEnd = 0;
    }

    private void flush() {
        flushScheduled.set(false);
        List<Chunk> batch;
        synchronized (pending) {
            batch = new ArrayList<>(pending);
            pending.clear();
        }
        for (Chunk c : batch) {
            int pos = outEnd;
            area.insertText(pos, c.text());
            area.setStyleClass(pos, pos + c.text().length(), c.style());
            outEnd += c.text().length();
        }
        if (area.getLength() > MAX_CHARS) {
            int cut = area.getLength() - KEEP_CHARS;
            area.deleteText(0, cut);
            outEnd = Math.max(0, outEnd - cut);
        }
        follow();
    }

    private void follow() {
        area.moveTo(area.getLength());
        area.requestFollowCaret();
    }

    private void typeText(String s) {
        int len = area.getLength();
        area.insertText(len, s);
        area.setStyleClass(len, len + s.length(), "stdin");
        follow();
    }

    private void backspace() {
        int len = area.getLength();
        if (len <= outEnd) {
            return;
        }
        int n = Character.isLowSurrogate(area.getText(len - 1, len).charAt(0)) && len - 2 >= outEnd ? 2 : 1;
        area.deleteText(len - n, len);
        follow();
    }

    private void submit() {
        int len = area.getLength();
        String line = area.getText(outEnd, len);
        area.appendText("\n");
        area.setStyleClass(len, len + 1, "stdin");
        outEnd = area.getLength();
        follow();
        handleLine(line);
    }

    private void paste() {
        String clip = Clipboard.getSystemClipboard().getString();
        if (clip == null || clip.isEmpty()) {
            return;
        }
        String[] lines = clip.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String part = lines[i].replaceAll("\\p{Cntrl}", "");
            if (!part.isEmpty()) {
                typeText(part);
            }
            if (i < lines.length - 1) {
                submit();
            }
        }
    }

    private void onTyped(KeyEvent e) {
        if (!inputEnabled) {
            return;
        }
        String ch = e.getCharacter();
        if (ch == null || ch.isEmpty()) {
            return;
        }
        char c = ch.charAt(0);
        if (c < 32 || c == 127) {
            return;                                   // Enter, Backspace, Ctrl+letter ...
        }
        if ((e.isControlDown() && !e.isAltDown()) || e.isMetaDown()) {
            return;                                   // Ctrl+Alt is AltGr on many layouts and must still type
        }
        typeText(ch);
        e.consume();
    }

    private void onPressed(KeyEvent e) {
        if (!inputEnabled) {
            return;
        }
        KeyCode code = e.getCode();
        boolean ctrl = e.isShortcutDown() && !e.isAltDown();
        if (code == KeyCode.ENTER && !ctrl) {
            submit();
            e.consume();
        } else if (code == KeyCode.BACK_SPACE && !ctrl) {
            backspace();
            e.consume();
        } else if (ctrl && code == KeyCode.V) {
            paste();
            e.consume();
        } else if (ctrl && code == KeyCode.D) {
            handleEndOfInput();
            e.consume();
        } else if (ctrl && code == KeyCode.C && area.getSelection().getLength() == 0) {
            handleInterrupt();
            e.consume();
        } else if (!ctrl && !e.isAltDown() && (code == KeyCode.DELETE || code == KeyCode.TAB)) {
            e.consume();
        }
    }
}
