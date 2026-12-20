package com.npjava.core.run;

import java.util.ArrayList;
import java.util.List;

/** Splits a command-line style string into arguments. Supports "double" and 'single' quotes. No shell is involved. */
public final class ArgumentSplitter {

    private ArgumentSplitter() {}

    /** @throws IllegalArgumentException if a quote is left open */
    public static List<String> split(String input) {
        List<String> out = new ArrayList<>();
        if (input == null) {
            return out;
        }
        StringBuilder cur = new StringBuilder();
        boolean started = false;
        char quote = 0;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else if (c == '\\' && quote == '"' && i + 1 < input.length() && input.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else {
                    cur.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
                started = true;
            } else if (Character.isWhitespace(c)) {
                if (started || cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    started = false;
                }
            } else {
                cur.append(c);
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("Unterminated " + (quote == '"' ? "double" : "single") + " quote in: " + input);
        }
        if (started || cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }
}
