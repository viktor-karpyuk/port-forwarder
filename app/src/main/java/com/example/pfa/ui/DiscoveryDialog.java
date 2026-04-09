package com.example.pfa.ui;

import com.example.pfa.core.ClusterRegistryService;
import com.example.pfa.core.ForwardManager;
import com.example.pfa.model.*;
import com.example.pfa.store.GroupStore;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.control.cell.CheckBoxTableCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.time.Instant;
import java.util.*;

public class DiscoveryDialog extends Dialog<Integer> {

    private final Set<String> selected = new HashSet<>();

    public DiscoveryDialog(ClusterRegistryService registry, ForwardManager manager, GroupStore groupStore) {
        setTitle("Discover Services");
        setResizable(true);
        getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        ComboBox<ClusterEntry> cluster = new ComboBox<>();
        cluster.getItems().setAll(registry.enabled());
        cluster.setConverter(new javafx.util.StringConverter<>() {
            public String toString(ClusterEntry c) { return c == null ? "" : c.contextName(); }
            public ClusterEntry fromString(String s) { return null; }
        });
        ComboBox<String> namespace = new ComboBox<>();
        namespace.setEditable(true);
        namespace.getEditor().setText("default");

        ObservableList<DiscoveredResource> rows = FXCollections.observableArrayList();
        TableView<DiscoveredResource> table = new TableView<>(rows);
        table.setEditable(true);

        TableColumn<DiscoveredResource, Boolean> checkCol = new TableColumn<>("");
        checkCol.setCellValueFactory(c -> {
            SimpleBooleanProperty p = new SimpleBooleanProperty(selected.contains(key(c.getValue())));
            p.addListener((o, ov, nv) -> { if (nv) selected.add(key(c.getValue())); else selected.remove(key(c.getValue())); });
            return p;
        });
        checkCol.setCellFactory(CheckBoxTableCell.forTableColumn(checkCol));
        checkCol.setEditable(true);

        TableColumn<DiscoveredResource, String> nameCol = new TableColumn<>("Name");
        nameCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().name()));
        TableColumn<DiscoveredResource, String> kindCol = new TableColumn<>("Kind");
        kindCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().kind().name()));
        TableColumn<DiscoveredResource, String> portsCol = new TableColumn<>("Ports");
        portsCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().ports().toString()));
        table.getColumns().addAll(checkCol, nameCol, kindCol, portsCol);
        VBox.setVgrow(table, Priority.ALWAYS);

        TextField search = new TextField();
        search.setPromptText("Filter…");
        search.textProperty().addListener((o, ov, nv) -> {
            String q = nv == null ? "" : nv.toLowerCase();
            rows.setAll(rows.stream().filter(r -> r.name().toLowerCase().contains(q)).toList());
        });

        Button scanBtn = new Button("Scan");
        List<DiscoveredResource> allResults = new ArrayList<>();
        scanBtn.setOnAction(e -> {
            if (cluster.getValue() == null) return;
            String ns = namespace.getEditor().getText();
            Thread.ofVirtual().start(() -> {
                var results = registry.discoverResources(cluster.getValue().id(), ns);
                javafx.application.Platform.runLater(() -> { allResults.clear(); allResults.addAll(results); rows.setAll(results); });
            });
        });

        cluster.valueProperty().addListener((o, ov, nv) -> {
            if (nv == null) return;
            Thread.ofVirtual().start(() -> {
                var ns = registry.listNamespaces(nv.id());
                javafx.application.Platform.runLater(() -> namespace.getItems().setAll(ns));
            });
        });

        HBox top = new HBox(8, new Label("Cluster:"), cluster, new Label("NS:"), namespace, scanBtn, search);
        top.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        VBox box = new VBox(10, top, table);
        box.setPadding(new Insets(16));
        box.setPrefSize(700, 500);
        getDialogPane().setContent(box);

        setResultConverter(bt -> {
            if (bt != ButtonType.OK) return 0;
            int count = 0;
            for (DiscoveredResource r : allResults) {
                if (!selected.contains(key(r))) continue;
                List<PortMapping> pms = r.ports().stream().map(p -> new PortMapping(p, p)).toList();
                if (pms.isEmpty()) pms = List.of(new PortMapping(80, 80));
                manager.create(new Forward(null, r.name(), cluster.getValue().id(),
                        namespace.getEditor().getText(), r.kind(), r.name(), pms,
                        "127.0.0.1", false, true, false, null, Instant.now(), Instant.now()));
                count++;
            }
            return count;
        });
    }

    private String key(DiscoveredResource r) { return r.kind() + "/" + r.name(); }
}
