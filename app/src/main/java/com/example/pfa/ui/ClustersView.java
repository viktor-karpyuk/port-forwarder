package com.example.pfa.ui;

import com.example.pfa.core.ClusterRegistryService;
import com.example.pfa.model.ClusterEntry;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.control.cell.CheckBoxTableCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

public class ClustersView extends VBox {

    private final ClusterRegistryService registry;
    private final com.example.pfa.auth.CloudAuthService authService;
    private final ObservableList<ClusterEntry> rows = FXCollections.observableArrayList();

    public ClustersView(ClusterRegistryService registry, com.example.pfa.auth.CloudAuthService authService) {
        this.registry = registry;
        this.authService = authService;
        setSpacing(12);
        setPadding(new Insets(24));

        Label title = new Label("Clusters");
        title.getStyleClass().add("title-2");

        TableView<ClusterEntry> table = new TableView<>(rows);

        TableColumn<ClusterEntry, Boolean> enCol = new TableColumn<>("Enabled");
        enCol.setCellValueFactory(c -> {
            javafx.beans.property.SimpleBooleanProperty p =
                    new javafx.beans.property.SimpleBooleanProperty(c.getValue().enabled());
            p.addListener((o, ov, nv) -> registry.setEnabled(c.getValue().id(), nv));
            return p;
        });
        enCol.setCellFactory(CheckBoxTableCell.forTableColumn(enCol));
        enCol.setEditable(true);

        TableColumn<ClusterEntry, String> nameCol = col("Context", c -> c.contextName());
        TableColumn<ClusterEntry, String> serverCol = col("Server", c -> c.server());
        TableColumn<ClusterEntry, String> userCol = col("User", c -> c.user());
        TableColumn<ClusterEntry, String> nsCol = col("Namespace", c -> c.namespace());
        TableColumn<ClusterEntry, String> reachCol = col("Reachable",
                c -> c.reachable() ? "yes" : (c.lastError() == null ? "?" : "no: " + c.lastError()));

        TableColumn<ClusterEntry, String> tierCol = new TableColumn<>("Environment");
        tierCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().envTier().displayName()));
        tierCol.setCellFactory(column -> new TableCell<>() {
            @Override protected void updateItem(String v, boolean empty) {
                super.updateItem(v, empty);
                if (empty || v == null) { setText(null); setStyle(""); return; }
                var tier = com.example.pfa.model.EnvTier.valueOf(v.toUpperCase());
                setText(v);
                setStyle("-fx-text-fill: " + tier.color() + "; -fx-font-weight: bold;");
            }
        });

        // ComboBox for changing tier
        TableColumn<ClusterEntry, com.example.pfa.model.EnvTier> tierEditCol = new TableColumn<>("Set Tier");
        tierEditCol.setCellFactory(col -> new TableCell<>() {
            final ComboBox<com.example.pfa.model.EnvTier> combo = new ComboBox<>();
            { combo.getItems().setAll(com.example.pfa.model.EnvTier.values());
              combo.setOnAction(e -> {
                  ClusterEntry ce = getTableView().getItems().get(getIndex());
                  registry.setEnvTier(ce.id(), combo.getValue());
              }); }
            @Override protected void updateItem(com.example.pfa.model.EnvTier v, boolean empty) {
                super.updateItem(v, empty);
                if (empty) { setGraphic(null); return; }
                ClusterEntry ce = getTableView().getItems().get(getIndex());
                combo.setValue(ce.envTier());
                setGraphic(combo);
            }
        });

        TableColumn<ClusterEntry, String> authCol = new TableColumn<>("Auth");
        authCol.setCellFactory(col -> new TableCell<>() {
            @Override protected void updateItem(String v, boolean empty) {
                super.updateItem(v, empty);
                if (empty || getTableView().getItems().size() <= getIndex() || getIndex() < 0) { setText(null); setStyle(""); setGraphic(null); return; }
                ClusterEntry ce = getTableView().getItems().get(getIndex());
                var session = authService.sessionForCluster(ce.id());
                if (session.isEmpty()) { setText("—"); setStyle("-fx-text-fill: #6b7280;"); setGraphic(null); return; }
                var s = session.get();
                setText(s.displayLabel() + " [" + s.status().displayName() + "]");
                setStyle("-fx-text-fill: " + s.status().color() + ";");
            }
        });
        authCol.setCellValueFactory(c -> new SimpleStringProperty("")); // dummy, cell overrides

        TableColumn<ClusterEntry, Void> authActionCol = new TableColumn<>("Auth Action");
        authActionCol.setCellFactory(col -> new TableCell<>() {
            final Button reauth = new Button("Re-authenticate");
            {
                reauth.setOnAction(e -> {
                    ClusterEntry ce = getTableView().getItems().get(getIndex());
                    var session = authService.sessionForCluster(ce.id());
                    session.ifPresent(s -> {
                        reauth.setText("Waiting…");
                        reauth.setDisable(true);
                        authService.reAuthenticate(s.id()).thenAccept(ok -> {
                            javafx.application.Platform.runLater(() -> {
                                reauth.setText("Re-authenticate");
                                reauth.setDisable(false);
                                if (ok) getTableView().refresh();
                            });
                        });
                    });
                });
            }
            @Override protected void updateItem(Void v, boolean empty) {
                super.updateItem(v, empty);
                if (empty || getTableView().getItems().size() <= getIndex() || getIndex() < 0) { setGraphic(null); return; }
                ClusterEntry ce = getTableView().getItems().get(getIndex());
                var session = authService.sessionForCluster(ce.id());
                if (session.isPresent() && session.get().status() != com.example.pfa.auth.AuthStatus.UNKNOWN) {
                    setGraphic(reauth);
                } else {
                    setGraphic(null);
                }
            }
        });

        table.getColumns().addAll(enCol, nameCol, tierCol, tierEditCol, authCol, authActionCol, serverCol, userCol, nsCol, reachCol);
        table.setEditable(true);
        VBox.setVgrow(table, Priority.ALWAYS);

        Button rescan = new Button("Rescan");
        rescan.setOnAction(e -> registry.rescan());
        Button probe = new Button("Probe selected");
        probe.disableProperty().bind(table.getSelectionModel().selectedItemProperty().isNull());
        probe.setOnAction(e -> {
            ClusterEntry sel = table.getSelectionModel().getSelectedItem();
            if (sel != null) registry.probe(sel.id());
        });
        HBox actions = new HBox(8, rescan, probe);

        getChildren().addAll(title, actions, table);

        registry.addListener(list -> Platform.runLater(() -> rows.setAll(list)));
        rows.setAll(registry.list());
    }

    private TableColumn<ClusterEntry, String> col(String name, java.util.function.Function<ClusterEntry, String> f) {
        TableColumn<ClusterEntry, String> c = new TableColumn<>(name);
        c.setCellValueFactory(cd -> new SimpleStringProperty(String.valueOf(f.apply(cd.getValue()))));
        return c;
    }
}
