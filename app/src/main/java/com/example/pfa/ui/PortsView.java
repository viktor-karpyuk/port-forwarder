package com.example.pfa.ui;

import com.example.pfa.core.ForwardManager;
import com.example.pfa.core.PortScanner;
import com.example.pfa.model.SessionState;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;

public class PortsView extends VBox {

    private final ForwardManager manager;
    private final ObservableList<PortScanner.PortInfo> rows = FXCollections.observableArrayList();

    public PortsView(ForwardManager manager) {
        this.manager = manager;
        setSpacing(12);
        setPadding(new Insets(24));

        Label title = new Label("Port Allocation Map");
        title.getStyleClass().add("title-2");

        Spinner<Integer> from = new Spinner<>(1, 65535, 1024);
        from.setEditable(true); from.setPrefWidth(100);
        Spinner<Integer> to = new Spinner<>(1, 65535, 65535);
        to.setEditable(true); to.setPrefWidth(100);
        Button scan = new Button("Scan");
        Button preset = new Button("3000–10000");
        preset.setOnAction(e -> { from.getValueFactory().setValue(3000); to.getValueFactory().setValue(10000); });

        TableView<PortScanner.PortInfo> table = new TableView<>(rows);
        TableColumn<PortScanner.PortInfo, String> portCol = new TableColumn<>("Port");
        portCol.setCellValueFactory(c -> new SimpleStringProperty(String.valueOf(c.getValue().port())));
        TableColumn<PortScanner.PortInfo, String> ownerCol = new TableColumn<>("Owner");
        ownerCol.setCellValueFactory(c -> new SimpleStringProperty(
                c.getValue().processName() + " (PID " + c.getValue().pid() + ")"));
        TableColumn<PortScanner.PortInfo, String> oursCol = new TableColumn<>("Ours");
        oursCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().ownedByUs() ? "yes" : ""));
        oursCol.setCellFactory(col -> new TableCell<>() {
            @Override protected void updateItem(String v, boolean empty) {
                super.updateItem(v, empty);
                if (empty || v == null) { setText(null); setStyle(""); return; }
                setText(v);
                setStyle(v.equals("yes") ? "-fx-text-fill: #16a34a; -fx-font-weight: bold;" : "");
            }
        });
        table.getColumns().addAll(portCol, ownerCol, oursCol);
        VBox.setVgrow(table, Priority.ALWAYS);

        scan.setOnAction(e -> doScan(from.getValue(), to.getValue()));

        HBox toolbar = new HBox(8, new Label("Range:"), from, new Label("–"), to, preset, scan);
        toolbar.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        getChildren().addAll(title, toolbar, table);
        doScan(1024, 65535);
    }

    private void doScan(int lo, int hi) {
        Executors.newVirtualThreadPerTaskExecutor().submit(() -> {
            Set<Integer> ours = new HashSet<>();
            for (var f : manager.list()) {
                SessionState s = manager.state(f.id());
                if (s.actualLocalPorts() != null) ours.addAll(s.actualLocalPorts());
            }
            var scanner = new PortScanner(ours);
            var result = scanner.scan().stream()
                    .filter(p -> p.port() >= lo && p.port() <= hi).toList();
            javafx.application.Platform.runLater(() -> rows.setAll(result));
        });
    }
}
