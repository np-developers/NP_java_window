package com.npjava.core.terminal;

/** Translates keyboard input into the byte sequences a terminal sends to the program (xterm conventions). */
public final class TerminalKeys {

    private TerminalKeys() {}

    /**
     * @param keyName JavaFX KeyCode name, e.g. "UP", "F5", "ENTER", "BACK_SPACE"
     * @return the sequence to send, or null if this is not a special key
     */
    public static String special(String keyName, boolean ctrl, boolean alt, boolean shift, boolean appCursor) {
        int mod = 1 + (shift ? 1 : 0) + (alt ? 2 : 0) + (ctrl ? 4 : 0);
        boolean modified = mod > 1;
        switch (keyName) {
            case "UP": return cursor('A', mod, modified, appCursor);
            case "DOWN": return cursor('B', mod, modified, appCursor);
            case "RIGHT": return cursor('C', mod, modified, appCursor);
            case "LEFT": return cursor('D', mod, modified, appCursor);
            case "HOME": return cursor('H', mod, modified, appCursor);
            case "END": return cursor('F', mod, modified, appCursor);
            case "INSERT": return tilde(2, mod, modified);
            case "DELETE": return tilde(3, mod, modified);
            case "PAGE_UP": return tilde(5, mod, modified);
            case "PAGE_DOWN": return tilde(6, mod, modified);
            case "F1": return ss3('P', mod, modified);
            case "F2": return ss3('Q', mod, modified);
            case "F3": return ss3('R', mod, modified);
            case "F4": return ss3('S', mod, modified);
            case "F5": return tilde(15, mod, modified);
            case "F6": return tilde(17, mod, modified);
            case "F7": return tilde(18, mod, modified);
            case "F8": return tilde(19, mod, modified);
            case "F9": return tilde(20, mod, modified);
            case "F10": return tilde(21, mod, modified);
            case "F11": return tilde(23, mod, modified);
            case "F12": return tilde(24, mod, modified);
            case "ENTER": return alt ? "\u001b\r" : "\r";
            case "BACK_SPACE": return ctrl ? "\b" : alt ? "\u001b\u007f" : "\u007f";
            case "TAB": return shift ? "\u001b[Z" : "\t";
            case "ESCAPE": return "\u001b";
            default: return null;
        }
    }

    private static String cursor(char letter, int mod, boolean modified, boolean appCursor) {
        if (modified) {
            return "\u001b[1;" + mod + letter;
        }
        return (appCursor ? "\u001bO" : "\u001b[") + letter;
    }

    private static String ss3(char letter, int mod, boolean modified) {
        return modified ? "\u001b[1;" + mod + letter : "\u001bO" + letter;
    }

    private static String tilde(int code, int mod, boolean modified) {
        return "\u001b[" + code + (modified ? ";" + mod : "") + "~";
    }

    /** Control character for Ctrl+key (letters, and a few symbols), or null. */
    public static String control(char c) {
        char u = Character.toLowerCase(c);
        if (u >= 'a' && u <= 'z') {
            return String.valueOf((char) (u - 'a' + 1));
        }
        switch (c) {
            case ' ':
            case '@': return "\0";
            case '[': return "\u001b";
            case '\\': return "\u001c";
            case ']': return "\u001d";
            case '^': return "\u001e";
            case '_': return "\u001f";
            default: return null;
        }
    }

    /** Text to send when pasting. */
    public static String paste(String text, boolean bracketedPasteMode) {
        String t = text.replace("\r\n", "\n").replace('\n', '\r');
        return bracketedPasteMode ? "\u001b[200~" + t + "\u001b[201~" : t;
    }
}
