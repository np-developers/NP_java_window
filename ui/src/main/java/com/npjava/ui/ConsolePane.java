package com.npjava.ui;

import java.util.function.Consumer;

/**
 * Integrated console: shows compiler output and the program's stdout/stderr. While a program runs, the user types
 * directly in the console (like a real terminal) and presses Enter to send the line to the program's stdin.
 * Ctrl+D ends the input stream (EOF).
 */
final class ConsolePane extends InlineTerminal {

    enum Kind { STDOUT, STDERR, INFO, WARN, STDIN }

    private Consumer<String> onInput = s -> { };
    private Runnable onEof = () -> { };

    void setOnInput(Consumer<String> handler) {
        this.onInput = handler;
    }

    void setOnEndOfInput(Runnable handler) {
        this.onEof = handler;
    }

    @Override
    protected void handleLine(String line) {
        onInput.accept(line);
    }

    @Override
    protected void handleEndOfInput() {
        onEof.run();
    }

    /** Thread-safe. */
    void append(Kind kind, String text) {
        write(kind.name().toLowerCase(), text);
    }

    void info(String line) {
        append(Kind.INFO, line + "\n");
    }
}
