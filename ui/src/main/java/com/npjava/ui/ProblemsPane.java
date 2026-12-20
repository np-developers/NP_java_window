package com.npjava.ui;

import com.npjava.core.build.Diagnostic;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.BorderPane;

import java.util.List;
import java.util.function.Consumer;

/** Table of compiler errors/warnings; double-click navigates to the source location. */
final class ProblemsPane extends BorderPane {

    private final TableView<Diagnostic> table = new TableView<>();
    private Consumer<Diagnostic> onNavigate = d -> { };

    ProblemsPane() {
        TableColumn<Diagnostic, String> sev = new TableColumn<>("Severity");
        sev.setCellValueFactory(c -> new ReadOnlyStringWrapper(label(c.getValue().severity())));
        sev.setPrefWidth(80);
        TableColumn<Diagnostic, String> file = new TableColumn<>("File");
        file.setCellValueFactory(c -> new ReadOnlyStringWrapper(
                c.getValue().file() == null ? "" : String.valueOf(c.getValue().file().getFileName())));
        file.setPrefWidth(180);
        TableColumn<Diagnostic, String> line = new TableColumn<>("Line");
        line.setCellValueFactory(c -> new ReadOnlyStringWrapper(
                c.getValue().line() > 0 ? c.getValue().line() + (c.getValue().column() > 0 ? ":" + c.getValue().column() : "") : ""));
        line.setPrefWidth(70);
        TableColumn<Diagnostic, String> msg = new TableColumn<>("Message");
        msg.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().message()));
        msg.setPrefWidth(700);
        table.getColumns().add(sev);
        table.getColumns().add(file);
        table.getColumns().add(line);
        table.getColumns().add(msg);
        table.setPlaceholder(new Label("No problems"));
        table.setRowFactory(tv -> {
            javafx.scene.control.TableRow<Diagnostic> row = new javafx.scene.control.TableRow<>();
            row.setOnMouseClicked(e -> {
                if (e.getClickCount() == 2 && !row.isEmpty()) {
                    onNavigate.accept(row.getItem());
                }
            });
            return row;
        });
        setCenter(table);
    }

    private static String label(Diagnostic.Severity s) {
        return switch (s) {
            case ERROR -> "Error";
            case WARNING -> "Warning";
            case NOTE -> "Note";
        };
    }

    void setOnNavigate(Consumer<Diagnostic> handler) {
        this.onNavigate = handler;
    }

    void show(List<Diagnostic> diagnostics) {
        table.setItems(FXCollections.observableArrayList(diagnostics));
    }

    void clear() {
        table.getItems().clear();
    }
}
