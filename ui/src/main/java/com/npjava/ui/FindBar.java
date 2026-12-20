package com.npjava.ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import org.fxmisc.richtext.CodeArea;

import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Find / replace bar operating on the currently active editor. */
final class FindBar extends HBox {

    private final Supplier<EditorTab> activeTab;
    private final TextField find = new TextField();
    private final TextField replace = new TextField();
    private final CheckBox matchCase = new CheckBox("Match case");
    private final Label result = new Label();
    private final Button replaceBtn = new Button("Replace");
    private final Button replaceAllBtn = new Button("Replace all");

    FindBar(Supplier<EditorTab> activeTab) {
        super(6);
        this.activeTab = activeTab;
        getStyleClass().add("find-bar");
        setAlignment(Pos.CENTER_LEFT);
        setPadding(new Insets(4, 8, 4, 8));
        find.setPromptText("Find");
        replace.setPromptText("Replace with");
        HBox.setHgrow(find, Priority.ALWAYS);
        HBox.setHgrow(replace, Priority.ALWAYS);
        Button prev = new Button("\u2191");
        Button next = new Button("\u2193");
        Button close = new Button("\u2715");
        prev.setOnAction(e -> findNext(false));
        next.setOnAction(e -> findNext(true));
        close.setOnAction(e -> close());
        replaceBtn.setOnAction(e -> replaceOne());
        replaceAllBtn.setOnAction(e -> replaceAll());
        find.setOnAction(e -> findNext(true));
        find.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                close();
            }
        });
        replace.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                close();
            }
        });
        getChildren().addAll(new Label("Find:"), find, prev, next, replace, replaceBtn, replaceAllBtn, matchCase, result, close);
        setVisible(false);
        setManaged(false);
    }

    void open(boolean withReplace) {
        EditorTab tab = activeTab.get();
        if (tab != null) {
            String sel = tab.area().getSelectedText();
            if (!sel.isEmpty() && !sel.contains("\n")) {
                find.setText(sel);
            }
        }
        replace.setVisible(withReplace);
        replace.setManaged(withReplace);
        replaceBtn.setVisible(withReplace);
        replaceBtn.setManaged(withReplace);
        replaceAllBtn.setVisible(withReplace);
        replaceAllBtn.setManaged(withReplace);
        setVisible(true);
        setManaged(true);
        find.requestFocus();
        find.selectAll();
    }

    void close() {
        setVisible(false);
        setManaged(false);
        EditorTab tab = activeTab.get();
        if (tab != null) {
            tab.focusEditor();
        }
    }

    void findNext(boolean forward) {
        EditorTab tab = activeTab.get();
        String q = find.getText();
        if (tab == null || q.isEmpty()) {
            return;
        }
        CodeArea a = tab.area();
        String text = a.getText();
        int from = forward ? a.getSelection().getEnd() : a.getSelection().getStart() - 1;
        int idx = search(text, q, from, forward);
        if (idx < 0) {
            idx = search(text, q, forward ? 0 : text.length(), forward); // wrap around
        }
        if (idx < 0) {
            result.setText("Not found");
            return;
        }
        result.setText("");
        a.selectRange(idx, idx + q.length());
        a.requestFollowCaret();
    }

    private int search(String text, String q, int from, boolean forward) {
        boolean cs = matchCase.isSelected();
        if (forward) {
            for (int i = Math.max(0, from); i + q.length() <= text.length(); i++) {
                if (text.regionMatches(!cs, i, q, 0, q.length())) {
                    return i;
                }
            }
        } else {
            for (int i = Math.min(from, text.length() - q.length()); i >= 0; i--) {
                if (text.regionMatches(!cs, i, q, 0, q.length())) {
                    return i;
                }
            }
        }
        return -1;
    }

    private void replaceOne() {
        EditorTab tab = activeTab.get();
        if (tab == null || find.getText().isEmpty()) {
            return;
        }
        CodeArea a = tab.area();
        String sel = a.getSelectedText();
        boolean matches = matchCase.isSelected() ? sel.equals(find.getText()) : sel.equalsIgnoreCase(find.getText());
        if (matches) {
            a.replaceSelection(replace.getText());
        }
        findNext(true);
    }

    private void replaceAll() {
        EditorTab tab = activeTab.get();
        String q = find.getText();
        if (tab == null || q.isEmpty()) {
            return;
        }
        CodeArea a = tab.area();
        int flags = matchCase.isSelected() ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        Matcher m = Pattern.compile(Pattern.quote(q), flags).matcher(a.getText());
        int count = 0;
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(replace.getText()));
            count++;
        }
        m.appendTail(sb);
        if (count > 0) {
            a.replaceText(0, a.getLength(), sb.toString()); // one undo step
        }
        result.setText(count + " replaced");
    }
}
