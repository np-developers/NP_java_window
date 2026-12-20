package com.npjava.ui;

import com.npjava.core.terminal.TerminalKeys;
import com.npjava.core.terminal.TerminalScreen;
import com.pty4j.PtyProcess;
import com.pty4j.PtyProcessBuilder;
import com.pty4j.WinSize;
import javafx.application.Platform;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontPosture;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * A real terminal: the shell runs on a pseudo terminal (ConPTY on Windows, via pty4j), its output is interpreted by
 * {@link TerminalScreen} (colors, cursor, full-screen programs) and drawn on a canvas. Keyboard input goes to the
 * shell exactly like in a console window: arrow-key history, Tab completion, Ctrl+C, PSReadLine, ...
 */
final class PtyTerminal extends Pane {

    private static boolean dark = true;
    private static String family;

    static void setDark(boolean isDark) {
        dark = isDark;
    }

    private static final Color BG_DARK = Color.web("#16141c");
    private static final Color FG_DARK = Color.web("#d4d0e0");
    private static final Color BG_LIGHT = Color.web("#ffffff");
    private static final Color FG_LIGHT = Color.web("#333333");
    private static final Color[] ANSI_DARK = web("#000000", "#cd3131", "#0dbc79", "#e5e510", "#2472c8", "#bc3fbc", "#11a8cd", "#e5e5e5",
            "#666666", "#f14c4c", "#23d18b", "#f5f543", "#3b8eea", "#d670d6", "#29b8db", "#e5e5e5");
    private static final Color[] ANSI_LIGHT = web("#000000", "#cd3131", "#00bc00", "#949800", "#0451a5", "#bc05bc", "#0598bc", "#555555",
            "#666666", "#cd3131", "#14ce14", "#b5ba00", "#0451a5", "#bc05bc", "#0598bc", "#a5a5a5");

    private static Color[] web(String... values) {
        Color[] out = new Color[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = Color.web(values[i]);
        }
        return out;
    }

    private final Canvas canvas = new Canvas();
    private final TerminalScreen screen = new TerminalScreen(80, 24);
    private final AtomicBoolean repaintQueued = new AtomicBoolean();
    private Font font;
    private Font bold;
    private Font italic;
    private Font boldItalic;
    private double cw = 8;
    private double ch = 16;
    private double baseline = 12;
    private int fontSize;
    private int scrollOffset;
    private int lastScrollback;
    private boolean hasSelection;
    private int selStartRow;
    private int selStartCol;
    private int selEndRow;
    private int selEndCol;

    private volatile PtyProcess pty;
    private volatile OutputStream ptyIn;
    private volatile boolean exited;
    private Runnable pendingStart;
    private Runnable relaunch;

    PtyTerminal(int fontSize) {
        this.fontSize = fontSize;
        getChildren().add(canvas);
        setMinSize(0, 0);
        setFocusTraversable(true);
        applyFont();
        setOnKeyPressed(this::onPressed);
        setOnKeyTyped(this::onTyped);
        setOnMousePressed(this::onMousePressed);
        addEventHandler(ContextMenuEvent.CONTEXT_MENU_REQUESTED, this::onContextMenu);
        setOnMouseDragged(this::onMouseDragged);
        setOnScroll(this::onScroll);
        focusedProperty().addListener((o, was, now) -> requestRepaint());
    }

    // ------------------------------------------------------------------ process

    /** Starts the shell as soon as the component has a size. {@code onFailure} is called on the FX thread. */
    void start(List<String> command, Path dir, Path jdkHome, Consumer<Throwable> onFailure) {
        Runnable launch = () -> launch(command, dir, jdkHome, onFailure);
        relaunch = launch;
        if (getWidth() > 40 && getHeight() > 40) {
            launch.run();
        } else {
            pendingStart = launch;
        }
    }

    private void launch(List<String> command, Path dir, Path jdkHome, Consumer<Throwable> onFailure) {
        exited = false;
        try {
            Map<String, String> env = new HashMap<>(System.getenv());
            env.put("TERM", "xterm-256color");
            env.put("COLORTERM", "truecolor");
            if (jdkHome != null) {
                env.put("JAVA_HOME", jdkHome.toString());
                String key = env.keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
                String old = env.get(key);
                env.put(key, jdkHome.resolve("bin") + (old == null ? "" : File.pathSeparator + old));
            }
            PtyProcess p = new PtyProcessBuilder(command.toArray(new String[0]))
                    .setEnvironment(env)
                    .setDirectory(dir.toString())
                    .setInitialColumns(screen.cols())
                    .setInitialRows(screen.rows())
                    .start();
            pty = p;
            ptyIn = p.getOutputStream();
            screen.setResponder(this::send);
            Thread reader = new Thread(() -> pump(p), "npjava-pty-reader");
            reader.setDaemon(true);
            reader.start();
            Thread waiter = new Thread(() -> {
                int code = -1;
                try {
                    code = p.waitFor();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                exited = true;
                screen.write("\r\n\u001b[90m[Process exited with code " + code + ". Press Enter to restart]\u001b[0m\r\n");
                requestRepaint();
            }, "npjava-pty-waiter");
            waiter.setDaemon(true);
            waiter.start();
        } catch (Throwable t) {
            Platform.runLater(() -> onFailure.accept(t));
        }
    }

    private void pump(PtyProcess p) {
        try (Reader r = new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8)) {
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) >= 0) {
                screen.write(new String(buf, 0, n));
                requestRepaint();
            }
        } catch (IOException ignored) {
            // shell ended
        }
    }

    private synchronized void send(String s) {
        OutputStream out = ptyIn;
        if (out == null || exited) {
            return;
        }
        try {
            out.write(s.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException ignored) {
            // shell ended
        }
    }

    void kill() {
        PtyProcess p = pty;
        if (p != null) {
            p.destroyForcibly();
        }
    }

    // ------------------------------------------------------------------ font and size

    void setFontSize(int px) {
        fontSize = px;
        applyFont();
        syncSize();
        requestRepaint();
    }

    private static synchronized String pickFamily() {
        if (family == null) {
            List<String> installed = Font.getFamilies();
            family = "Monospaced";
            for (String f : List.of("Cascadia Mono", "Cascadia Code", "Consolas", "Menlo", "DejaVu Sans Mono", "Courier New")) {
                if (installed.contains(f)) {
                    family = f;
                    break;
                }
            }
        }
        return family;
    }

    private void applyFont() {
        String chosen = Fonts.usableFamily();
        String f = chosen != null ? chosen : pickFamily();
        font = Font.font(f, fontSize);
        bold = Font.font(f, FontWeight.BOLD, fontSize);
        italic = Font.font(f, FontPosture.ITALIC, fontSize);
        boldItalic = Font.font(f, FontWeight.BOLD, FontPosture.ITALIC, fontSize);
        Text probe = new Text("M");
        probe.setFont(font);
        cw = Math.max(4, probe.getLayoutBounds().getWidth());
        ch = Math.max(8, Math.ceil(probe.getLayoutBounds().getHeight()));
        baseline = probe.getBaselineOffset();
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(Math.max(1, getWidth()));
        canvas.setHeight(Math.max(1, getHeight()));
        syncSize();
        if (pendingStart != null && getWidth() > 40 && getHeight() > 40) {
            Runnable r = pendingStart;
            pendingStart = null;
            r.run();
        }
        requestRepaint();
    }

    private void syncSize() {
        int cols = Math.max(2, (int) (getWidth() / cw));
        int rows = Math.max(1, (int) (getHeight() / ch));
        if (cols != screen.cols() || rows != screen.rows()) {
            screen.resize(cols, rows);
            PtyProcess p = pty;
            if (p != null) {
                try {
                    p.setWinSize(new WinSize(cols, rows));
                } catch (RuntimeException ignored) {
                    // process already gone
                }
            }
        }
    }

    // ------------------------------------------------------------------ keyboard

    private void onPressed(KeyEvent e) {
        KeyCode code = e.getCode();
        boolean ctrl = e.isControlDown();
        boolean alt = e.isAltDown();
        boolean shift = e.isShiftDown();

        if (exited && code == KeyCode.ENTER) {
            screen.write("\u001bc");
            scrollOffset = 0;
            if (relaunch != null) {
                relaunch.run();
            }
            e.consume();
            return;
        }
        if (ctrl && shift && code == KeyCode.C || ctrl && !shift && code == KeyCode.C && hasSelection) {
            copySelection();
            e.consume();
            return;
        }
        if (ctrl && code == KeyCode.V || shift && code == KeyCode.INSERT) {
            paste();
            e.consume();
            return;
        }
        if (shift && !ctrl && (code == KeyCode.PAGE_UP || code == KeyCode.PAGE_DOWN)) {
            scrollBy((code == KeyCode.PAGE_UP ? 1 : -1) * Math.max(1, screen.rows() - 1));
            e.consume();
            return;
        }
        String seq = TerminalKeys.special(code.name(), ctrl, alt, shift, screen.appCursorKeys());
        if (seq == null && ctrl && !alt) {
            if (code.isLetterKey()) {
                seq = TerminalKeys.control(code.getName().charAt(0));
            } else if (code == KeyCode.SPACE) {
                seq = "\0";
            }
        }
        if (seq != null) {
            userInput(seq);
            e.consume();
        }
    }

    private void onTyped(KeyEvent e) {
        String ch = e.getCharacter();
        if (ch == null || ch.isEmpty()) {
            return;
        }
        char c = ch.charAt(0);
        e.consume();
        if (c < 0x20 || c == 0x7f || e.isControlDown() && !e.isAltDown() || e.isMetaDown()) {
            return;
        }
        userInput(e.isAltDown() && !e.isControlDown() ? "\u001b" + ch : ch);
    }

    private void userInput(String s) {
        scrollOffset = 0;
        hasSelection = false;
        send(s);
        requestRepaint();
    }

    // ------------------------------------------------------------------ mouse, selection, clipboard

    private int absRow(double y) {
        int row = Math.max(0, Math.min(screen.rows() - 1, (int) (y / ch)));
        return screen.scrollbackSize() - scrollOffset + row;
    }

    private int col(double x) {
        return Math.max(0, Math.min(screen.cols() - 1, (int) (x / cw)));
    }

    private void onMousePressed(MouseEvent e) {
        requestFocus();
        // The parent TabPane would otherwise grab the focus when this event bubbles up to it.
        Platform.runLater(this::requestFocus);
        e.consume();
        if (e.getButton() == MouseButton.SECONDARY) {
            return;   // the right-click menu opens on release (onContextMenu)
        }
        if (e.getButton() == MouseButton.PRIMARY) {
            selStartRow = absRow(e.getY());
            selStartCol = col(e.getX());
            selEndRow = selStartRow;
            selEndCol = selStartCol;
            hasSelection = false;
            requestRepaint();
        }
    }

    // ------------------------------------------------------------------ right-click menu

    private javafx.scene.control.ContextMenu menu;
    private javafx.scene.control.MenuItem copyItem;

    /** Right-click menu: Copy, Paste, then New (terminal), Close (this terminal) and Hide (the bottom panel). */
    void installMenu(Runnable newTerminal, Runnable close, Runnable hide) {
        copyItem = new javafx.scene.control.MenuItem("Copy");
        copyItem.setOnAction(e -> {
            copySelection();
            hasSelection = false;
            requestRepaint();
        });
        javafx.scene.control.MenuItem pasteItem = new javafx.scene.control.MenuItem("Paste");
        pasteItem.setOnAction(e -> {
            paste();
            requestFocus();
        });
        javafx.scene.control.MenuItem newItem = new javafx.scene.control.MenuItem("New");
        newItem.setOnAction(e -> newTerminal.run());
        javafx.scene.control.MenuItem closeItem = new javafx.scene.control.MenuItem("Close");
        closeItem.setOnAction(e -> close.run());
        javafx.scene.control.MenuItem hideItem = new javafx.scene.control.MenuItem("Hide");
        hideItem.setOnAction(e -> hide.run());
        menu = new javafx.scene.control.ContextMenu(copyItem, pasteItem, new javafx.scene.control.SeparatorMenuItem(),
                newItem, closeItem, hideItem);
        menu.getStyleClass().add("compact-menu");
    }

    private void onContextMenu(ContextMenuEvent e) {
        e.consume();
        if (menu == null) {
            return;
        }
        copyItem.setDisable(!hasSelection);
        menu.show(this, e.getScreenX(), e.getScreenY());
    }

    private void onMouseDragged(MouseEvent e) {
        if (e.getButton() != MouseButton.PRIMARY) {
            return;
        }
        selEndRow = absRow(e.getY());
        selEndCol = col(e.getX());
        hasSelection = selStartRow != selEndRow || selStartCol != selEndCol;
        requestRepaint();
    }

    private void onScroll(ScrollEvent e) {
        int lines = (int) Math.signum(e.getDeltaY()) * 3;
        if (lines == 0) {
            return;
        }
        if (screen.altScreen()) {
            userInput((lines > 0 ? "\u001b[A" : "\u001b[B").repeat(3));
        } else {
            scrollBy(lines);
        }
        e.consume();
    }

    private void scrollBy(int lines) {
        scrollOffset = Math.max(0, Math.min(screen.scrollbackSize(), scrollOffset + lines));
        requestRepaint();
    }

    private void copySelection() {
        if (!hasSelection) {
            return;
        }
        boolean forward = selStartRow < selEndRow || selStartRow == selEndRow && selStartCol <= selEndCol;
        int r1 = forward ? selStartRow : selEndRow;
        int c1 = forward ? selStartCol : selEndCol;
        int r2 = forward ? selEndRow : selStartRow;
        int c2 = forward ? selEndCol : selStartCol;
        ClipboardContent content = new ClipboardContent();
        content.putString(screen.text(r1, c1, r2, c2 + 1).stripTrailing());
        Clipboard.getSystemClipboard().setContent(content);
    }

    private void paste() {
        String text = Clipboard.getSystemClipboard().getString();
        if (text != null && !text.isEmpty()) {
            userInput(TerminalKeys.paste(text, screen.bracketedPaste()));
        }
    }

    // ------------------------------------------------------------------ drawing

    void repaint() {
        requestRepaint();
    }

    private void requestRepaint() {
        if (repaintQueued.compareAndSet(false, true)) {
            Platform.runLater(() -> {
                repaintQueued.set(false);
                paint();
            });
        }
    }

    private void paint() {
        GraphicsContext g = canvas.getGraphicsContext2D();
        Color defBg = dark ? BG_DARK : BG_LIGHT;
        Color defFg = dark ? FG_DARK : FG_LIGHT;
        g.setFill(defBg);
        g.fillRect(0, 0, canvas.getWidth(), canvas.getHeight());
        synchronized (screen) {
            int sb = screen.scrollbackSize();
            int rows = screen.rows();
            int cols = screen.cols();
            if (scrollOffset > 0 && sb > lastScrollback) {
                scrollOffset += sb - lastScrollback;
            }
            lastScrollback = sb;
            scrollOffset = screen.altScreen() ? 0 : Math.max(0, Math.min(scrollOffset, sb));
            int viewTop = sb - scrollOffset;
            for (int r = 0; r < rows; r++) {
                int abs = viewTop + r;
                if (abs >= 0) {
                    drawLine(g, screen.line(abs), r, cols, defBg, defFg);
                }
            }
            drawSelection(g, viewTop, rows, cols);
            if (scrollOffset == 0 && screen.cursorVisible()) {
                double cx = screen.cursorX() * cw;
                double cy = screen.cursorY() * ch;
                if (isFocused()) {
                    g.setFill(dark ? Color.rgb(196, 168, 255, 0.75) : Color.rgb(0, 0, 0, 0.55));
                    g.fillRect(cx, cy, cw, ch);
                } else {
                    g.setStroke(dark ? Color.rgb(196, 168, 255) : Color.BLACK);
                    g.strokeRect(cx + 0.5, cy + 0.5, cw - 1, ch - 1);
                }
            }
        }
    }

    private void drawLine(GraphicsContext g, TerminalScreen.Line l, int row, int cols, Color defBg, Color defFg) {
        double y = row * ch;
        int c = 0;
        while (c < cols) {
            int attr = l.attr[c];
            Color[] colors = colorsOf(l, c, defBg, defFg);
            int key = attr & (TerminalScreen.BOLD | TerminalScreen.ITALIC | TerminalScreen.UNDERLINE | TerminalScreen.STRIKE | TerminalScreen.DIM);
            int end = c + 1;
            while (end < cols && (l.attr[end] & (TerminalScreen.BOLD | TerminalScreen.ITALIC | TerminalScreen.UNDERLINE | TerminalScreen.STRIKE | TerminalScreen.DIM)) == key
                    && sameColors(colors, colorsOf(l, end, defBg, defFg))) {
                end++;
            }
            double x = c * cw;
            double w = (end - c) * cw;
            if (colors[1] != null) {
                g.setFill(colors[1]);
                g.fillRect(x, y, w + 0.5, ch + 0.5);
            }
            StringBuilder text = new StringBuilder();
            boolean visible = false;
            boolean wide = false;
            for (int k = c; k < end; k++) {
                int cp = l.cp[k] == 0 ? ' ' : l.cp[k];
                text.appendCodePoint(cp);
                visible |= cp != ' ';
                wide |= cp > 0x2000;
            }
            if (visible) {
                Color fg = (key & TerminalScreen.DIM) != 0 ? colors[0].deriveColor(0, 1, 1, 0.6) : colors[0];
                g.setFill(fg);
                boolean b = (key & TerminalScreen.BOLD) != 0;
                boolean it = (key & TerminalScreen.ITALIC) != 0;
                g.setFont(b && it ? boldItalic : b ? bold : it ? italic : font);
                if (wide) {
                    for (int k = c; k < end; k++) {
                        if (l.cp[k] > ' ') {
                            g.fillText(new String(Character.toChars(l.cp[k])), k * cw, y + baseline);
                        }
                    }
                } else {
                    g.fillText(text.toString(), x, y + baseline);
                }
                if ((key & TerminalScreen.UNDERLINE) != 0) {
                    g.setStroke(fg);
                    g.strokeLine(x, y + ch - 1.5, x + w, y + ch - 1.5);
                }
                if ((key & TerminalScreen.STRIKE) != 0) {
                    g.setStroke(fg);
                    g.strokeLine(x, y + ch / 2, x + w, y + ch / 2);
                }
            }
            c = end;
        }
    }

    private static boolean sameColors(Color[] a, Color[] b) {
        return a[0].equals(b[0]) && java.util.Objects.equals(a[1], b[1]);
    }

    /** @return {foreground, background or null for the default background} */
    private Color[] colorsOf(TerminalScreen.Line l, int c, Color defBg, Color defFg) {
        boolean inverse = (l.attr[c] & TerminalScreen.INVERSE) != 0;
        int fv = l.fg[c];
        int bv = l.bg[c];
        Color fg = fv == TerminalScreen.DEFAULT ? defFg : color(fv);
        Color bg = bv == TerminalScreen.DEFAULT ? null : color(bv);
        if (inverse) {
            Color newFg = bg != null ? bg : defBg;
            bg = fg;
            fg = newFg;
        }
        return new Color[]{fg, bg};
    }

    private Color color(int v) {
        if ((v & TerminalScreen.RGB_FLAG) != 0) {
            return Color.rgb((v >> 16) & 255, (v >> 8) & 255, v & 255);
        }
        if (v < 16) {
            return (dark ? ANSI_DARK : ANSI_LIGHT)[Math.max(0, v)];
        }
        if (v < 232) {
            int n = v - 16;
            return Color.rgb(level(n / 36), level((n / 6) % 6), level(n % 6));
        }
        int gray = 8 + (v - 232) * 10;
        return Color.rgb(gray, gray, gray);
    }

    private static int level(int i) {
        return i == 0 ? 0 : 55 + 40 * i;
    }

    private void drawSelection(GraphicsContext g, int viewTop, int rows, int cols) {
        if (!hasSelection) {
            return;
        }
        boolean forward = selStartRow < selEndRow || selStartRow == selEndRow && selStartCol <= selEndCol;
        int r1 = forward ? selStartRow : selEndRow;
        int c1 = forward ? selStartCol : selEndCol;
        int r2 = forward ? selEndRow : selStartRow;
        int c2 = forward ? selEndCol : selStartCol;
        g.setFill(dark ? Color.rgb(91, 70, 160, 0.7) : Color.rgb(173, 214, 255, 0.75));
        for (int r = 0; r < rows; r++) {
            int abs = viewTop + r;
            if (abs < r1 || abs > r2) {
                continue;
            }
            int a = abs == r1 ? c1 : 0;
            int b = abs == r2 ? c2 : cols - 1;
            g.fillRect(a * cw, r * ch, (b - a + 1) * cw, ch);
        }
    }
}
