package com.npjava.ui;

import javafx.scene.control.Alert;
import javafx.scene.control.Alert.AlertType;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.TextInputDialog;
import javafx.stage.Window;

import java.util.List;
import java.util.Optional;

/** Small helpers around standard JavaFX dialogs. */
final class Dialogs {

    enum SaveChoice { SAVE, DISCARD, CANCEL }

    private Dialogs() {}

    static void error(Window owner, String title, String message) {
        show(owner, AlertType.ERROR, title, message);
    }

    static void info(Window owner, String title, String message) {
        show(owner, AlertType.INFORMATION, title, message);
    }

    private static void show(Window owner, AlertType type, String title, String message) {
        Alert a = new Alert(type, message, ButtonType.OK);
        a.initOwner(owner);
        a.setTitle(title);
        a.setHeaderText(title);
        a.getDialogPane().setMinWidth(480);
        a.showAndWait();
    }

    static boolean confirm(Window owner, String title, String message, String confirmText) {
        ButtonType yes = new ButtonType(confirmText, javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        Alert a = new Alert(AlertType.CONFIRMATION, message, yes, ButtonType.CANCEL);
        a.initOwner(owner);
        a.setTitle(title);
        a.setHeaderText(title);
        return a.showAndWait().filter(b -> b == yes).isPresent();
    }

    static SaveChoice askSave(Window owner, String what) {
        ButtonType save = new ButtonType("Save", javafx.scene.control.ButtonBar.ButtonData.YES);
        ButtonType discard = new ButtonType("Don't Save", javafx.scene.control.ButtonBar.ButtonData.NO);
        Alert a = new Alert(AlertType.CONFIRMATION, "Do you want to save the changes to " + what + "?", save, discard, ButtonType.CANCEL);
        a.initOwner(owner);
        a.setTitle("Unsaved changes");
        a.setHeaderText("Unsaved changes");
        Optional<ButtonType> r = a.showAndWait();
        if (r.isEmpty() || r.get() == ButtonType.CANCEL) {
            return SaveChoice.CANCEL;
        }
        return r.get() == save ? SaveChoice.SAVE : SaveChoice.DISCARD;
    }

    static Optional<String> input(Window owner, String title, String header, String initial) {
        TextInputDialog d = new TextInputDialog(initial);
        d.initOwner(owner);
        d.setTitle(title);
        d.setHeaderText(header);
        d.getDialogPane().setMinWidth(420);
        return d.showAndWait().map(String::strip).filter(s -> !s.isEmpty());
    }

    static <T> Optional<T> choose(Window owner, String title, String header, List<T> items) {
        ChoiceDialog<T> d = new ChoiceDialog<>(items.get(0), items);
        d.initOwner(owner);
        d.setTitle(title);
        d.setHeaderText(header);
        return d.showAndWait();
    }
}
