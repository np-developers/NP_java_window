package com.npjava.core.build;

import java.nio.file.Path;

/**
 * One compiler message. {@code file} is null and {@code line}/{@code column} are 0 for messages without a location.
 *
 * @param message first line of the message
 * @param detail  remaining explanatory lines (e.g. "symbol: ...", "location: ..."), possibly empty
 */
public record Diagnostic(Severity severity, Path file, int line, int column, String message, String detail,
                         String sourceLine) {

    public enum Severity { ERROR, WARNING, NOTE }

    public boolean hasLocation() {
        return file != null && line > 0;
    }

    public String shortLocation() {
        return hasLocation() ? file.getFileName() + ":" + line : "";
    }

    @Override
    public String toString() {
        String loc = hasLocation() ? file + ":" + line + (column > 0 ? ":" + column : "") + ": " : "";
        return loc + severity.name().toLowerCase() + ": " + message;
    }
}
