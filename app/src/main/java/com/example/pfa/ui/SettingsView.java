package com.example.pfa.ui;

import com.example.pfa.Main;
import com.example.pfa.core.KubeconfigDiscoveryService;
import com.example.pfa.model.KubeconfigSource;
import com.example.pfa.store.SettingsStore;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import java.io.File;

public class SettingsView extends VBox {

    public SettingsView(KubeconfigDiscoveryService discovery, SettingsStore settingsStore) {
        setSpacing(16);
        setPadding(new Insets(24));

        // -- Theme --
        Label themeTitle = new Label("Appearance");
        themeTitle.getStyleClass().add("title-3");
        ComboBox<String> theme = new ComboBox<>();
        theme.getItems().addAll("light", "dark");
        theme.setValue(settingsStore.getTheme());
        theme.setOnAction(e -> {
            settingsStore.setTheme(theme.getValue());
            Main.applyTheme(theme.getValue());
        });
        HBox themeRow = new HBox(8, new Label("Theme:"), theme);

        // -- Kubeconfig sources --
        Label srcTitle = new Label("Kubeconfig sources");
        srcTitle.getStyleClass().add("title-3");
        ObservableList<KubeconfigSource> rows = FXCollections.observableArrayList(discovery.list());
        TableView<KubeconfigSource> table = new TableView<>(rows);
        TableColumn<KubeconfigSource, String> originCol = new TableColumn<>("Origin");
        originCol.setCellValueFactory(c -> new javafx.beans.property.SimpleStringProperty(c.getValue().origin().name()));
        TableColumn<KubeconfigSource, String> pathCol = new TableColumn<>("Path");
        pathCol.setCellValueFactory(c -> new javafx.beans.property.SimpleStringProperty(c.getValue().path()));
        pathCol.setPrefWidth(520);
        TableColumn<KubeconfigSource, String> errCol = new TableColumn<>("Status");
        errCol.setCellValueFactory(c -> new javafx.beans.property.SimpleStringProperty(
                c.getValue().error() == null ? "ok" : c.getValue().error()));
        table.getColumns().addAll(originCol, pathCol, errCol);
        VBox.setVgrow(table, Priority.ALWAYS);

        Button rescan = new Button("Rescan");
        rescan.setOnAction(e -> discovery.scan());
        Button addPath = new Button("Add path…");
        addPath.setOnAction(e -> {
            FileChooser fc = new FileChooser(); fc.setTitle("Select kubeconfig");
            File f = fc.showOpenDialog(getScene().getWindow());
            if (f != null) discovery.addUserPath(f.toPath());
        });
        Button importBtn = new Button("Import kubeconfig…");
        importBtn.setOnAction(e -> {
            FileChooser fc = new FileChooser(); fc.setTitle("Import kubeconfig");
            File f = fc.showOpenDialog(getScene().getWindow());
            if (f != null) { try { discovery.importKubeconfig(f.toPath(), f.getName()); }
            catch (Exception ex) { new Alert(Alert.AlertType.ERROR, "Import failed: " + ex.getMessage()).showAndWait(); } }
        });
        Button remove = new Button("Remove");
        remove.disableProperty().bind(table.getSelectionModel().selectedItemProperty().isNull());
        remove.setOnAction(e -> { KubeconfigSource sel = table.getSelectionModel().getSelectedItem(); if (sel != null) discovery.remove(sel.id()); });
        Button openLogs = new Button("Open log folder");
        openLogs.setOnAction(e -> {
            try { java.awt.Desktop.getDesktop().open(com.example.pfa.store.AppPaths.dataDir().toFile()); }
            catch (Exception ex) { new Alert(Alert.AlertType.ERROR, "Open failed: " + ex.getMessage()).showAndWait(); }
        });

        HBox actions = new HBox(8, rescan, addPath, importBtn, remove, openLogs);
        discovery.addListener(list -> Platform.runLater(() -> rows.setAll(list)));

        getChildren().addAll(themeTitle, themeRow, srcTitle, actions, table);
    }
}
