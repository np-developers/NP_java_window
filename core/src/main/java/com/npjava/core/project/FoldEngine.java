package com.npjava.core.project;

/**
 * The folding rules, independent of the UI. The editor only has to say which lines are hidden and to hide / show a
 * range of lines ({@link Host}); everything else is decided here, so it can be tested without a window.
 *
 * <p>Every folded block is remembered by a <em>marker</em> on its first line. The marker stays when an outer block is
 * folded over it, so opening the outer block brings the inner block back exactly as it was left (still folded), and
 * three nested loops can be folded and opened one level at a time.
 */
public final class FoldEngine {

    /** What the editor offers. Lines are 0 based paragraphs. */
    public interface Host {
        int paragraphCount();

        /** True if the line is currently hidden by a fold. */
        boolean isHidden(int line);

        boolean hasMarker(int line);

        void setMarker(int line, boolean on);

        /** Hides the lines {@code header + 1 .. to}; the header line stays visible. */
        void rawFold(int header, int to);

        /** Shows again the run of hidden lines that follows {@code header}. */
        void rawUnfold(int header);

        FoldRegions regions();
    }

    private final Host host;

    public FoldEngine(Host host) {
        this.host = host;
    }

    /** True if a block starting on this line is folded (this is what the arrow and the chip show). */
    public boolean isCollapsed(int line) {
        return host.regions().foldableAt(line) && host.hasMarker(line);
    }

    public void toggle(int header) {
        if (isCollapsed(header)) {
            unfold(header, -1);
        } else {
            fold(header);
        }
    }

    public void fold(int header) {
        FoldRegions regions = host.regions();
        int to = regions.hideTo(header);
        if (to <= header || to >= host.paragraphCount() || host.isHidden(header + 1)) {
            return;
        }
        // blocks inside that are folded already are opened for a moment: a line must be hidden only once
        for (int j = header + 1; j < to; j++) {
            if (host.isHidden(j + 1)) {
                host.rawUnfold(j);
            }
        }
        host.rawFold(header, to);
        host.setMarker(header, true);
    }

    /**
     * Opens the block on {@code header}. Blocks that were folded inside it are folded again, except the one that holds
     * line {@code reveal} (pass -1 for none): that line has to become visible.
     */
    public void unfold(int header, int reveal) {
        FoldRegions regions = host.regions();
        int end = header;
        while (end + 1 < host.paragraphCount() && host.isHidden(end + 1)) {
            end++;
        }
        host.rawUnfold(header);
        host.setMarker(header, false);
        for (int j = header + 1; j <= end; j++) {
            if (!host.hasMarker(j)) {
                continue;
            }
            int to = regions.hideTo(j);
            if (to <= j || to > end || (reveal >= j && reveal <= to)) {
                host.setMarker(j, false);
                continue;
            }
            host.rawFold(j, to);
            j = to;   // whatever is inside keeps its own markers
        }
    }

    /** Opens every block that hides the given line (Find, a compile error, Go to line ... put the caret there). */
    public void reveal(int line) {
        for (int guard = 0; guard < 64 && host.isHidden(line); guard++) {
            int header = line;
            while (header > 0 && host.isHidden(header)) {
                header--;
            }
            unfold(header, line);
        }
    }

    /**
     * Called after the text was analysed again: a marker whose block is gone (the brace was deleted ...) must not keep
     * lines hidden. Returns true if folded blocks remain.
     */
    public boolean cleanUp() {
        boolean any = false;
        FoldRegions regions = host.regions();
        int n = host.paragraphCount();
        for (int i = 0; i < n; i++) {
            if (!host.hasMarker(i)) {
                continue;
            }
            boolean next = i + 1 < n && host.isHidden(i + 1);
            if (!regions.foldableAt(i)) {
                if (next && !host.isHidden(i)) {
                    host.rawUnfold(i);
                }
                host.setMarker(i, false);
            } else if (!next) {
                host.setMarker(i, false);   // stale marker (for example copied to a new line by Enter)
            } else {
                any = true;
            }
        }
        return any;
    }
}
