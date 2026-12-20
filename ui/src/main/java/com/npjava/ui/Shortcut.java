package com.npjava.ui;

import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;

/**
 * The shortcut shown on the right of a menu entry. JavaFX draws the text of an accelerator on the right by itself
 * (every entry's shortcut ends at the same edge), but it spells some keys out ("Ctrl+Back Quote", "Ctrl+Back Slash",
 * "Ctrl+Equals"). This writes them the way Windows programs do: "Ctrl+`", "Ctrl+\", "Ctrl+=".
 *
 * Two kinds:
 *  - of(...)      a real shortcut: it works like the KeyCodeCombination it wraps.
 *  - display(...) only text: it never matches a key, so it can label an entry whose key is handled somewhere else
 *                 (Ctrl+Z in the editor, F2 in the file tree, the keys of a right-click menu) without ever firing it.
 */
final class Shortcut extends KeyCombination {
    private final KeyCodeCombination real;   // null for a display-only shortcut
    private final String text;

    private Shortcut(KeyCodeCombination real, String text) {
        super();
        this.real = real;
        this.text = text;
    }

    static Shortcut of(KeyCodeCombination combo) {
        return new Shortcut(combo, describe(combo));
    }

    static Shortcut display(String text) {
        return new Shortcut(null, text);
    }

    @Override
    public boolean match(KeyEvent event) {
        return real != null && real.match(event);
    }

    @Override
    public String getName() {
        return text;
    }

    @Override
    public String getDisplayText() {
        return text;
    }

    /** Real shortcuts are equal when their keys are; a display-only one is only equal to itself, so it can never replace a real one. */
    @Override
    public boolean equals(Object o) {
        if (o == this) {
            return true;
        }
        return real != null && o instanceof Shortcut s && real.equals(s.real);
    }

    @Override
    public int hashCode() {
        return real != null ? real.hashCode() : System.identityHashCode(this);
    }

    @Override
    public String toString() {
        return text;
    }

    private static String describe(KeyCodeCombination c) {
        StringBuilder sb = new StringBuilder();
        if (down(c.getControl()) || down(c.getShortcut())) {
            sb.append("Ctrl+");
        }
        if (down(c.getAlt())) {
            sb.append("Alt+");
        }
        if (down(c.getShift())) {
            sb.append("Shift+");
        }
        if (down(c.getMeta())) {
            sb.append("Meta+");
        }
        return sb.append(keyName(c.getCode())).toString();
    }

    private static boolean down(KeyCombination.ModifierValue v) {
        return v == KeyCombination.ModifierValue.DOWN;
    }

    private static String keyName(KeyCode code) {
        return switch (code) {
            case SPACE -> "Space";
            case SLASH -> "/";
            case BACK_SLASH -> "\\";
            case BACK_QUOTE -> "`";
            case EQUALS -> "=";
            case MINUS -> "-";
            case PLUS -> "+";
            case COMMA -> ",";
            case PERIOD -> ".";
            case SEMICOLON -> ";";
            case OPEN_BRACKET -> "[";
            case CLOSE_BRACKET -> "]";
            case ESCAPE -> "Esc";
            default -> code.getName();
        };
    }
}
