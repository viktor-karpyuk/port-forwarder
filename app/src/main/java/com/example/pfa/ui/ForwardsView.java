package com.example.pfa.ui;

import com.example.pfa.auth.CloudAuthService;
import com.example.pfa.core.ClusterRegistryService;
import com.example.pfa.core.ForwardManager;
import com.example.pfa.core.PfaConfigService;
import com.example.pfa.events.EventBus;
import com.example.pfa.model.*;
import com.example.pfa.store.ClusterStore;
import com.example.pfa.store.GroupStore;
import com.example.pfa.store.ProfileStore;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.DataFormat;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.kordamp.ikonli.javafx.FontIcon;

import java.io.File;
import java.nio.file.Files;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ForwardsView extends VBox {

    private final ForwardManager manager;
    private final ClusterRegistryService registry;
    private final EventBus eventBus;
    private final GroupStore groupStore;
    private final ProfileStore profileStore;
    private final PfaConfigService configService;
    private final ClusterStore clusterStore;
    private volatile CloudAuthService cloudAuthService;
    private final ExecutorService bg = Executors.newVirtualThreadPerTaskExecutor();
    private final TextField searchField = new TextField();

    sealed interface Node permits GroupNode, ForwardNode {}
    record GroupNode(ForwardGroup group) implements Node {}
    record ForwardNode(Forward forward) implements Node {}

    private final TreeItem<Node> rootItem = new TreeItem<>(new GroupNode(null));
    private final TreeTableView<Node> tree = new TreeTableView<>(rootItem);
    private final Map<String, SessionState> states = new HashMap<>();
    private String searchQuery = "";

    public ForwardsView(ForwardManager manager, ClusterRegistryService registry,
                        EventBus eventBus, GroupStore groupStore, ProfileStore profileStore,
                        PfaConfigService configService, ClusterStore clusterStore) {
        this.manager = manager;
        this.registry = registry;
        this.eventBus = eventBus;
        this.groupStore = groupStore;
        this.profileStore = profileStore;
        this.configService = configService;
        this.clusterStore = clusterStore;
        setSpacing(8);
        setPadding(new Insets(16));

        Label title = new Label("Forwards");
        title.getStyleClass().add("title-2");

        // Toolbar row 1: core actions
        Button add = new Button("New forward");
        add.setOnAction(e -> openNewForward());
        Button discover = new Button("Discover");
        discover.setOnAction(e -> {
            DiscoveryDialog d = new DiscoveryDialog(registry, manager, groupStore);
            d.initOwner(getScene().getWindow());
            d.showAndWait().ifPresent(n -> { if (n > 0) refresh(); });
        });
        Button manageGroups = new Button("Groups");
        manageGroups.setOnAction(e -> { new ManageGroupsDialog(groupStore).showAndWait(); refresh(); });
        Button importBtn = new Button("Import");
        importBtn.setOnAction(e -> doImport());
        Button exportBtn = new Button("Export");
        exportBtn.setOnAction(e -> doExport());

        Region sp1 = new Region(); HBox.setHgrow(sp1, Priority.ALWAYS);
        HBox toolbar1 = new HBox(6, add, discover, manageGroups, sp1, importBtn, exportBtn);
        toolbar1.setAlignment(Pos.CENTER_LEFT);

        // Toolbar row 2: search + profile
        searchField.setPromptText("Search forwards… (Cmd+F)");
        searchField.setPrefWidth(220);
        searchField.textProperty().addListener((o, ov, nv) -> { searchQuery = nv == null ? "" : nv.toLowerCase(); refresh(); });
        ComboBox<Profile> profileCb = new ComboBox<>();
        profileCb.setPromptText("Profiles");
        profileCb.setConverter(new javafx.util.StringConverter<>() {
            public String toString(Profile p) { return p == null ? "" : p.name(); }
            public Profile fromString(String s) { return null; }
        });
        Button reloadProfiles = new Button("⟳");
        reloadProfiles.setOnAction(e -> profileCb.getItems().setAll(profileStore.findAll()));
        profileCb.getItems().setAll(profileStore.findAll());
        Button switchProfile = new Button("Switch");
        switchProfile.setOnAction(e -> {
            Profile p = profileCb.getValue();
            if (p != null) bg.submit(() -> { manager.switchProfile(p.id()); Platform.runLater(this::refresh); });
        });
        Button saveCurrent = new Button("Save current");
        saveCurrent.setOnAction(e -> {
            TextInputDialog d = new TextInputDialog("New profile");
            d.setHeaderText("Save running forwards as a profile");
            d.showAndWait().ifPresent(name -> {
                if (!name.isBlank()) {
                    manager.saveCurrentAsProfile(name.trim());
                    profileCb.getItems().setAll(profileStore.findAll());
                }
            });
        });
        Region sp2 = new Region(); HBox.setHgrow(sp2, Priority.ALWAYS);
        HBox toolbar2 = new HBox(6, searchField, sp2, profileCb, reloadProfiles, switchProfile, saveCurrent);
        toolbar2.setAlignment(Pos.CENTER_LEFT);

        // Tree table
        TreeTableColumn<Node, Node> nameCol = new TreeTableColumn<>("Name");
        nameCol.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue().getValue()));
        nameCol.setCellFactory(c -> nameCell());
        nameCol.setPrefWidth(380);
        TreeTableColumn<Node, Node> actionsCol = new TreeTableColumn<>("");
        actionsCol.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue().getValue()));
        actionsCol.setCellFactory(c -> actionsCell());
        actionsCol.setPrefWidth(240);
        tree.getColumns().addAll(nameCol, actionsCol);
        tree.setShowRoot(false);
        rootItem.setExpanded(true);
        installDragAndDrop();
        VBox.setVgrow(tree, Priority.ALWAYS);

        getChildren().addAll(title, toolbar1, toolbar2, tree);

        eventBus.onState(s -> Platform.runLater(() -> { states.put(s.forwardId(), s); tree.refresh(); }));
        refresh();
    }

    public void setCloudAuthService(CloudAuthService cas) { this.cloudAuthService = cas; }
    public void openNewForward() { openEdit(null); }
    public void focusSearch() { searchField.requestFocus(); }

    private void refresh() {
        Set<String> expanded = new HashSet<>();
        for (TreeItem<Node> item : rootItem.getChildren()) {
            if (item.isExpanded() && item.getValue() instanceof GroupNode g)
                expanded.add(g.group() == null ? "__none__" : g.group().id());
        }
        rootItem.getChildren().clear();
        List<Forward> all = manager.list();
        for (Forward f : all) states.putIfAbsent(f.id(), manager.state(f.id()));
        states.keySet().retainAll(all.stream().map(Forward::id).collect(java.util.stream.Collectors.toSet()));

        // Filter
        List<Forward> filtered = all;
        if (!searchQuery.isBlank()) {
            filtered = all.stream().filter(f ->
                    f.name().toLowerCase().contains(searchQuery)
                            || f.namespace().toLowerCase().contains(searchQuery)
                            || f.targetName().toLowerCase().contains(searchQuery)).toList();
        }

        List<ForwardGroup> groups = new ArrayList<>(groupStore.findAll());
        Map<String, List<Forward>> byGroup = new LinkedHashMap<>();
        for (ForwardGroup g : groups) byGroup.put(g.id(), new ArrayList<>());
        List<Forward> ungrouped = new ArrayList<>();
        for (Forward f : filtered) {
            if (f.groupId() != null && byGroup.containsKey(f.groupId())) byGroup.get(f.groupId()).add(f);
            else ungrouped.add(f);
        }
        for (ForwardGroup g : groups) {
            List<Forward> children = byGroup.get(g.id());
            if (children.isEmpty() && !searchQuery.isBlank()) continue;
            TreeItem<Node> gi = new TreeItem<>(new GroupNode(g));
            for (Forward f : children) gi.getChildren().add(new TreeItem<>(new ForwardNode(f)));
            gi.setExpanded(expanded.contains(g.id()) || expanded.isEmpty());
            rootItem.getChildren().add(gi);
        }
        if (!ungrouped.isEmpty() || groups.isEmpty()) {
            TreeItem<Node> none = new TreeItem<>(new GroupNode(null));
            for (Forward f : ungrouped) none.getChildren().add(new TreeItem<>(new ForwardNode(f)));
            none.setExpanded(expanded.contains("__none__") || expanded.isEmpty());
            rootItem.getChildren().add(none);
        }
    }

    // --- Cells ---
    private TreeTableCell<Node, Node> nameCell() {
        return new TreeTableCell<>() {
            final Label dot = new Label("●");
            final Label name = new Label();
            final HBox box = new HBox(8, dot, name);
            { box.setAlignment(Pos.CENTER_LEFT); }
            @Override protected void updateItem(Node n, boolean empty) {
                super.updateItem(n, empty);
                if (empty || n == null) { setGraphic(null); return; }
                if (n instanceof GroupNode g) {
                    String label = g.group() == null ? "Ungrouped" : g.group().name();
                    int total = getTreeTableRow().getTreeItem().getChildren().size();
                    long running = getTreeTableRow().getTreeItem().getChildren().stream()
                            .map(TreeItem::getValue).filter(v -> v instanceof ForwardNode)
                            .map(v -> ((ForwardNode)v).forward())
                            .filter(f -> { var s = states.get(f.id()); return s != null && s.status() == SessionState.Status.RUNNING; })
                            .count();
                    Label h = new Label(label + "   " + running + "/" + total);
                    h.setStyle("-fx-font-weight: bold; -fx-font-size: 13px;");
                    setGraphic(h);
                } else if (n instanceof ForwardNode fn) {
                    Forward f = fn.forward();
                    SessionState s = states.getOrDefault(f.id(), SessionState.stopped(f.id()));
                    String color = switch (s.status()) {
                        case RUNNING -> "#16a34a"; case STARTING, RECONNECTING -> "#d97706";
                        case ERROR -> "#dc2626"; case TTL_EXPIRED -> "#9333ea"; default -> "#9ca3af";
                    };
                    dot.setStyle("-fx-text-fill: " + color + "; -fx-font-size: 14px;");
                    String tierBadge = "";
                    var cluster = registry.list().stream().filter(x -> x.id().equals(f.clusterId())).findFirst();
                    if (cluster.isPresent() && cluster.get().envTier() == EnvTier.PROD)
                        tierBadge = " [PROD]";
                    name.setText(f.name() + tierBadge);
                    setGraphic(box);
                }
            }
        };
    }

    private TreeTableCell<Node, Node> actionsCell() {
        return new TreeTableCell<>() {
            @Override protected void updateItem(Node n, boolean empty) {
                super.updateItem(n, empty);
                if (empty || n == null) { setGraphic(null); return; }
                if (n instanceof GroupNode g) {
                    Button startAll = iconButton("fth-play", "Start all");
                    Button stopAll = iconButton("fth-square", "Stop all");
                    String gid = g.group() == null ? null : g.group().id();
                    startAll.setOnAction(e -> bg.submit(() -> manager.startGroup(gid)));
                    stopAll.setOnAction(e -> bg.submit(() -> manager.stopGroup(gid)));
                    setGraphic(new HBox(6, startAll, stopAll));
                } else if (n instanceof ForwardNode fn) {
                    Forward f = fn.forward();
                    SessionState s = states.getOrDefault(f.id(), SessionState.stopped(f.id()));
                    boolean running = s.status() == SessionState.Status.RUNNING
                            || s.status() == SessionState.Status.STARTING
                            || s.status() == SessionState.Status.RECONNECTING;
                    Button toggle = iconButton(running ? "fth-square" : "fth-play", running ? "Stop" : "Start");
                    Button logs = iconButton("fth-file-text", "Logs");
                    Button edit = iconButton("fth-edit-2", "Edit");
                    Button clone = iconButton("fth-copy", "Clone");
                    Button del = iconButton("fth-trash-2", "Delete");
                    // Re-auth button for AUTH_EXPIRED
                    boolean authExpired = s.status() == SessionState.Status.AUTH_EXPIRED;
                    Button reauth = iconButton("fth-key", "Re-authenticate");
                    reauth.setVisible(authExpired);
                    reauth.setManaged(authExpired);
                    reauth.setOnAction(e -> {
                        if (cloudAuthService != null) {
                            var session = cloudAuthService.sessionForCluster(f.clusterId());
                            session.ifPresent(sess -> {
                                bg.submit(() -> {
                                    cloudAuthService.reAuthenticate(sess.id()).thenAccept(ok -> {
                                        if (ok) Platform.runLater(() -> {
                                            manager.recoverAfterReAuth(sess.id());
                                            refresh();
                                        });
                                    });
                                });
                            });
                        }
                    });

                    toggle.setOnAction(e -> {
                        // Prod confirmation
                        if (!running) {
                            var cl = registry.list().stream().filter(x -> x.id().equals(f.clusterId())).findFirst();
                            if (cl.isPresent() && cl.get().envTier() == EnvTier.PROD) {
                                Alert a = new Alert(Alert.AlertType.WARNING,
                                        "You are about to forward to a PRODUCTION cluster.\nContinue?",
                                        ButtonType.OK, ButtonType.CANCEL);
                                a.initOwner(getScene().getWindow());
                                var r = a.showAndWait();
                                if (r.isEmpty() || r.get() != ButtonType.OK) return;
                            }
                        }
                        if (running) bg.submit(() -> manager.stop(f.id()));
                        else bg.submit(() -> manager.start(f.id()));
                    });
                    edit.setOnAction(e -> openEdit(f));
                    clone.setOnAction(e -> openClone(f));
                    logs.setOnAction(e -> showLogs(f));
                    del.setOnAction(e -> confirmDelete(f));
                    HBox box = new HBox(6, toggle, reauth, logs, edit, clone, del);
                    box.setAlignment(Pos.CENTER_RIGHT);
                    setGraphic(box);
                }
            }
        };
    }

    // --- Drag and drop ---
    private void installDragAndDrop() {
        DataFormat fmt = new DataFormat("application/x-pfa-forward-id");
        tree.setRowFactory(tv -> {
            TreeTableRow<Node> row = new TreeTableRow<>() {
                final Tooltip tip = new Tooltip();
                { tip.setShowDelay(javafx.util.Duration.millis(300)); }
                @Override protected void updateItem(Node n, boolean empty) {
                    super.updateItem(n, empty);
                    if (empty || n == null) { Tooltip.uninstall(this, tip); return; }
                    if (n instanceof ForwardNode fn) { tip.setText(buildTooltip(fn.forward())); Tooltip.install(this, tip); }
                    else Tooltip.uninstall(this, tip);
                }
            };
            row.setOnDragDetected(ev -> {
                if (row.getItem() instanceof ForwardNode fn) {
                    var db = row.startDragAndDrop(TransferMode.MOVE);
                    var cc = new javafx.scene.input.ClipboardContent();
                    cc.put(fmt, fn.forward().id()); cc.putString(fn.forward().name());
                    db.setContent(cc); ev.consume();
                }
            });
            row.setOnDragOver(ev -> {
                if (ev.getDragboard().hasContent(fmt)) { ev.acceptTransferModes(TransferMode.MOVE); row.setStyle("-fx-background-color: #e0f2fe;"); }
                ev.consume();
            });
            row.setOnDragExited(ev -> row.setStyle(""));
            row.setOnDragDropped(ev -> {
                var db = ev.getDragboard();
                if (db.hasContent(fmt)) { moveForward((String) db.getContent(fmt), resolveGroupId(row.getTreeItem())); ev.setDropCompleted(true); }
                row.setStyle(""); ev.consume();
            });
            return row;
        });
    }

    private String resolveGroupId(TreeItem<Node> t) {
        if (t == null) return null;
        if (t.getValue() instanceof GroupNode g) return g.group() == null ? null : g.group().id();
        if (t.getValue() instanceof ForwardNode && t.getParent() != null && t.getParent().getValue() instanceof GroupNode g)
            return g.group() == null ? null : g.group().id();
        return null;
    }

    private void moveForward(String fid, String gid) {
        Forward f = manager.list().stream().filter(x -> x.id().equals(fid)).findFirst().orElse(null);
        if (f == null || Objects.equals(f.groupId(), gid)) return;
        SessionState pre = states.get(f.id());
        boolean wasRunning = pre != null && (pre.status() == SessionState.Status.RUNNING
                || pre.status() == SessionState.Status.STARTING || pre.status() == SessionState.Status.RECONNECTING);
        manager.update(new Forward(f.id(), f.name(), f.clusterId(), f.namespace(), f.targetKind(), f.targetName(),
                f.portMappings(), f.address(), f.autoStart(), f.autoRestart(), f.useSubprocess(), gid, f.createdAt(), Instant.now()));
        refresh();
        if (wasRunning) bg.submit(() -> manager.start(fid));
    }

    // --- Dialogs ---
    private void openEdit(Forward existing) {
        ForwardEditDialog dlg = new ForwardEditDialog(registry, groupStore, Optional.ofNullable(existing));
        dlg.initOwner(getScene().getWindow());
        dlg.showAndWait().ifPresent(f -> { if (existing == null) manager.create(f); else manager.update(f); refresh(); });
    }

    private void openClone(Forward src) {
        Forward seed = new Forward(null, src.name() + " (copy)", src.clusterId(), src.namespace(),
                src.targetKind(), src.targetName(),
                src.portMappings().stream().map(p -> new PortMapping(p.remotePort(), 0)).toList(),
                src.address(), false, src.autoRestart(), src.useSubprocess(), src.groupId(), Instant.now(), Instant.now());
        ForwardEditDialog dlg = new ForwardEditDialog(registry, groupStore, Optional.of(seed));
        dlg.initOwner(getScene().getWindow());
        dlg.showAndWait().ifPresent(f -> { manager.create(f); refresh(); });
    }

    private void confirmDelete(Forward f) {
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, "Delete \"" + f.name() + "\"?", ButtonType.OK, ButtonType.CANCEL);
        a.initOwner(getScene().getWindow());
        a.showAndWait().ifPresent(bt -> { if (bt == ButtonType.OK) { bg.submit(() -> { manager.delete(f.id()); Platform.runLater(this::refresh); }); } });
    }

    private void showLogs(Forward f) {
        TextArea ta = new TextArea(String.join("\n", manager.state(f.id()).logTail()));
        ta.setEditable(false); ta.setWrapText(false); ta.setPrefSize(820, 460);
        ta.setStyle("-fx-font-family: 'Menlo','Monaco',monospace; -fx-font-size: 11px;");
        ta.textProperty().addListener((o, ov, nv) -> ta.positionCaret(nv.length()));
        var alive = new java.util.concurrent.atomic.AtomicBoolean(true);
        eventBus.onLog((id, line) -> { if (alive.get() && id.equals(f.id())) Platform.runLater(() -> ta.appendText(line + "\n")); });
        eventBus.onState(s -> { if (alive.get() && s.forwardId().equals(f.id()))
            Platform.runLater(() -> ta.appendText("-- status: " + s.status().name()
                    + (s.lastError() != null ? " (" + s.lastError() + ")" : "") + "\n")); });
        Button clear = new Button("Clear"); clear.setOnAction(e -> ta.clear());
        Button copy = new Button("Copy"); copy.setOnAction(e -> {
            var cb = javafx.scene.input.Clipboard.getSystemClipboard();
            var cc = new javafx.scene.input.ClipboardContent(); cc.putString(ta.getText()); cb.setContent(cc);
        });
        Dialog<Void> d = new Dialog<>(); d.setTitle("Logs — " + f.name()); d.setResizable(true);
        d.getDialogPane().setContent(new VBox(new HBox(8, clear, copy), ta));
        d.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        d.initOwner(getScene().getWindow()); d.setOnHidden(e -> alive.set(false)); d.show();
    }

    private void doImport() {
        FileChooser fc = new FileChooser(); fc.setTitle("Import .pfa.yaml");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("PFA Config", "*.yaml", "*.yml"));
        File f = fc.showOpenDialog(getScene().getWindow());
        if (f == null) return;
        try {
            String yaml = Files.readString(f.toPath());
            var result = configService.importYaml(yaml, clusterStore);
            refresh();
            String msg = "Added: " + result.added() + ", Skipped: " + result.skipped();
            if (!result.warnings().isEmpty()) msg += "\n\nWarnings:\n" + String.join("\n", result.warnings());
            new Alert(Alert.AlertType.INFORMATION, msg).showAndWait();
        } catch (Exception ex) { new Alert(Alert.AlertType.ERROR, "Import failed: " + ex.getMessage()).showAndWait(); }
    }

    private void doExport() {
        FileChooser fc = new FileChooser(); fc.setTitle("Export .pfa.yaml");
        fc.setInitialFileName("port-forwards.pfa.yaml");
        File f = fc.showSaveDialog(getScene().getWindow());
        if (f == null) return;
        try {
            String yaml = configService.export(clusterStore);
            Files.writeString(f.toPath(), yaml);
            new Alert(Alert.AlertType.INFORMATION, "Exported to " + f.getName()).showAndWait();
        } catch (Exception ex) { new Alert(Alert.AlertType.ERROR, "Export failed: " + ex.getMessage()).showAndWait(); }
    }

    private String buildTooltip(Forward f) {
        SessionState s = states.get(f.id());
        String cn = registry.list().stream().filter(x -> x.id().equals(f.clusterId())).findFirst().map(ClusterEntry::contextName).orElse("?");
        String portsStr = f.portMappings().stream().map(p -> p.remotePort() + "→" +
                (s != null && !s.actualLocalPorts().isEmpty() ? s.actualLocalPorts().get(Math.min(f.portMappings().indexOf(p), s.actualLocalPorts().size()-1)) : p.localPort())).toList().toString();
        return String.join("\n",
                "Name:       " + f.name(), "Cluster:    " + cn, "Namespace:  " + f.namespace(),
                "Target:     " + f.targetKind().name().toLowerCase() + "/" + f.targetName(),
                "Ports:      " + portsStr, "Address:    " + f.address(),
                "Subprocess: " + f.useSubprocess(), "Auto-start: " + f.autoStart(),
                "Status:     " + (s == null ? "STOPPED" : s.status().name() +
                        (s.lastError() != null ? " (" + s.lastError() + ")" : "")));
    }

    static Button iconButton(String iconLiteral, String tooltip) {
        FontIcon icon = new FontIcon(iconLiteral); icon.setIconSize(16);
        icon.setIconColor(javafx.scene.paint.Color.web("#374151"));
        Button b = new Button(); b.setGraphic(icon); b.setTooltip(new Tooltip(tooltip));
        String idle = "-fx-background-color: transparent; -fx-padding: 4 8; -fx-background-radius: 4;";
        String hover = "-fx-background-color: #e5e7eb; -fx-padding: 4 8; -fx-background-radius: 4;";
        b.setStyle(idle); b.setOnMouseEntered(e -> b.setStyle(hover)); b.setOnMouseExited(e -> b.setStyle(idle));
        return b;
    }
}
