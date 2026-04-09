package com.example.pfa.ui;

import com.example.pfa.model.ForwardGroup;
import com.example.pfa.store.GroupStore;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

public class ManageGroupsDialog extends Dialog<Void> {

    public ManageGroupsDialog(GroupStore store) {
        setTitle("Manage groups");
        getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        ObservableList<ForwardGroup> rows = FXCollections.observableArrayList(store.findAll());
        ListView<ForwardGroup> list = new ListView<>(rows);
        list.setCellFactory(lv -> new ListCell<>() {
            @Override protected void updateItem(ForwardGroup g, boolean empty) {
                super.updateItem(g, empty);
                setText(empty || g == null ? null : g.name());
            }
        });
        list.setPrefHeight(220);

        TextField nameField = new TextField();
        nameField.setPromptText("New group name");

        Button add = new Button("Add");
        add.setOnAction(e -> {
            String n = nameField.getText() == null ? "" : nameField.getText().trim();
            if (n.isBlank()) return;
            try {
                store.create(n);
                rows.setAll(store.findAll());
                nameField.clear();
            } catch (Exception ex) {
                new Alert(Alert.AlertType.ERROR, "Add failed: " + ex.getMessage()).showAndWait();
            }
        });

        Button rename = new Button("Rename");
        rename.disableProperty().bind(list.getSelectionModel().selectedItemProperty().isNull());
        rename.setOnAction(e -> {
            ForwardGroup sel = list.getSelectionModel().getSelectedItem();
            if (sel == null) return;
            TextInputDialog d = new TextInputDialog(sel.name());
            d.setHeaderText("Rename group");
            d.showAndWait().ifPresent(n -> {
                if (!n.isBlank()) {
                    store.rename(sel.id(), n.trim());
                    rows.setAll(store.findAll());
                }
            });
        });

        Button delete = new Button("Delete");
        delete.disableProperty().bind(list.getSelectionModel().selectedItemProperty().isNull());
        delete.setOnAction(e -> {
            ForwardGroup sel = list.getSelectionModel().getSelectedItem();
            if (sel == null) return;
            Alert a = new Alert(Alert.AlertType.CONFIRMATION,
                    "Delete group \"" + sel.name() + "\"? Forwards in this group will become ungrouped.",
                    ButtonType.OK, ButtonType.CANCEL);
            a.showAndWait().ifPresent(bt -> {
                if (bt == ButtonType.OK) {
                    store.delete(sel.id());
                    rows.setAll(store.findAll());
                }
            });
        });

        HBox addRow = new HBox(6, nameField, add);
        HBox.setHgrow(nameField, Priority.ALWAYS);
        HBox actions = new HBox(6, rename, delete);
        VBox box = new VBox(10, list, addRow, actions);
        box.setPadding(new Insets(16));
        box.setPrefWidth(380);
        getDialogPane().setContent(box);
    }
}
