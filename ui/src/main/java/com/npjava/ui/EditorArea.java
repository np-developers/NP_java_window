package com.npjava.ui;

import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Bounds;
import javafx.geometry.Orientation;
import javafx.geometry.Point2D;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.Tooltip;
import javafx.scene.image.WritableImage;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DataFormat;
import javafx.scene.input.DragEvent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The editor tabs, in one or two groups shown side by side (or stacked). Files opened from the Explorer go into the
 * active group (the one last clicked). Each group has small buttons at the right of its tab row; every tab also has a
 * right-click menu. When a group becomes empty the split closes by itself. A tab can be dragged (like in a browser)
 * to another place of its own group, or to the other group of a split.
 */
final class EditorArea extends BorderPane {

    private final SplitPane split = new SplitPane();
    private final Map<TabPane, StackPane> hosts = new LinkedHashMap<>();
    private final Map<TabPane, List<Button>> singleButtons = new LinkedHashMap<>();   // shown while not split
    private final Map<TabPane, List<Button>> splitButtons = new LinkedHashMap<>();    // shown while split
    private TabPane primary;
    private TabPane secondary;     // null while not split
    private TabPane active;
    private Runnable onSelection = () -> { };
    private static final DataFormat TAB_FORMAT = DataFormat.lookupMimeType("application/x-npjava-editor-tab") != null
            ? DataFormat.lookupMimeType("application/x-npjava-editor-tab")
            : new DataFormat("application/x-npjava-editor-tab");
    private final Map<TabPane, Region> dropFrames = new LinkedHashMap<>();   // outline of the group a tab would go to
    private final Map<TabPane, Region> dropMarkers = new LinkedHashMap<>();  // thin line: where the tab would be put
    private EditorTab dragged;                                               // the tab being dragged, if any

    EditorArea() {
        primary = newPane();
        active = primary;
        split.getStyleClass().add("editor-split");
        split.getItems().add(hostFor(primary));
        setCenter(split);
        refreshChrome();
    }

    // ------------------------------------------------------------------ queries

    void setOnSelection(Runnable r) {
        onSelection = r;
    }

    boolean isSplit() {
        return secondary != null;
    }

    Orientation orientation() {
        return split.getOrientation();
    }

    /** The tab being edited: the selected one of the active group (or of the other group if the active one is empty). */
    Optional<EditorTab> current() {
        Optional<EditorTab> a = selected(active);
        if (a.isPresent()) {
            return a;
        }
        return selected(active == primary ? secondary : primary);
    }

    /** All editor tabs, first group first. */
    List<EditorTab> tabs() {
        List<EditorTab> out = new ArrayList<>();
        collect(primary, out);
        collect(secondary, out);
        return out;
    }

    List<EditorTab> secondaryTabs() {
        List<EditorTab> out = new ArrayList<>();
        collect(secondary, out);
        return out;
    }

    private static Optional<EditorTab> selected(TabPane p) {
        if (p == null) {
            return Optional.empty();
        }
        Tab t = p.getSelectionModel().getSelectedItem();
        return t instanceof EditorTab e ? Optional.of(e) : Optional.empty();
    }

    private static void collect(TabPane p, List<EditorTab> out) {
        if (p != null) {
            for (Tab t : p.getTabs()) {
                if (t instanceof EditorTab e) {
                    out.add(e);
                }
            }
        }
    }

    private TabPane paneOf(EditorTab t) {
        if (primary.getTabs().contains(t)) {
            return primary;
        }
        return secondary != null && secondary.getTabs().contains(t) ? secondary : null;
    }

    private TabPane other(TabPane p) {
        return p == primary ? secondary : primary;
    }

    // ------------------------------------------------------------------ tabs

    /** Adds the tab to the active group and selects it. */
    void add(EditorTab t) {
        decorate(t);
        active.getTabs().add(t);
        active.getSelectionModel().select(t);
        refreshChrome();
    }

    /** Shows the tab (in whichever group it is) and makes that group the active one. */
    void select(EditorTab t) {
        TabPane p = paneOf(t);
        if (p != null) {
            p.getSelectionModel().select(t);
            activate(p);
        }
    }

    /** Removes the tab; a group left without tabs closes the split. */
    void remove(EditorTab t) {
        TabPane p = paneOf(t);
        if (p == null) {
            return;
        }
        p.getTabs().remove(t);
        if (secondary != null && p.getTabs().isEmpty()) {
            collapse(p);
        }
        refreshChrome();
        onSelection.run();
    }

    // ------------------------------------------------------------------ split

    void splitRight(EditorTab tab) {
        split(Orientation.HORIZONTAL, tab);
    }

    void splitDown(EditorTab tab) {
        split(Orientation.VERTICAL, tab);
    }

    /** Splits (or, if already split, re-orients) and moves {@code tab} to the new / other group. */
    void split(Orientation o, EditorTab tab) {
        if (secondary == null) {
            secondary = newPane();
            split.getItems().add(hostFor(secondary));
            split.setOrientation(o);
            Platform.runLater(() -> split.setDividerPositions(0.5));
            // with a single tab there is nothing to move: the new group stays empty, ready for the next file
            if (tab != null && paneOf(tab) == primary && primary.getTabs().size() > 1) {
                move(tab, primary, secondary);
            }
            activate(secondary);
        } else {
            split.setOrientation(o);
            if (tab != null) {
                moveToOther(tab);
            }
        }
        refreshChrome();
    }

    /** Restores a saved layout: {@code right} (currently in the first group) go to a second group. */
    void restoreSplit(Orientation o, List<EditorTab> right) {
        if (secondary != null || right.isEmpty() || right.size() >= tabs().size()) {
            return;
        }
        secondary = newPane();
        split.getItems().add(hostFor(secondary));
        split.setOrientation(o);
        Platform.runLater(() -> split.setDividerPositions(0.5));
        for (EditorTab t : right) {
            if (paneOf(t) == primary) {
                move(t, primary, secondary);
            }
        }
        activate(primary);
        refreshChrome();
    }

    void moveToOther(EditorTab tab) {
        TabPane from = paneOf(tab);
        if (secondary == null || from == null) {
            return;
        }
        TabPane to = other(from);
        move(tab, from, to);
        if (from.getTabs().isEmpty()) {
            collapse(from);
        }
        refreshChrome();
    }

    void toggleOrientation() {
        if (secondary != null) {
            split.setOrientation(split.getOrientation() == Orientation.HORIZONTAL ? Orientation.VERTICAL : Orientation.HORIZONTAL);
            Platform.runLater(() -> split.setDividerPositions(0.5));
        }
    }

    /** Closes the split: every tab goes to a single group. */
    void unsplit() {
        if (secondary != null) {
            collapse(secondary);
            refreshChrome();
        }
    }

    /** Closes group {@code gone}; its tabs move to the other group. */
    private void collapse(TabPane gone) {
        TabPane keep = other(gone);
        if (keep == null) {
            return;
        }
        for (Tab t : new ArrayList<>(gone.getTabs())) {
            gone.getTabs().remove(t);
            keep.getTabs().add(t);
        }
        split.getItems().remove(hosts.remove(gone));
        singleButtons.remove(gone);
        splitButtons.remove(gone);
        dropFrames.remove(gone);
        dropMarkers.remove(gone);
        primary = keep;
        secondary = null;
        activate(keep);
    }

    private void move(EditorTab t, TabPane from, TabPane to) {
        from.getTabs().remove(t);
        to.getTabs().add(t);
        to.getSelectionModel().select(t);
        activate(to);
    }

    // ------------------------------------------------------------------ active group and look

    private void activate(TabPane p) {
        active = p;
        for (TabPane pane : hosts.keySet()) {
            boolean inactive = secondary != null && pane != p;
            pane.getStyleClass().remove("inactive-pane");
            if (inactive) {
                pane.getStyleClass().add("inactive-pane");
            }
        }
        onSelection.run();
    }

    private TabPane newPane() {
        TabPane p = new TabPane();
        p.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);   // tabs carry their own round close button
        p.getStyleClass().add("editor-pane");
        p.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
            if (p == active) {
                onSelection.run();
            }
        });
        p.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            if (p != active && hosts.containsKey(p)) {
                activate(p);
            }
        });
        p.focusWithinProperty().addListener((o, was, now) -> {
            if (now && p != active && hosts.containsKey(p)) {
                activate(p);
            }
        });
        // dragging a tab: pick it up by its header, drop it on a header (between tabs) or on the code of a group
        p.addEventFilter(MouseEvent.DRAG_DETECTED, e -> startTabDrag(p, e));
        p.addEventFilter(DragEvent.DRAG_OVER, e -> tabDragOver(p, e));
        p.addEventFilter(DragEvent.DRAG_DROPPED, e -> tabDrop(p, e));
        p.addEventFilter(DragEvent.DRAG_EXITED, e -> hideDropHints(p));
        p.addEventFilter(DragEvent.DRAG_DONE, e -> endTabDrag());
        return p;
    }

    // ------------------------------------------------------------------ dragging tabs

    private void startTabDrag(TabPane pane, MouseEvent e) {
        try {
            Node hit = e.getPickResult().getIntersectedNode() != null ? e.getPickResult().getIntersectedNode()
                    : (e.getTarget() instanceof Node n ? n : null);
            List<Node> headers = headers(pane);
            EditorTab tab = null;
            Node header = null;
            if (headers.size() == pane.getTabs().size()) {
                for (int i = 0; i < headers.size(); i++) {
                    if (isInside(hit, headers.get(i)) && pane.getTabs().get(i) instanceof EditorTab et) {
                        tab = et;
                        header = headers.get(i);
                        break;
                    }
                }
            }
            if (tab == null || onCloseButton(hit)) {
                return;   // not on a tab header (selecting text in the code, for example): leave it alone
            }
            Dragboard db = pane.startDragAndDrop(TransferMode.MOVE);
            ClipboardContent content = new ClipboardContent();
            content.put(TAB_FORMAT, "tab");
            db.setContent(content);
            try {
                SnapshotParameters sp = new SnapshotParameters();
                sp.setFill(Color.TRANSPARENT);
                WritableImage img = header.snapshot(sp, null);
                db.setDragView(img);
            } catch (RuntimeException ignored) {
                // the picture that follows the mouse is a nicety
            }
            dragged = tab;
            e.consume();
        } catch (RuntimeException ignored) {
            dragged = null;
        }
    }

    /**
     * The header nodes of the tabs of a group, in tab order. A Tab has no node of its own (its styleable node is
     * null); the headers are the children of the ".headers-region" inside the tab row.
     */
    private static List<Node> headers(TabPane pane) {
        List<Node> out = new ArrayList<>();
        Node region = pane.lookup(".headers-region");
        if (region instanceof Parent parent) {
            for (Node n : parent.getChildrenUnmodifiable()) {
                if (n.getStyleClass().contains("tab")) {
                    out.add(n);
                }
            }
        }
        return out;
    }

    private void tabDragOver(TabPane pane, DragEvent e) {
        if (dragged == null || !e.getDragboard().hasContent(TAB_FORMAT)) {
            return;
        }
        e.acceptTransferModes(TransferMode.MOVE);
        showDropHints(pane, e);
        e.consume();
    }

    private void tabDrop(TabPane pane, DragEvent e) {
        EditorTab tab = dragged;
        if (tab == null || !e.getDragboard().hasContent(TAB_FORMAT)) {
            return;
        }
        int index = insertionIndex(pane, e);
        e.setDropCompleted(true);
        e.consume();
        endTabDrag();
        Platform.runLater(() -> dropTab(tab, pane, index));
    }

    private void endTabDrag() {
        dragged = null;
        for (TabPane p : hosts.keySet()) {
            hideDropHints(p);
        }
    }

    /** Puts the tab in {@code target} before position {@code index} (position in the target as it is now). */
    private void dropTab(EditorTab tab, TabPane target, int index) {
        TabPane from = paneOf(tab);
        if (from == null || !hosts.containsKey(target)) {
            return;
        }
        if (from == target) {
            int old = from.getTabs().indexOf(tab);
            int to = index > old ? index - 1 : index;
            if (to != old) {
                from.getTabs().remove(tab);
                from.getTabs().add(Math.max(0, Math.min(to, from.getTabs().size())), tab);
            }
            from.getSelectionModel().select(tab);
            activate(from);
        } else {
            from.getTabs().remove(tab);
            target.getTabs().add(Math.max(0, Math.min(index, target.getTabs().size())), tab);
            target.getSelectionModel().select(tab);
            activate(target);
            if (from.getTabs().isEmpty() && secondary != null) {
                collapse(from);   // the group that lost its last tab closes, like with "Move to Other Split"
            }
            refreshChrome();
        }
        Platform.runLater(tab::focusEditor);
    }

    /** Where a tab dropped here would go: before the header the mouse is left of, or at the end. */
    private int insertionIndex(TabPane pane, DragEvent e) {
        List<Tab> tabs = pane.getTabs();
        Node strip = pane.lookup(".tab-header-area");
        if (strip != null) {
            Bounds sb = strip.localToScene(strip.getBoundsInLocal());
            if (e.getSceneY() > sb.getMaxY()) {
                return tabs.size();   // dropped on the code: at the end
            }
        }
        List<Node> headers = headers(pane);
        for (int i = 0; i < headers.size() && i < tabs.size(); i++) {
            Bounds b = headers.get(i).localToScene(headers.get(i).getBoundsInLocal());
            if (e.getSceneX() < b.getMinX() + b.getWidth() / 2) {
                return i;
            }
        }
        return tabs.size();
    }

    private void showDropHints(TabPane pane, DragEvent e) {
        try {
            for (TabPane p : hosts.keySet()) {
                if (p != pane) {
                    hideDropHints(p);
                }
            }
            boolean across = dragged != null && paneOf(dragged) != pane;
            Region frame = dropFrames.get(pane);
            if (frame != null) {
                frame.setVisible(across);
            }
            Region marker = dropMarkers.get(pane);
            StackPane host = hosts.get(pane);
            Node strip = pane.lookup(".tab-header-area");
            List<Node> headers = headers(pane);
            if (marker == null || host == null || strip == null || headers.isEmpty()) {
                return;
            }
            int index = Math.min(insertionIndex(pane, e), headers.size());
            double x;
            if (index < headers.size()) {
                Node h = headers.get(index);
                x = h.localToScene(h.getBoundsInLocal()).getMinX();
            } else {
                Node h = headers.get(headers.size() - 1);
                x = h.localToScene(h.getBoundsInLocal()).getMaxX();
            }
            Bounds sb = strip.localToScene(strip.getBoundsInLocal());
            Point2D top = host.sceneToLocal(x, sb.getMinY() + 6);
            if (top == null) {
                return;
            }
            marker.resizeRelocate(top.getX() - 1, top.getY(), 2, Math.max(8, sb.getHeight() - 8));
            marker.setVisible(true);
        } catch (RuntimeException ignored) {
            // the hints are only a help
        }
    }

    private void hideDropHints(TabPane pane) {
        Region frame = dropFrames.get(pane);
        if (frame != null) {
            frame.setVisible(false);
        }
        Region marker = dropMarkers.get(pane);
        if (marker != null) {
            marker.setVisible(false);
        }
    }

    private static boolean isInside(Node node, Node ancestor) {
        for (Node n = node; n != null; n = n.getParent()) {
            if (n == ancestor) {
                return true;
            }
        }
        return false;
    }

    private static boolean onCloseButton(Node node) {
        for (Node n = node; n != null; n = n.getParent()) {
            if (n.getStyleClass().contains("npj-close")) {
                return true;
            }
        }
        return false;
    }

    private StackPane hostFor(TabPane pane) {
        Label hint = new Label("Open a file from the Explorer to show it here");
        hint.getStyleClass().add("pane-placeholder");
        hint.setMouseTransparent(true);
        hint.visibleProperty().bind(Bindings.isEmpty(pane.getTabs()));

        // buttons at the right of the tab row
        Button splitBtn = button("\u25EB", "Split editor right  (Ctrl+\\)", () -> split(Orientation.HORIZONTAL, selected(pane).orElse(null)));
        Button moveBtn = button("\u21C4", "Move this tab to the other side", () -> selected(pane).ifPresent(this::moveToOther));
        Button layoutBtn = button("\u25A4", "Switch between side by side and stacked", this::toggleOrientation);
        Button closeBtn = button("\u2715", "Close this split (its tabs move to the other side)", () -> {
            if (secondary != null) {
                collapse(pane);
                refreshChrome();
            }
        });
        singleButtons.put(pane, List.of(splitBtn));
        splitButtons.put(pane, List.of(moveBtn, layoutBtn, closeBtn));
        HBox controls = new HBox(2, splitBtn, moveBtn, layoutBtn, closeBtn);
        controls.setAlignment(Pos.CENTER_RIGHT);
        controls.setMinHeight(30);
        controls.setPrefHeight(30);
        controls.setMaxSize(HBox.USE_PREF_SIZE, 30);
        controls.setPickOnBounds(false);

        Region frame = new Region();
        frame.getStyleClass().add("tab-drop-frame");
        frame.setMouseTransparent(true);
        frame.setVisible(false);
        Region marker = new Region();
        marker.getStyleClass().add("tab-drop-marker");
        marker.setMouseTransparent(true);
        marker.setManaged(false);
        marker.setVisible(false);
        dropFrames.put(pane, frame);
        dropMarkers.put(pane, marker);

        StackPane host = new StackPane(pane, hint, frame, controls, marker);
        StackPane.setAlignment(controls, Pos.TOP_RIGHT);
        // 38 = height of the tab row: the buttons sit in the breadcrumb row under it, so a long row of tabs
        // (and the arrow that lists them) has the whole width and nothing lies on top of it
        StackPane.setMargin(controls, new javafx.geometry.Insets(38, 8, 0, 0));
        StackPane.setAlignment(hint, Pos.CENTER);
        hosts.put(pane, host);
        return host;
    }

    private static Button button(String glyph, String tip, Runnable action) {
        Button b = new Button(glyph);
        b.getStyleClass().add("pane-button");
        b.setFocusTraversable(false);
        b.setTooltip(new Tooltip(tip));
        b.setOnAction(e -> action.run());
        return b;
    }

    private void refreshChrome() {
        boolean isSplit = secondary != null;
        for (List<Button> l : singleButtons.values()) {
            l.forEach(b -> show(b, !isSplit));
        }
        for (List<Button> l : splitButtons.values()) {
            l.forEach(b -> show(b, isSplit));
        }
        for (TabPane pane : hosts.keySet()) {
            pane.getStyleClass().remove("inactive-pane");
            if (isSplit && pane != active) {
                pane.getStyleClass().add("inactive-pane");
            }
        }
    }

    private static void show(Button b, boolean visible) {
        b.setVisible(visible);
        b.setManaged(visible);
    }

    // ------------------------------------------------------------------ right-click menu on a tab

    /**
     * Closes the tabs one after the other; each one asks about unsaved changes. The first one that stays open
     * (Cancel, or saving failed) stops the whole thing, so nothing more is closed behind the user's back.
     */
    private void closeTabs(List<EditorTab> list) {
        for (EditorTab x : new ArrayList<>(list)) {
            if (paneOf(x) == null) {
                continue;
            }
            x.requestClose();
            if (paneOf(x) != null) {
                return;
            }
        }
    }

    private void decorate(EditorTab t) {
        MenuItem close = new MenuItem("Close");
        close.setOnAction(e -> t.requestClose());
        MenuItem closeOthers = new MenuItem("Close Others");
        closeOthers.setOnAction(e -> {
            TabPane pane = paneOf(t);
            List<EditorTab> others = new ArrayList<>();
            collect(pane, others);
            others.remove(t);
            closeTabs(others);
        });
        MenuItem closeAll = new MenuItem("Close All");
        closeAll.setOnAction(e -> closeTabs(tabs()));
        MenuItem right = new MenuItem("Split Right");
        right.setOnAction(e -> splitRight(t));
        MenuItem down = new MenuItem("Split Down");
        down.setOnAction(e -> splitDown(t));
        MenuItem toOther = new MenuItem("Move to Other Split");
        toOther.setOnAction(e -> moveToOther(t));
        MenuItem unsplit = new MenuItem("Close Split");
        unsplit.setOnAction(e -> unsplit());
        close.setAccelerator(Shortcut.display("Ctrl+W"));
        right.setAccelerator(Shortcut.display("Ctrl+\\"));
        ContextMenu menu = new ContextMenu(close, closeOthers, closeAll, new SeparatorMenuItem(), right, down, toOther, unsplit);
        menu.setOnShowing(e -> {
            TabPane pane = paneOf(t);
            closeOthers.setDisable(pane == null || pane.getTabs().size() <= 1);
            toOther.setDisable(secondary == null);
            unsplit.setDisable(secondary == null);
        });
        menu.getStyleClass().add("compact-menu");
        t.setContextMenu(menu);
    }
}
