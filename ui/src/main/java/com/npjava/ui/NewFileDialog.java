package com.npjava.ui;

import com.npjava.core.project.JavaNames;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.stage.DirectoryChooser;
import javafx.stage.Window;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Asks for the name of a new Java file. A dotted name such as {@code com.example.Main} creates the package folders
 * ({@code com/example/}) below the chosen location and puts the {@code package} line into the file.
 */
final class NewFileDialog {

    /** @param base the folder the user chose; @param file the file to create (inside the package folders) */
    record Result(Path base, Path file, String packageName, String className) {}

    private NewFileDialog() {}

    static Optional<Result> show(Window owner, Path defaultBase) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.setTitle("New Java File");
        dialog.setHeaderText("Create a new Java file");
        ButtonType create = new ButtonType("Create", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(create, ButtonType.CANCEL);
        dialog.getDialogPane().setMinWidth(560);

        TextField name = new TextField();
        name.setPromptText("Main   or   com.example.Main");
        TextField location = new TextField(defaultBase == null ? "" : defaultBase.toString());
        Button browse = new Button("Browse\u2026");
        Label hint = new Label("Use dots for a package: com.example.Main creates the folders com/example/ and the package line.");
        hint.setWrapText(true);
        Label preview = new Label();
        preview.setWrapText(true);
        hint.setPrefWidth(420);
        preview.setPrefWidth(420);
        // no empty gap when there is nothing to say (e.g. before a name is typed)
        preview.managedProperty().bind(preview.textProperty().isNotEmpty());
        preview.visibleProperty().bind(preview.textProperty().isNotEmpty());

        GridPane grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(8);
        grid.setPadding(new Insets(10, 0, 0, 0));
        ColumnConstraints c0 = new ColumnConstraints();
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        grid.getColumnConstraints().addAll(c0, c1, new ColumnConstraints());
        grid.add(new Label("File name:"), 0, 0);
        grid.add(name, 1, 0, 2, 1);
        grid.add(new Label("Location:"), 0, 1);
        grid.add(location, 1, 1);
        grid.add(browse, 2, 1);
        grid.add(hint, 1, 2, 2, 1);
        grid.add(preview, 1, 3, 2, 1);
        dialog.getDialogPane().setContent(grid);

        Node ok = dialog.getDialogPane().lookupButton(create);
        Runnable validate = () -> {
            Object[] r = evaluate(name.getText(), location.getText());
            preview.setText((String) r[1]);
            ok.setDisable(r[0] == null);
        };
        name.textProperty().addListener((o, a, b) -> validate.run());
        location.textProperty().addListener((o, a, b) -> validate.run());
        browse.setOnAction(e -> {
            DirectoryChooser dc = new DirectoryChooser();
            dc.setTitle("Choose location");
            try {
                Path cur = Path.of(location.getText().strip());
                if (Files.isDirectory(cur)) {
                    dc.setInitialDirectory(cur.toFile());
                }
            } catch (InvalidPathException ignored) {
                // no initial directory
            }
            File f = dc.showDialog(dialog.getDialogPane().getScene().getWindow());
            if (f != null) {
                location.setText(f.toString());
            }
        });
        validate.run();
        Platform.runLater(name::requestFocus);

        Optional<ButtonType> answer = dialog.showAndWait();
        if (answer.isEmpty() || answer.get() != create) {
            return Optional.empty();
        }
        Object[] r = evaluate(name.getText(), location.getText());
        return r[0] == null ? Optional.empty() : Optional.of((Result) r[0]);
    }

    /** @return {result or null, preview/error text} */
    private static Object[] evaluate(String rawName, String rawLocation) {
        String raw = rawName.strip();
        if (raw.toLowerCase().endsWith(".java")) {
            raw = raw.substring(0, raw.length() - 5);
        }
        raw = raw.replace('/', '.').replace('\\', '.');
        if (raw.isEmpty()) {
            return new Object[]{null, ""};
        }
        var error = JavaNames.validateQualifiedName(raw);
        if (error.isPresent()) {
            return new Object[]{null, error.get()};
        }
        if (rawLocation.isBlank()) {
            return new Object[]{null, "Choose a location."};
        }
        Path base;
        try {
            base = Path.of(rawLocation.strip()).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            return new Object[]{null, "The location is not a valid path."};
        }
        int dot = raw.lastIndexOf('.');
        String simple = raw.substring(dot + 1);
        String explicit = dot < 0 ? "" : raw.substring(0, dot);

        String inferred = ProjectExplorer.inferPackage(base);   // location below a "src" folder: its path is the package
        String pkg;
        Path folder;
        if (!explicit.isEmpty() && endsWithPackage(base, explicit)) {
            pkg = inferred.isEmpty() ? explicit : inferred;
            folder = base;
        } else {
            pkg = inferred.isEmpty() ? explicit : explicit.isEmpty() ? inferred : inferred + "." + explicit;
            folder = explicit.isEmpty() ? base : base.resolve(explicit.replace('.', File.separatorChar));
        }
        Path file = folder.resolve(simple + ".java");
        if (Files.exists(file)) {
            return new Object[]{null, file + " already exists."};
        }
        String text = "Will create: " + file + "\n" + (pkg.isEmpty() ? "Default package (no package line)." : "package " + pkg + ";");
        return new Object[]{new Result(base, file, pkg, simple), text};
    }

    private static boolean endsWithPackage(Path base, String pkg) {
        String[] parts = pkg.split("\\.");
        Path cur = base;
        for (int i = parts.length - 1; i >= 0; i--) {
            if (cur == null || cur.getFileName() == null || !cur.getFileName().toString().equals(parts[i])) {
                return false;
            }
            cur = cur.getParent();
        }
        return true;
    }
}
