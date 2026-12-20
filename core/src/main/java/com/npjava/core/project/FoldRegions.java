package com.npjava.core.project;

import java.util.Arrays;
import java.util.List;

/**
 * Where the code can be folded: every multi-line {@code { ... }} block and every multi-line block comment. Pure text
 * analysis (comments and string literals do not confuse the brace matching), no UI.
 *
 * <p>A region is identified by the line it starts on (0 based, the line holding the opening brace or the
 * {@code /*}). Folding hides the lines {@code start + 1 .. hideTo(start)}; the first line stays visible and
 * {@link #chip(int)} is the small text shown after it, for example {@code ...}} so that
 * {@code if (a > 4) {} becomes {@code if (a > 4) {...}}.
 *
 * <p>If the closing brace shares its line with something that must stay visible (for example {@code } else {}),
 * that line is not hidden: the region then ends one line earlier and the chip is just {@code ...}.
 */
public final class FoldRegions {

    public static final FoldRegions EMPTY = new FoldRegions(new int[0], new String[0]);

    private final int[] hideTo;
    private final String[] chip;

    private FoldRegions(int[] hideTo, String[] chip) {
        this.hideTo = hideTo;
        this.chip = chip;
    }

    /** True if a region starts on this line. */
    public boolean foldableAt(int line) {
        return line >= 0 && line < hideTo.length && hideTo[line] > line;
    }

    /** Last line hidden when the region starting on {@code line} is folded, or -1 if no region starts there. */
    public int hideTo(int line) {
        return foldableAt(line) ? hideTo[line] : -1;
    }

    /** Text shown after the first line while folded, or null if no region starts on this line. */
    public String chip(int line) {
        return foldableAt(line) ? chip[line] : null;
    }

    public int lineCount() {
        return hideTo.length;
    }

    /** Number of regions (lines on which a region starts). */
    public int count() {
        int n = 0;
        for (int i = 0; i < hideTo.length; i++) {
            if (hideTo[i] > i) {
                n++;
            }
        }
        return n;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof FoldRegions f && Arrays.equals(hideTo, f.hideTo) && Arrays.equals(chip, f.chip);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(hideTo) * 31 + Arrays.hashCode(chip);
    }

    public static FoldRegions compute(String text) {
        JavaLexical.Result lex = JavaLexical.analyze(text);
        String b = lex.blanked();
        List<JavaLexical.State> startState = lex.lineStart();
        int n = b.length();

        int lines = 1;
        for (int i = 0; i < n; i++) {
            if (b.charAt(i) == '\n') {
                lines++;
            }
        }
        int[] starts = new int[lines];
        for (int i = 0, l = 1; i < n && l < lines; i++) {
            if (b.charAt(i) == '\n') {
                starts[l++] = i + 1;
            }
        }
        int[] hideTo = new int[lines];
        String[] chip = new String[lines];
        Arrays.fill(hideTo, -1);

        // ---- { ... } blocks
        int[] stack = new int[64];
        int depth = 0;
        int line = 0;
        int lineStart = 0;
        for (int i = 0; i < n; i++) {
            char c = b.charAt(i);
            if (c == '\n') {
                line++;
                lineStart = i + 1;
            } else if (c == '{') {
                if (depth == stack.length) {
                    stack = Arrays.copyOf(stack, depth * 2);
                }
                stack[depth++] = line;
            } else if (c == '}' && depth > 0) {
                int open = stack[--depth];
                if (line <= open) {
                    continue;   // the block opens and closes on one line: nothing to fold
                }
                int eol = b.indexOf('\n', i);
                if (eol < 0) {
                    eol = n;
                }
                String before = b.substring(lineStart, i);
                String after = b.substring(i + 1, eol);
                int to;
                String text2;
                if (before.isBlank() && onlyClosers(after)) {
                    to = line;                                   // the whole closing line goes into the chip
                    text2 = "..." + b.substring(i, eol).strip();
                } else {
                    to = line - 1;                               // keep the closing line visible
                    text2 = "...";
                }
                if (to > open && to > hideTo[open]) {
                    hideTo[open] = to;
                    chip[open] = text2;
                }
            }
        }

        // ---- block comments that span several lines
        for (int l = 0; l + 1 < lines; l++) {
            boolean startsHere = startState.get(l) != JavaLexical.State.BLOCK_COMMENT
                    && l + 1 < startState.size() && startState.get(l + 1) == JavaLexical.State.BLOCK_COMMENT;
            if (!startsHere || hideTo[l] > l) {
                continue;
            }
            int end = l + 1;
            while (end + 1 < startState.size() && startState.get(end + 1) == JavaLexical.State.BLOCK_COMMENT) {
                end++;
            }
            // text of the last line outside the comment (what follows the closing marker)
            int ls = starts[Math.min(end, lines - 1)];
            int eol = b.indexOf('\n', ls);
            String rest = b.substring(ls, eol < 0 ? n : eol);
            if (rest.isBlank()) {
                hideTo[l] = end;
                chip[l] = "...*/";
            } else if (end - 1 > l) {
                hideTo[l] = end - 1;
                chip[l] = "...";
            }
        }
        return new FoldRegions(hideTo, chip);
    }

    /** Only closing characters (and blanks) may follow the closing brace if the line is to disappear into the chip. */
    private static boolean onlyClosers(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isWhitespace(c) || c == ';' || c == ',' || c == ')' || c == '}' || c == ']')) {
                return false;
            }
        }
        return true;
    }
}
