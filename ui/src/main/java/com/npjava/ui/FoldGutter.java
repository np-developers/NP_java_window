package com.npjava.ui;

import com.npjava.core.project.FoldEngine;
import com.npjava.core.project.FoldRegions;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.IntegerBinding;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.geometry.BoundingBox;
import javafx.geometry.Bounds;
import javafx.geometry.Point2D;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;
import javafx.util.Duration;
import org.fxmisc.richtext.CodeArea;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Optional;
import java.util.function.IntFunction;

/**
 * The gutter of the code editor: line numbers (looking exactly as before) plus a fold arrow on every line where a
 * block starts. Clicking the arrow collapses the block (the lines inside, and the closing brace, are hidden and a small
 * {@code ...}} chip is shown after the first line, so {@code if (a > 4) {} reads {@code if (a > 4) {...}}).
 * Clicking the arrow again, or the chip, opens it. A block that holds the caret (Find, error jump, Go to line) opens
 * by itself.
 *
 * <p>The rules (what to hide, how nested blocks keep their state) are in {@link FoldEngine}; hiding the lines is done
 * by RichTextFX (foldParagraphs / unfoldParagraphs). Every folded block carries a marker (a paragraph style class on
 * its first line); the arrow and the chip are drawn from that marker, and every gutter cell refreshes itself after
 * each fold or unfold. Everything is wrapped so a folding problem can never break typing.
 */
final class FoldGutter implements IntFunction<Node>, FoldEngine.Host {

    private static final String FALLBACK_FOLD_CLASS = "collapse";
    private static final String MARKER = "npj-folded";
    private static final double SLOT_W = 10;
    private static final double SLOT_H = 16;
    private static final String ARROW_DOWN = "M1.5 3.5 L5 7 L8.5 3.5";
    private static final String ARROW_RIGHT = "M3.5 1.5 L7 5 L3.5 8.5";

    private final CodeArea area;
    private final FoldEngine engine = new FoldEngine(this);
    private final IntegerProperty version = new SimpleIntegerProperty();   // bumped after every fold change
    private FoldRegions regions = FoldRegions.EMPTY;
    /** The paragraph style class RichTextFX puts on hidden lines; learned on the first fold, "collapse" until then. */
    private String foldClass = FALLBACK_FOLD_CLASS;
    private boolean anyFolded;
    private boolean working;   // true while a fold / unfold runs: the caret moves around by itself then

    FoldGutter(CodeArea area) {
        this.area = area;
        area.currentParagraphProperty().addListener((o, was, now) -> revealParagraph(now));
    }

    // ------------------------------------------------------------------ the gutter cell of one line

    @Override
    public Node apply(int idx) {
        Label number = new Label();
        number.setAlignment(Pos.CENTER_RIGHT);   // font: inherited from the editor (see .lineno in common.css), so it lines up
        number.getStyleClass().add("lineno");
        IntegerBinding count = Bindings.size(area.getParagraphs());
        number.textProperty().bind(Bindings.createStringBinding(() -> format(idx + 1, count.get()), count));

        boolean foldable = regions.foldableAt(idx);
        StackPane slot = new StackPane();
        slot.setMinSize(SLOT_W, SLOT_H);
        slot.setPrefSize(SLOT_W, SLOT_H);
        slot.setMaxSize(SLOT_W, SLOT_H);
        SVGPath arrow = null;
        if (foldable) {
            arrow = new SVGPath();
            arrow.getStyleClass().add("fold-arrow");
            arrow.setMouseTransparent(true);
            slot.getChildren().add(arrow);
            slot.getStyleClass().add("fold-slot");
            slot.setCursor(Cursor.HAND);
            slot.setOnMousePressed(e -> {
                if (e.getButton() == MouseButton.PRIMARY) {
                    toggle(idx);
                    e.consume();
                }
            });
        }
        number.setGraphic(slot);
        number.setContentDisplay(ContentDisplay.RIGHT);
        number.setGraphicTextGap(0);

        Row row = new Row(idx, foldable, number, arrow);
        row.refresh();
        // the cell redraws itself after every fold change (weak: cells come and go while scrolling)
        ChangeListener<Number> listener = (o, was, now) -> row.refresh();
        row.keep = listener;
        version.addListener(new WeakChangeListener<>(listener));
        return row;
    }

    /** Same numbering format as RichTextFX's LineNumberFactory: right aligned, as many digits as the last line needs. */
    private static String format(int x, int max) {
        int digits = (int) Math.floor(Math.log10(Math.max(1, max))) + 1;
        return String.format("%1$" + digits + "s", x);
    }

    /** One line of the gutter: the number label fills it, the chip (when folded) floats behind the text of the line. */
    private final class Row extends Pane {
        private final int idx;
        private final boolean foldable;
        private final Label number;
        private final SVGPath arrow;
        private Label chip;
        @SuppressWarnings("unused")
        private ChangeListener<Number> keep;   // strong reference: the listener is registered weakly

        Row(int idx, boolean foldable, Label number, SVGPath arrow) {
            this.idx = idx;
            this.foldable = foldable;
            this.number = number;
            this.arrow = arrow;
            getChildren().add(number);
        }

        @Override
        protected void layoutChildren() {
            number.resizeRelocate(0, 0, getWidth(), getHeight());
        }

        void refresh() {
            // a header that is itself hidden (inside a folded outer block) shows no chip
            boolean collapsed = foldable && engine.isCollapsed(idx) && !isHidden(idx);
            if (arrow != null) {
                arrow.setContent(collapsed ? ARROW_RIGHT : ARROW_DOWN);
            }
            String text = collapsed ? regions.chip(idx) : null;
            if (text == null) {
                if (chip != null) {
                    chip.setVisible(false);
                }
                return;
            }
            if (chip == null) {
                chip = new Label();
                chip.getStyleClass().add("fold-chip");
                chip.setManaged(false);
                chip.setOnMousePressed(e -> {
                    if (e.getButton() == MouseButton.PRIMARY) {
                        unfoldAt(idx);
                        e.consume();
                    }
                });
                getChildren().add(chip);
            }
            chip.setText(text);
            chip.setVisible(false);   // shown once it has been placed behind the text of the line
            placeChip(this, chip, idx, Double.NaN, Double.NaN, 0);
        }
    }

    // ------------------------------------------------------------------ the "...}" chip

    /**
     * Puts the chip behind the last character of the line. The position of a line is only right once its text has been
     * laid out, so it is measured again until two measurements agree; only then the chip is shown.
     */
    private void placeChip(Node row, Label chip, int par, double lastX, double lastY, int attempt) {
        Platform.runLater(() -> {
            if (par >= area.getParagraphs().size() || !engine.isCollapsed(par) || isHidden(par)) {
                chip.setVisible(false);   // the line is hidden by an outer fold, or not folded any more
                return;
            }
            Bounds p = measureChip(row, par);
            if (p != null) {
                chip.applyCss();
                chip.resize(chip.prefWidth(-1), p.getHeight());   // an unmanaged node is not sized by its parent
                chip.setLayoutX(p.getMinX());
                chip.setLayoutY(p.getMinY());
                if (Math.abs(p.getMinX() - lastX) < 0.5 && Math.abs(p.getMinY() - lastY) < 0.5) {
                    chip.setVisible(true);   // two equal measurements in a row: the line is laid out
                    return;
                }
            }
            if (attempt < 14) {
                double nx = p == null ? Double.NaN : p.getMinX();
                double ny = p == null ? Double.NaN : p.getMinY();
                PauseTransition pause = new PauseTransition(Duration.millis(45));
                pause.setOnFinished(e -> placeChip(row, chip, par, nx, ny, attempt + 1));
                pause.play();
            } else if (p != null) {
                chip.setVisible(true);   // never settled: better a chip than none
            }
        });
    }

    /** Where the chip of this line goes (x, y, height) in the coordinates of the gutter cell; null if not measurable yet. */
    private Bounds measureChip(Node row, int par) {
        try {
            if (row.getScene() == null) {
                return null;
            }
            area.layout();   // finish the layout of the text first: positions measured before it are wrong
            String line = area.getText(par);
            int end = line.length();
            while (end > 0 && Character.isWhitespace(line.charAt(end - 1))) {
                end--;
            }
            if (end == 0) {
                return null;
            }
            int abs = area.getAbsolutePosition(par, end);
            Optional<Bounds> b = area.getCharacterBoundsOnScreen(abs - 1, abs);   // the last character of the line
            if (b.isEmpty()) {
                return null;
            }
            Point2D p = row.screenToLocal(b.get().getMaxX() + 2, b.get().getMinY());
            return p == null ? null : new BoundingBox(p.getX(), p.getY(), 0, b.get().getHeight());
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ fold / unfold (rules: FoldEngine)

    private void toggle(int header) {
        operate(header, () -> engine.toggle(header));
    }

    private void unfoldAt(int header) {
        operate(header, () -> engine.unfold(header, -1));
    }

    private void revealParagraph(int par) {
        if (working || !anyFolded || !isHidden(par)) {
            return;
        }
        operate(Math.max(0, par - 1), () -> engine.reveal(par));
    }

    /** Runs a fold operation: the file must not turn "modified" by it, the caret must not stay in a hidden line. */
    private void operate(int header, Runnable op) {
        if (working) {
            return;
        }
        working = true;
        try {
            boolean clean = undoClean();
            op.run();
            keepClean(clean);
            anyFolded = true;
            int caret = area.getCurrentParagraph();
            if (isHidden(caret)) {
                int h = caret;
                while (h > 0 && isHidden(h)) {
                    h--;
                }
                area.moveTo(h, area.getParagraphLength(h));
            }
        } catch (RuntimeException ignored) {
            // folding is a convenience: never let it break the editor
        } finally {
            working = false;
            version.set(version.get() + 1);
            try {
                area.recreateParagraphGraphic(Math.min(header, area.getParagraphs().size() - 1));
            } catch (RuntimeException ignored) {
                // the cells refresh themselves through the version anyway
            }
        }
    }

    // ------------------------------------------------------------------ FoldEngine.Host

    @Override
    public int paragraphCount() {
        return area.getParagraphs().size();
    }

    @Override
    public boolean isHidden(int par) {
        if (par < 0 || par >= area.getParagraphs().size()) {
            return false;
        }
        Collection<String> style = area.getParagraph(par).getParagraphStyle();
        return style != null && style.contains(foldClass);
    }

    @Override
    public boolean hasMarker(int par) {
        if (par < 0 || par >= area.getParagraphs().size()) {
            return false;
        }
        Collection<String> style = area.getParagraph(par).getParagraphStyle();
        return style != null && style.contains(MARKER);
    }

    @Override
    public void setMarker(int par, boolean on) {
        Collection<String> style = new ArrayList<>(area.getParagraph(par).getParagraphStyle());
        if (on) {
            if (!style.contains(MARKER)) {
                style.add(MARKER);
            }
        } else {
            style.removeIf(MARKER::equals);
        }
        area.setParagraphStyle(par, style);
    }

    @Override
    public void rawFold(int header, int to) {
        Collection<String> before = new ArrayList<>(area.getParagraph(header + 1).getParagraphStyle());
        area.foldParagraphs(header, to);                 // RichTextFX keeps the first paragraph and hides the rest
        learnFoldClass(before, area.getParagraph(header + 1).getParagraphStyle());
        if (!isHidden(header + 1)) {                     // in case the range is counted from the first hidden line
            area.foldParagraphs(header + 1, to);
            learnFoldClass(before, area.getParagraph(header + 1).getParagraphStyle());
        }
    }

    @Override
    public void rawUnfold(int header) {
        area.unfoldParagraphs(header);
        if (isHidden(header + 1)) {                      // other convention: counted from the first hidden line
            area.unfoldParagraphs(header + 1);
        }
    }

    @Override
    public FoldRegions regions() {
        return regions;
    }

    private void learnFoldClass(Collection<String> before, Collection<String> after) {
        if (after == null) {
            return;
        }
        for (String c : after) {
            if (!before.contains(c) && !MARKER.equals(c)) {
                foldClass = c;
                return;
            }
        }
    }

    /** Folding changes only the look, so a file that was saved must not turn "modified" because of it. */
    private boolean undoClean() {
        try {
            return Boolean.TRUE.equals(area.getUndoManager().atMarkedPositionProperty().getValue());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void keepClean(boolean wasClean) {
        if (wasClean) {
            try {
                area.getUndoManager().mark();
            } catch (RuntimeException ignored) {
                // see operate
            }
        }
    }

    // ------------------------------------------------------------------ new analysis of the text

    /** Called (on the FX thread) with the blocks found in the current text. */
    void setRegions(FoldRegions next) {
        FoldRegions old = regions;
        regions = next;
        if (anyFolded && !working) {
            working = true;
            try {
                boolean clean = undoClean();
                anyFolded = engine.cleanUp();   // a block whose brace was deleted must not keep lines hidden
                keepClean(clean);
            } catch (RuntimeException ignored) {
                // see operate
            } finally {
                working = false;
            }
        }
        try {
            int first = area.firstVisibleParToAllParIndex();
            int last = area.lastVisibleParToAllParIndex();
            int n = area.getParagraphs().size();
            for (int i = Math.max(0, first); i <= last && i < n; i++) {
                if (old.foldableAt(i) != next.foldableAt(i)) {
                    area.recreateParagraphGraphic(i);   // arrow appears / disappears
                }
            }
        } catch (RuntimeException ignored) {
            // nothing visible yet: the rows are created with the new regions anyway
        }
        version.set(version.get() + 1);   // chips may have changed text
    }
}
