package com.npjava.ui;

import com.npjava.core.jdk.JdkInstallation;
import com.npjava.core.jdk.JdkLocator;
import com.npjava.core.jdk.JdkNotFoundException;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Window;

import java.io.File;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;

/**
 * The JDK menu: the user adds as many JDK folders as they like. Every folder is checked before it is accepted
 * (it must contain bin\javac and javac must run), so only real JDKs end up in the list.
 */
final class JdkManagerDialog {

    /** What the window does with the user's changes. */
    interface Host {
        /** The bundled JDK (if any) followed by the JDKs the user added. */
        List<JdkLocator.Located> jdks();

        void added(JdkLocator.Located jdk);

        void removed(JdkLocator.Located jdk);
    }

    private JdkManagerDialog() {}

    static void show(Window owner, Host host) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.setTitle("JDK");
        dialog.setHeaderText("Add the JDKs you want to use");
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        Label intro = new Label("Choose the folder of a JDK (the one that contains bin\\javac.exe). "
                + "The folder is checked before it is added. Then pick the JDK in the toolbar.");
        intro.setWrapText(true);

        TextField path = new TextField();
        path.setPromptText("C:\\Program Files\\Eclipse Adoptium\\jdk-25.0.4.101-hotspot");
        HBox.setHgrow(path, Priority.ALWAYS);
        Button browse = new Button("Browse\u2026");
        Button add = new Button("Add");
        add.setDefaultButton(true);
        HBox row = new HBox(8, path, browse, add);
        row.setAlignment(Pos.CENTER_LEFT);

        Label status = new Label();
        status.setWrapText(true);
        status.setMinHeight(34);

        ListView<JdkLocator.Located> list = new ListView<>();
        list.setPrefHeight(190);
        list.getItems().setAll(host.jdks());
        list.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(JdkLocator.Located item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                } else {
                    setText(item.describe() + "\n" + item.jdk().home());
                }
            }
        });
        Button remove = new Button("Remove");
        remove.setDisable(true);
        list.getSelectionModel().selectedItemProperty().addListener((o, a, b) ->
                remove.setDisable(b == null || b.source() == JdkLocator.Source.BUNDLED));
        HBox listButtons = new HBox(remove);
        listButtons.setAlignment(Pos.CENTER_RIGHT);

        browse.setOnAction(e -> {
            DirectoryChooser chooser = new DirectoryChooser();
            chooser.setTitle("Choose a JDK folder");
            File start = new File(path.getText().trim());
            if (start.isDirectory()) {
                chooser.setInitialDirectory(start);
            }
            File chosen = chooser.showDialog(dialog.getDialogPane().getScene().getWindow());
            if (chosen != null) {
                path.setText(chosen.getAbsolutePath());
                check(path, add, status, list, host);
            }
        });
        add.setOnAction(e -> check(path, add, status, list, host));
        path.setOnAction(e -> check(path, add, status, list, host));
        remove.setOnAction(e -> {
            JdkLocator.Located sel = list.getSelectionModel().getSelectedItem();
            if (sel != null && sel.source() != JdkLocator.Source.BUNDLED) {
                boolean sure = Dialogs.confirm(dialog.getDialogPane().getScene().getWindow(), "Remove JDK",
                        "Remove " + sel.describe() + " from the list?\n\n" + sel.jdk().home()
                                + "\n\nThe JDK folder itself is not deleted from your disk.", "Remove");
                if (!sure) {
                    return;
                }
                host.removed(sel);
                list.getItems().remove(sel);
                setStatus(status, "Removed " + sel.describe() + ".", false);
            }
        });

        VBox content = new VBox(10, intro, row, status, list, listButtons);
        content.setPadding(new Insets(2, 0, 0, 0));
        content.setPrefWidth(660);
        dialog.getDialogPane().setContent(content);
        dialog.showAndWait();
    }

    /** Checks the folder in the text field (javac is started, so off the UI thread) and adds it if it is a real JDK. */
    private static void check(TextField field, Button add, Label status, ListView<JdkLocator.Located> list, Host host) {
        String text = field.getText().trim();
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1);
        }
        if (text.isEmpty()) {
            setStatus(status, "Enter or choose the folder of a JDK first.", true);
            return;
        }
        final Path folder;
        try {
            folder = Path.of(text);
        } catch (InvalidPathException e) {
            setStatus(status, "That is not a valid folder path.", true);
            return;
        }
        add.setDisable(true);
        setStatus(status, "Checking " + text + " \u2026", false);
        Thread t = new Thread(() -> {
            JdkLocator.Located found = null;
            String problem = null;
            try {
                found = JdkLocator.custom(validate(folder));
            } catch (JdkNotFoundException e) {
                problem = e.getMessage();
            }
            final JdkLocator.Located result = found;
            final String err = problem;
            Platform.runLater(() -> {
                add.setDisable(false);
                if (result == null) {
                    setStatus(status, "Not added: " + err, true);
                    return;
                }
                boolean dup = list.getItems().stream().anyMatch(x -> x.jdk().home().equals(result.jdk().home()));
                if (dup) {
                    setStatus(status, "That JDK is already in the list.", true);
                    return;
                }
                host.added(result);
                list.getItems().add(result);
                field.clear();
                setStatus(status, "Added " + result.describe() + ". Pick it in the JDK box of the toolbar to use it.", false);
            });
        }, "npjava-jdk-check");
        t.setDaemon(true);
        t.start();
    }

    /** The folder itself, or (if the user chose its bin folder) the folder above it. */
    private static JdkInstallation validate(Path folder) throws JdkNotFoundException {
        try {
            return JdkInstallation.validate(folder);
        } catch (JdkNotFoundException first) {
            Path name = folder.getFileName();
            if (name != null && name.toString().equalsIgnoreCase("bin") && folder.getParent() != null) {
                return JdkInstallation.validate(folder.getParent());
            }
            throw first;
        }
    }

    private static void setStatus(Label l, String text, boolean error) {
        l.setText(text);
        l.setStyle(error ? "-fx-text-fill: -npj-err;" : "-fx-text-fill: -npj-ui-fg-dim;");
    }
}
