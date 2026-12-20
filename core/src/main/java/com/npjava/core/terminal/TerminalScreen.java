package com.npjava.core.terminal;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * A VT100/xterm compatible screen buffer: it consumes the text a shell sends through a pseudo terminal (including
 * escape sequences for colors, cursor movement, erasing, scrolling, alternate screen ...) and keeps the resulting
 * grid of characters with their colors. It has no UI; a renderer draws {@link #line(int)}.
 *
 * <p>Colors are ints: {@link #DEFAULT}, a palette index 0..255, or {@code RGB_FLAG | 0xRRGGBB}.
 * All public methods are synchronized on this object; a renderer should hold the lock while it reads.
 */
public final class TerminalScreen {

    public static final int DEFAULT = -1;
    public static final int RGB_FLAG = 0x01000000;
    public static final int BOLD = 1;
    public static final int DIM = 2;
    public static final int ITALIC = 4;
    public static final int UNDERLINE = 8;
    public static final int INVERSE = 16;
    public static final int STRIKE = 32;

    private static final int MAX_SCROLLBACK = 5000;

    /** One row of cells. */
    public static final class Line {
        public final int[] cp;
        public final int[] fg;
        public final int[] bg;
        public final byte[] attr;

        Line(int cols) {
            cp = new int[cols];
            fg = new int[cols];
            bg = new int[cols];
            attr = new byte[cols];
            clear(0, cols, DEFAULT);
        }

        void clear(int from, int to, int bgColor) {
            for (int i = Math.max(0, from); i < Math.min(to, cp.length); i++) {
                cp[i] = ' ';
                fg[i] = DEFAULT;
                bg[i] = bgColor;
                attr[i] = 0;
            }
        }

        public String text() {
            StringBuilder sb = new StringBuilder();
            for (int c : cp) {
                sb.appendCodePoint(c == 0 ? ' ' : c);
            }
            int end = sb.length();
            while (end > 0 && sb.charAt(end - 1) == ' ') {
                end--;
            }
            return sb.substring(0, end);
        }
    }

    private enum State { GROUND, ESC, ESC_INTERMEDIATE, CSI, OSC, OSC_ESC, STRING_IGNORE, STRING_ESC }

    private int cols;
    private int rows;
    private Line[] main;
    private Line[] alt;
    private Line[] grid;
    private boolean altActive;
    private final List<Line> scrollback = new ArrayList<>();
    private int x;
    private int y;
    private int savedX;
    private int savedY;
    private int savedAltCursorX;
    private int savedAltCursorY;
    private boolean pendingWrap;
    private int curFg = DEFAULT;
    private int curBg = DEFAULT;
    private int curAttr;
    private int top;
    private int bottom;
    private boolean cursorVisible = true;
    private boolean autoWrap = true;
    private boolean appCursorKeys;
    private boolean bracketedPaste;
    private String title = "";
    private long version;
    private Consumer<String> responder = s -> { };

    private State state = State.GROUND;
    private final StringBuilder params = new StringBuilder();
    private final StringBuilder osc = new StringBuilder();
    private char privateMarker;
    private boolean[] tabs;

    public TerminalScreen(int cols, int rows) {
        this.cols = Math.max(2, cols);
        this.rows = Math.max(1, rows);
        main = newGrid(this.cols, this.rows);
        alt = newGrid(this.cols, this.rows);
        grid = main;
        bottom = this.rows - 1;
        resetTabs();
    }

    private static Line[] newGrid(int cols, int rows) {
        Line[] g = new Line[rows];
        for (int i = 0; i < rows; i++) {
            g[i] = new Line(cols);
        }
        return g;
    }

    private void resetTabs() {
        tabs = new boolean[cols];
        for (int i = 8; i < cols; i += 8) {
            tabs[i] = true;
        }
    }

    // ------------------------------------------------------------------ accessors

    /** Called with answers the terminal must send back to the program (cursor position reports etc.). */
    public synchronized void setResponder(Consumer<String> responder) {
        this.responder = responder;
    }

    public synchronized int cols() { return cols; }
    public synchronized int rows() { return rows; }
    public synchronized int cursorX() { return x; }
    public synchronized int cursorY() { return y; }
    public synchronized boolean cursorVisible() { return cursorVisible; }
    public synchronized boolean altScreen() { return altActive; }
    public synchronized boolean appCursorKeys() { return appCursorKeys; }
    public synchronized boolean bracketedPaste() { return bracketedPaste; }
    public synchronized String title() { return title; }
    public synchronized long version() { return version; }
    public synchronized int scrollbackSize() { return scrollback.size(); }

    /** Row {@code absRow}: 0..scrollbackSize()-1 are history, followed by the {@link #rows()} visible rows. */
    public synchronized Line line(int absRow) {
        if (absRow < scrollback.size()) {
            return scrollback.get(absRow);
        }
        return grid[Math.min(rows - 1, absRow - scrollback.size())];
    }

    /** Text between two cells (inclusive start, exclusive end), rows are absolute as in {@link #line}. */
    public synchronized String text(int fromRow, int fromCol, int toRow, int toCol) {
        StringBuilder sb = new StringBuilder();
        for (int r = fromRow; r <= toRow && r < scrollback.size() + rows; r++) {
            Line l = line(r);
            int a = r == fromRow ? fromCol : 0;
            int b = r == toRow ? Math.min(toCol, l.cp.length) : l.cp.length;
            StringBuilder row = new StringBuilder();
            for (int c = Math.max(0, a); c < b; c++) {
                row.appendCodePoint(l.cp[c] == 0 ? ' ' : l.cp[c]);
            }
            String t = row.toString();
            sb.append(r == toRow ? t : t.stripTrailing());
            if (r != toRow) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ resize

    public synchronized void resize(int newCols, int newRows) {
        newCols = Math.max(2, newCols);
        newRows = Math.max(1, newRows);
        if (newCols == cols && newRows == rows) {
            return;
        }
        int shift = 0;
        if (!altActive && y >= newRows) {
            shift = y - newRows + 1;
        }
        Line[] newMain = newGrid(newCols, newRows);
        for (int r = 0; r < shift && r < rows; r++) {
            pushScrollback(main[r]);
        }
        for (int r = 0; r < newRows && r + shift < rows; r++) {
            copyLine(main[r + shift], newMain[r]);
        }
        Line[] newAlt = newGrid(newCols, newRows);
        for (int r = 0; r < newRows && r < rows; r++) {
            copyLine(alt[r], newAlt[r]);
        }
        main = newMain;
        alt = newAlt;
        grid = altActive ? alt : main;
        if (!altActive) {
            y = Math.max(0, y - shift);
        }
        cols = newCols;
        rows = newRows;
        x = Math.min(x, cols - 1);
        y = Math.min(y, rows - 1);
        top = 0;
        bottom = rows - 1;
        pendingWrap = false;
        resetTabs();
        version++;
    }

    private static void copyLine(Line from, Line to) {
        int n = Math.min(from.cp.length, to.cp.length);
        System.arraycopy(from.cp, 0, to.cp, 0, n);
        System.arraycopy(from.fg, 0, to.fg, 0, n);
        System.arraycopy(from.bg, 0, to.bg, 0, n);
        System.arraycopy(from.attr, 0, to.attr, 0, n);
    }

    private void pushScrollback(Line l) {
        scrollback.add(l);
        if (scrollback.size() > MAX_SCROLLBACK) {
            scrollback.remove(0);
        }
    }

    // ------------------------------------------------------------------ input

    public synchronized void write(String s) {
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            feed(cp);
        }
        version++;
    }

    private void feed(int c) {
        switch (state) {
            case GROUND -> ground(c);
            case ESC -> escape(c);
            case ESC_INTERMEDIATE -> state = State.GROUND; // charset designation: consume one final byte
            case CSI -> csiByte(c);
            case OSC -> {
                if (c == 7) {
                    oscDone();
                } else if (c == 0x1b) {
                    state = State.OSC_ESC;
                } else {
                    osc.appendCodePoint(c);
                }
            }
            case OSC_ESC -> {
                if (c == '\\') {
                    oscDone();
                } else {
                    state = State.GROUND;
                }
            }
            case STRING_IGNORE -> {
                if (c == 7) {
                    state = State.GROUND;
                } else if (c == 0x1b) {
                    state = State.STRING_ESC;
                }
            }
            case STRING_ESC -> state = c == '\\' ? State.GROUND : State.STRING_IGNORE;
        }
    }

    private void ground(int c) {
        switch (c) {
            case 0x1b -> state = State.ESC;
            case '\n', 0x0b, 0x0c -> lineFeed();
            case '\r' -> {
                x = 0;
                pendingWrap = false;
            }
            case '\b' -> {
                if (x > 0) {
                    x--;
                }
                pendingWrap = false;
            }
            case '\t' -> {
                int nx = x + 1;
                while (nx < cols - 1 && !tabs[nx]) {
                    nx++;
                }
                x = Math.min(nx, cols - 1);
                pendingWrap = false;
            }
            default -> {
                if (c >= 0x20 && c != 0x7f) {
                    printable(c);
                }
            }
        }
    }

    private void printable(int cp) {
        int type = Character.getType(cp);
        if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK || cp == 0x200d) {
            return;
        }
        if (pendingWrap && autoWrap) {
            x = 0;
            lineFeed();
        }
        pendingWrap = false;
        Line l = grid[y];
        l.cp[x] = cp;
        l.fg[x] = curFg;
        l.bg[x] = curBg;
        l.attr[x] = (byte) curAttr;
        if (x == cols - 1) {
            pendingWrap = true;
        } else {
            x++;
        }
    }

    private void lineFeed() {
        if (y == bottom) {
            scrollUp(1);
        } else if (y < rows - 1) {
            y++;
        }
        pendingWrap = false;
    }

    private void reverseIndex() {
        if (y == top) {
            scrollDown(1);
        } else if (y > 0) {
            y--;
        }
        pendingWrap = false;
    }

    private void scrollUp(int n) {
        for (int k = 0; k < n; k++) {
            Line removed = grid[top];
            if (!altActive && top == 0 && bottom == rows - 1) {
                pushScrollback(removed);
            }
            for (int r = top; r < bottom; r++) {
                grid[r] = grid[r + 1];
            }
            grid[bottom] = new Line(cols);
            grid[bottom].clear(0, cols, curBg);
        }
    }

    private void scrollDown(int n) {
        for (int k = 0; k < n; k++) {
            for (int r = bottom; r > top; r--) {
                grid[r] = grid[r - 1];
            }
            grid[top] = new Line(cols);
            grid[top].clear(0, cols, curBg);
        }
    }

    // ------------------------------------------------------------------ escape sequences

    private void escape(int c) {
        state = State.GROUND;
        switch (c) {
            case '[' -> {
                state = State.CSI;
                params.setLength(0);
                privateMarker = 0;
            }
            case ']' -> {
                state = State.OSC;
                osc.setLength(0);
            }
            case 'P', '_', '^', 'X' -> state = State.STRING_IGNORE;
            case '(', ')', '*', '+', '#', '%' -> state = State.ESC_INTERMEDIATE;
            case 'D' -> lineFeed();
            case 'E' -> {
                x = 0;
                lineFeed();
            }
            case 'M' -> reverseIndex();
            case '7' -> saveCursor();
            case '8' -> restoreCursor();
            case 'c' -> reset();
            case 'H' -> {
                if (x < cols) {
                    tabs[x] = true;
                }
            }
            default -> { }
        }
    }

    private void csiByte(int c) {
        if (c >= 0x30 && c <= 0x3f) { // parameter bytes: digits ; : and private markers < = > ?
            if (c >= '<' && params.length() == 0) {
                privateMarker = (char) c;
            } else {
                params.appendCodePoint(c);
            }
        } else if (c >= 0x20 && c <= 0x2f) {
            // intermediate bytes are ignored (e.g. "CSI ! p")
        } else if (c >= 0x40 && c <= 0x7e) {
            state = State.GROUND;
            csi((char) c, parseParams());
        } else if (c == 0x1b) {
            state = State.ESC;
        } else if (c < 0x20) {
            ground(c); // control characters inside a sequence are executed
        }
    }

    private int[] parseParams() {
        if (params.length() == 0) {
            return new int[0];
        }
        String[] parts = params.toString().split("[;:]", -1);
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = parts[i].isEmpty() ? -1 : Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                out[i] = -1;
            }
        }
        return out;
    }

    private static int p(int[] a, int i, int def) {
        return i < a.length && a[i] > 0 ? a[i] : def;
    }

    private void csi(char fin, int[] a) {
        if (privateMarker == '?') {
            if (fin == 'h' || fin == 'l') {
                for (int mode : a) {
                    privateMode(mode, fin == 'h');
                }
            }
            return;
        }
        if (privateMarker == '>' || privateMarker == '=') {
            if (fin == 'c') {
                responder.accept("\u001b[>0;10;1c");
            }
            return;
        }
        switch (fin) {
            case 'A' -> moveTo(x, Math.max(y - p(a, 0, 1), top <= y ? top : 0));
            case 'B' -> moveTo(x, Math.min(y + p(a, 0, 1), y <= bottom ? bottom : rows - 1));
            case 'C' -> moveTo(x + p(a, 0, 1), y);
            case 'D' -> moveTo(x - p(a, 0, 1), y);
            case 'E' -> moveTo(0, y + p(a, 0, 1));
            case 'F' -> moveTo(0, y - p(a, 0, 1));
            case 'G', '`' -> moveTo(p(a, 0, 1) - 1, y);
            case 'd' -> moveTo(x, p(a, 0, 1) - 1);
            case 'H', 'f' -> moveTo(p(a, 1, 1) - 1, p(a, 0, 1) - 1);
            case 'J' -> eraseDisplay(a.length == 0 || a[0] < 0 ? 0 : a[0]);
            case 'K' -> eraseLine(a.length == 0 || a[0] < 0 ? 0 : a[0]);
            case 'L' -> insertLines(p(a, 0, 1));
            case 'M' -> deleteLines(p(a, 0, 1));
            case '@' -> insertChars(p(a, 0, 1));
            case 'P' -> deleteChars(p(a, 0, 1));
            case 'X' -> grid[y].clear(x, Math.min(cols, x + p(a, 0, 1)), curBg);
            case 'S' -> scrollUp(p(a, 0, 1));
            case 'T' -> scrollDown(p(a, 0, 1));
            case 'm' -> sgr(a);
            case 'r' -> {
                int t = p(a, 0, 1) - 1;
                int b = a.length > 1 && a[1] > 0 ? a[1] - 1 : rows - 1;
                if (t < b && b < rows) {
                    top = t;
                    bottom = b;
                    moveTo(0, 0);
                }
            }
            case 's' -> saveCursor();
            case 'u' -> restoreCursor();
            case 'n' -> {
                if (a.length > 0 && a[0] == 5) {
                    responder.accept("\u001b[0n");
                } else if (a.length > 0 && a[0] == 6) {
                    responder.accept("\u001b[" + (y + 1) + ";" + (x + 1) + "R");
                }
            }
            case 'c' -> responder.accept("\u001b[?1;2c");
            case 'g' -> {
                if (a.length == 0 || a[0] == 0) {
                    tabs[x] = false;
                } else if (a[0] == 3) {
                    java.util.Arrays.fill(tabs, false);
                }
            }
            default -> { }
        }
    }

    private void privateMode(int mode, boolean on) {
        switch (mode) {
            case 1 -> appCursorKeys = on;
            case 7 -> autoWrap = on;
            case 25 -> cursorVisible = on;
            case 2004 -> bracketedPaste = on;
            case 47, 1047, 1049 -> switchScreen(on, mode == 1049);
            default -> { }
        }
    }

    private void switchScreen(boolean toAlt, boolean saveRestoreCursor) {
        if (toAlt == altActive) {
            return;
        }
        if (toAlt) {
            if (saveRestoreCursor) {
                savedAltCursorX = x;
                savedAltCursorY = y;
            }
            altActive = true;
            alt = newGrid(cols, rows);
            grid = alt;
            top = 0;
            bottom = rows - 1;
        } else {
            altActive = false;
            grid = main;
            top = 0;
            bottom = rows - 1;
            if (saveRestoreCursor) {
                x = Math.min(savedAltCursorX, cols - 1);
                y = Math.min(savedAltCursorY, rows - 1);
            }
        }
        pendingWrap = false;
    }

    private void moveTo(int nx, int ny) {
        x = Math.max(0, Math.min(cols - 1, nx));
        y = Math.max(0, Math.min(rows - 1, ny));
        pendingWrap = false;
    }

    private void saveCursor() {
        savedX = x;
        savedY = y;
    }

    private void restoreCursor() {
        moveTo(savedX, savedY);
    }

    private void eraseDisplay(int mode) {
        switch (mode) {
            case 0 -> {
                grid[y].clear(x, cols, curBg);
                for (int r = y + 1; r < rows; r++) {
                    grid[r].clear(0, cols, curBg);
                }
            }
            case 1 -> {
                for (int r = 0; r < y; r++) {
                    grid[r].clear(0, cols, curBg);
                }
                grid[y].clear(0, x + 1, curBg);
            }
            case 2 -> {
                for (int r = 0; r < rows; r++) {
                    grid[r].clear(0, cols, curBg);
                }
            }
            case 3 -> scrollback.clear();
            default -> { }
        }
    }

    private void eraseLine(int mode) {
        switch (mode) {
            case 0 -> grid[y].clear(x, cols, curBg);
            case 1 -> grid[y].clear(0, x + 1, curBg);
            case 2 -> grid[y].clear(0, cols, curBg);
            default -> { }
        }
    }

    private void insertLines(int n) {
        if (y < top || y > bottom) {
            return;
        }
        int saveTop = top;
        top = y;
        scrollDown(Math.min(n, bottom - y + 1));
        top = saveTop;
    }

    private void deleteLines(int n) {
        if (y < top || y > bottom) {
            return;
        }
        int saveTop = top;
        boolean saveAlt = altActive;
        top = y;
        // deleting lines must not feed the scrollback: scrollUp only does that when top == 0 on the main screen
        for (int k = 0; k < Math.min(n, bottom - y + 1); k++) {
            for (int r = top; r < bottom; r++) {
                grid[r] = grid[r + 1];
            }
            grid[bottom] = new Line(cols);
            grid[bottom].clear(0, cols, curBg);
        }
        top = saveTop;
        altActive = saveAlt;
    }

    private void insertChars(int n) {
        Line l = grid[y];
        n = Math.min(n, cols - x);
        for (int c = cols - 1; c >= x + n; c--) {
            copyCell(l, c - n, c);
        }
        l.clear(x, x + n, curBg);
    }

    private void deleteChars(int n) {
        Line l = grid[y];
        n = Math.min(n, cols - x);
        for (int c = x; c < cols - n; c++) {
            copyCell(l, c + n, c);
        }
        l.clear(cols - n, cols, curBg);
    }

    private static void copyCell(Line l, int from, int to) {
        l.cp[to] = l.cp[from];
        l.fg[to] = l.fg[from];
        l.bg[to] = l.bg[from];
        l.attr[to] = l.attr[from];
    }

    private void sgr(int[] a) {
        if (a.length == 0) {
            resetAttributes();
            return;
        }
        for (int i = 0; i < a.length; i++) {
            int v = a[i] < 0 ? 0 : a[i];
            switch (v) {
                case 0 -> resetAttributes();
                case 1 -> curAttr |= BOLD;
                case 2 -> curAttr |= DIM;
                case 3 -> curAttr |= ITALIC;
                case 4 -> curAttr |= UNDERLINE;
                case 7 -> curAttr |= INVERSE;
                case 9 -> curAttr |= STRIKE;
                case 22 -> curAttr &= ~(BOLD | DIM);
                case 23 -> curAttr &= ~ITALIC;
                case 24 -> curAttr &= ~UNDERLINE;
                case 27 -> curAttr &= ~INVERSE;
                case 29 -> curAttr &= ~STRIKE;
                case 39 -> curFg = DEFAULT;
                case 49 -> curBg = DEFAULT;
                case 38, 48 -> {
                    int[] color = extendedColor(a, i);
                    if (color != null) {
                        if (v == 38) {
                            curFg = color[0];
                        } else {
                            curBg = color[0];
                        }
                        i += color[1];
                    }
                }
                default -> {
                    if (v >= 30 && v <= 37) {
                        curFg = v - 30;
                    } else if (v >= 40 && v <= 47) {
                        curBg = v - 40;
                    } else if (v >= 90 && v <= 97) {
                        curFg = v - 90 + 8;
                    } else if (v >= 100 && v <= 107) {
                        curBg = v - 100 + 8;
                    }
                }
            }
        }
    }

    /** @return {color, extra parameters consumed} or null */
    private static int[] extendedColor(int[] a, int i) {
        if (i + 1 < a.length && a[i + 1] == 5 && i + 2 < a.length) {
            return new int[]{Math.max(0, Math.min(255, a[i + 2])), 2};
        }
        if (i + 1 < a.length && a[i + 1] == 2 && i + 4 < a.length) {
            int r = Math.max(0, Math.min(255, a[i + 2]));
            int g = Math.max(0, Math.min(255, a[i + 3]));
            int b = Math.max(0, Math.min(255, a[i + 4]));
            return new int[]{RGB_FLAG | (r << 16) | (g << 8) | b, 4};
        }
        return null;
    }

    private void resetAttributes() {
        curFg = DEFAULT;
        curBg = DEFAULT;
        curAttr = 0;
    }

    private void oscDone() {
        state = State.GROUND;
        String s = osc.toString();
        int semi = s.indexOf(';');
        if (semi > 0) {
            String code = s.substring(0, semi);
            if (code.equals("0") || code.equals("2")) {
                title = s.substring(semi + 1);
            }
        }
    }

    private void reset() {
        resetAttributes();
        main = newGrid(cols, rows);
        alt = newGrid(cols, rows);
        grid = main;
        altActive = false;
        x = 0;
        y = 0;
        top = 0;
        bottom = rows - 1;
        pendingWrap = false;
        cursorVisible = true;
        autoWrap = true;
        appCursorKeys = false;
        bracketedPaste = false;
        resetTabs();
    }
}
