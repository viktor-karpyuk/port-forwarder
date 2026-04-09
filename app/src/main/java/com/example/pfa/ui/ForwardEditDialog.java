package com.example.pfa.ui;

import com.example.pfa.core.ClusterRegistryService;
import com.example.pfa.core.PortUtil;
import com.example.pfa.model.ClusterEntry;
import com.example.pfa.model.Forward;
import com.example.pfa.model.ForwardGroup;
import com.example.pfa.model.PortMapping;
import com.example.pfa.store.GroupStore;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class ForwardEditDialog extends Dialog<Forward> {

    private final List<PortMappingRow> portRows = new ArrayList<>();
    private final VBox portsList = new VBox(4);

    record PortMappingRow(Spinner<Integer> remote, Spinner<Integer> local, Button autoBtn, Button removeBtn) {
        PortMapping toMapping() {
            commitSpinner(remote); commitSpinner(local);
            return new PortMapping(remote.getValue(), local.getValue());
        }
    }

    public ForwardEditDialog(ClusterRegistryService registry, GroupStore groupStore, Optional<Forward> existing) {
        final String[] preferredNs = { existing.map(Forward::namespace).orElse(null) };
        final String[] preferredTarget = { existing.map(Forward::targetName).orElse(null) };
        final AtomicBoolean prefilling = new AtomicBoolean(existing.isPresent());

        setTitle(existing.isPresent() ? "Edit forward" : "New forward");
        ButtonType ok = new ButtonType("Save", ButtonBar.ButtonData.OK_DONE);
        getDialogPane().getButtonTypes().addAll(ok, ButtonType.CANCEL);

        TextField name = new TextField();
        ComboBox<ClusterEntry> cluster = new ComboBox<>();
        java.util.List<ClusterEntry> opts = new java.util.ArrayList<>(registry.enabled());
        existing.ifPresent(f -> registry.list().stream()
                .filter(c -> c.id().equals(f.clusterId()) && opts.stream().noneMatch(o -> o.id().equals(c.id())))
                .findFirst().ifPresent(opts::add));
        cluster.getItems().setAll(opts);
        cluster.setConverter(new javafx.util.StringConverter<>() {
            public String toString(ClusterEntry c) { return c == null ? "" : c.contextName(); }
            public ClusterEntry fromString(String s) { return null; }
        });
        ComboBox<String> namespace = new ComboBox<>();
        namespace.setEditable(true);
        namespace.setPromptText("default");
        namespace.getEditor().setText("default");
        cluster.valueProperty().addListener((obs, ov, nv) -> {
            if (nv == null) return;
            String preserve = namespace.getEditor().getText();
            namespace.setPromptText("loading…"); namespace.getItems().clear();
            Thread.ofVirtual().start(() -> {
                var ns = registry.listNamespaces(nv.id());
                javafx.application.Platform.runLater(() -> {
                    namespace.getItems().setAll(ns); namespace.setPromptText("default");
                    String desired = preferredNs[0]; preferredNs[0] = null;
                    String pick;
                    if (desired != null && !desired.isBlank()) pick = desired;
                    else if (preserve != null && !preserve.isBlank() && ns.contains(preserve)) pick = preserve;
                    else if (ns.contains("default")) pick = "default";
                    else if (!ns.isEmpty()) pick = ns.getFirst();
                    else pick = preserve;
                    if (pick != null) { namespace.setValue(pick); namespace.getEditor().setText(pick); }
                });
            });
        });

        ComboBox<Forward.TargetKind> kind = new ComboBox<>();
        kind.getItems().setAll(Forward.TargetKind.values());
        kind.setValue(Forward.TargetKind.SERVICE);

        ComboBox<String> target = new ComboBox<>();
        target.setEditable(true);
        target.setMaxWidth(Double.MAX_VALUE);
        Runnable reloadTargets = () -> {
            ClusterEntry cl = cluster.getValue(); String ns = namespace.getEditor().getText();
            Forward.TargetKind k = kind.getValue();
            if (cl == null || ns == null || ns.isBlank() || k == null) return;
            target.getItems().setAll("(loading…)"); target.getSelectionModel().selectFirst();
            Thread.ofVirtual().start(() -> {
                var items = registry.listResources(cl.id(), ns.trim(), k);
                javafx.application.Platform.runLater(() -> {
                    String current = target.getEditor().getText();
                    target.getItems().setAll(items);
                    String desired = preferredTarget[0];
                    if (desired != null && !desired.isBlank()) {
                        preferredTarget[0] = null;
                        target.setValue(desired); target.getEditor().setText(desired);
                        prefilling.set(false);
                    } else if (items.contains(current)) target.getSelectionModel().select(current);
                    else prefilling.set(false);
                });
            });
        };
        kind.valueProperty().addListener((o, ov, nv) -> reloadTargets.run());
        namespace.valueProperty().addListener((o, ov, nv) -> reloadTargets.run());
        namespace.getEditor().focusedProperty().addListener((o, ov, nv) -> { if (!nv) reloadTargets.run(); });
        cluster.valueProperty().addListener((o, ov, nv) -> reloadTargets.run());

        // Port mappings
        target.valueProperty().addListener((o, ov, nv) -> {
            if (prefilling.get()) return;
            if (nv == null || nv.isBlank() || "(loading…)".equals(nv)) return;
            ClusterEntry cl = cluster.getValue(); String ns = namespace.getEditor().getText();
            Forward.TargetKind k = kind.getValue();
            if (cl == null || ns == null || k == null) return;
            Thread.ofVirtual().start(() -> {
                var ports = registry.allPorts(cl.id(), ns.trim(), k, nv);
                javafx.application.Platform.runLater(() -> {
                    portRows.clear(); portsList.getChildren().clear();
                    for (int p : ports) addPortRow(p, p);
                    if (portRows.isEmpty()) addPortRow(80, 80);
                });
            });
        });

        Button addPort = new Button("+ Add port mapping");
        addPort.setOnAction(e -> addPortRow(80, 0));

        existing.ifPresent(f -> {
            portRows.clear(); portsList.getChildren().clear();
            for (PortMapping pm : f.portMappings()) addPortRow(pm.remotePort(), pm.localPort());
        });
        if (portRows.isEmpty()) addPortRow(80, 0);

        TextField address = new TextField("127.0.0.1");
        CheckBox autoStart = new CheckBox("Start on app launch");
        CheckBox autoRestart = new CheckBox("Auto-restart on failure");
        autoRestart.setSelected(true);
        CheckBox useSubprocess = new CheckBox("Force kubectl subprocess");

        ComboBox<ForwardGroup> group = new ComboBox<>();
        group.setMaxWidth(Double.MAX_VALUE);
        ForwardGroup none = new ForwardGroup(null, "(none)", Instant.EPOCH);
        var gItems = new ArrayList<ForwardGroup>();
        gItems.add(none); gItems.addAll(groupStore.findAll());
        group.getItems().setAll(gItems); group.setValue(none);
        group.setConverter(new javafx.util.StringConverter<>() {
            public String toString(ForwardGroup g) { return g == null ? "" : g.name(); }
            public ForwardGroup fromString(String s) { return null; }
        });

        existing.ifPresent(f -> {
            name.setText(f.name());
            kind.setValue(f.targetKind());
            address.setText(f.address());
            autoStart.setSelected(f.autoStart());
            autoRestart.setSelected(f.autoRestart());
            useSubprocess.setSelected(f.useSubprocess());
            if (f.groupId() != null) gItems.stream().filter(g -> f.groupId().equals(g.id())).findFirst().ifPresent(group::setValue);
            registry.list().stream().filter(c -> c.id().equals(f.clusterId())).findFirst().ifPresent(cluster::setValue);
        });

        GridPane g = new GridPane();
        g.setHgap(12); g.setVgap(8); g.setPadding(new Insets(16));
        ColumnConstraints c0 = new ColumnConstraints(); c0.setMinWidth(110); c0.setHalignment(javafx.geometry.HPos.RIGHT);
        ColumnConstraints c1 = new ColumnConstraints(); c1.setMinWidth(260); c1.setHgrow(Priority.ALWAYS);
        g.getColumnConstraints().addAll(c0, c1);
        cluster.setMaxWidth(Double.MAX_VALUE);
        namespace.setMaxWidth(Double.MAX_VALUE);
        kind.setMaxWidth(Double.MAX_VALUE);

        int r = 0;
        g.add(new Label("Name"), 0, r); g.add(name, 1, r++);
        g.add(new Label("Cluster"), 0, r); g.add(cluster, 1, r++);
        g.add(new Label("Namespace"), 0, r); g.add(namespace, 1, r++);
        g.add(new Label("Kind"), 0, r); g.add(kind, 1, r++);
        g.add(new Label("Target"), 0, r); g.add(target, 1, r++);
        g.add(new Label("Port mappings"), 0, r);
        VBox portsBox = new VBox(4, portsList, addPort);
        g.add(portsBox, 1, r++);
        g.add(new Label("Address"), 0, r); g.add(address, 1, r++);
        g.add(new Label("Group"), 0, r); g.add(group, 1, r++);
        g.add(autoStart, 1, r++);
        g.add(autoRestart, 1, r++);
        g.add(useSubprocess, 1, r++);

        ScrollPane scroll = new ScrollPane(g);
        scroll.setFitToWidth(true); scroll.setPrefHeight(520);
        getDialogPane().setContent(scroll);
        getDialogPane().setPrefWidth(550);

        Button okBtn = (Button) getDialogPane().lookupButton(ok);
        okBtn.addEventFilter(javafx.event.ActionEvent.ACTION, ev -> {
            String tgt = effective(target); String ns = effective(namespace);
            String err = null;
            if (cluster.getValue() == null) err = "Pick a cluster.";
            else if (name.getText() == null || name.getText().isBlank()) err = "Name is required.";
            else if (ns == null || ns.isBlank()) err = "Namespace is required.";
            else if (tgt == null || tgt.isBlank()) err = "Target is required.";
            else if (portRows.isEmpty()) err = "At least one port mapping is required.";
            else { for (PortMappingRow pr : portRows) {
                int lp = pr.local.getValue();
                if (lp > 0 && !PortUtil.isPortFree(address.getText().trim(), lp)) {
                    int existingLp = existing.flatMap(f -> f.portMappings().stream()
                            .filter(pm -> pm.localPort() == lp).findFirst()).map(PortMapping::localPort).orElse(-1);
                    if (lp != existingLp) { err = "Local port " + lp + " is already in use."; break; }
                }
            }}
            if (err != null) { ev.consume(); new Alert(Alert.AlertType.ERROR, err).showAndWait(); }
        });

        setResultConverter(bt -> {
            if (bt != ok) return null;
            List<PortMapping> pms = portRows.stream().map(PortMappingRow::toMapping).toList();
            String id = existing.map(Forward::id).orElse(null);
            Instant created = existing.map(Forward::createdAt).orElse(Instant.now());
            return new Forward(id, name.getText().trim(), cluster.getValue().id(),
                    effective(namespace).trim(), kind.getValue(), effective(target).trim(),
                    pms, address.getText().trim(), autoStart.isSelected(), autoRestart.isSelected(),
                    useSubprocess.isSelected(),
                    group.getValue() == null ? null : group.getValue().id(),
                    created, Instant.now());
        });
    }

    private void addPortRow(int remote, int local) {
        Spinner<Integer> rsp = new Spinner<>(1, 65535, remote); rsp.setEditable(true); rsp.setPrefWidth(100);
        Spinner<Integer> lsp = new Spinner<>(0, 65535, local); lsp.setEditable(true); lsp.setPrefWidth(100);
        Button rem = new Button("×"); rem.setStyle("-fx-text-fill: red;");
        HBox row = new HBox(6, new Label("R"), rsp, new Label("→"), new Label("L"), lsp, rem);
        row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        PortMappingRow pr = new PortMappingRow(rsp, lsp, null, rem);
        rem.setOnAction(e -> { portRows.remove(pr); portsList.getChildren().remove(row); });
        portRows.add(pr);
        portsList.getChildren().add(row);
    }

    private static String effective(ComboBox<String> cb) {
        String v = cb.getValue();
        if (v != null && !v.isBlank()) return v;
        String t = cb.getEditor().getText();
        return t == null ? "" : t;
    }

    private static void commitSpinner(Spinner<Integer> s) {
        try { String txt = s.getEditor().getText();
            if (txt != null && !txt.isBlank()) s.getValueFactory().setValue(Integer.parseInt(txt.trim()));
        } catch (NumberFormatException ignored) {}
    }
}
