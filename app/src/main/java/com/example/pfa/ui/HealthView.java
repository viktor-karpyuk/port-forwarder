package com.example.pfa.ui;

import com.example.pfa.core.ClusterRegistryService;
import com.example.pfa.core.ForwardManager;
import com.example.pfa.events.EventBus;
import com.example.pfa.model.Forward;
import com.example.pfa.model.SessionState;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.time.Duration;
import java.time.Instant;

public class HealthView extends VBox {

    private final ForwardManager manager;
    private final ClusterRegistryService registry;
    private final ObservableList<Forward> rows = FXCollections.observableArrayList();
    private final TableView<Forward> table = new TableView<>(rows);
    private final java.util.Map<String, SessionState> states = new java.util.HashMap<>();

    public HealthView(ForwardManager manager, ClusterRegistryService registry, EventBus eventBus) {
        this.manager = manager;
        this.registry = registry;
        setSpacing(12);
        setPadding(new Insets(24));

        Label title = new Label("Health Dashboard");
        title.getStyleClass().add("title-2");

        Label summary = new Label();

        TableColumn<Forward, String> nameCol = col("Name", f -> f.name());
        TableColumn<Forward, String> statusCol = new TableColumn<>("Status");
        statusCol.setCellValueFactory(c -> {
            SessionState s = states.get(c.getValue().id());
            return new SimpleStringProperty(s == null ? "STOPPED" : s.status().name());
        });
        statusCol.setCellFactory(col -> new TableCell<>() {
            @Override protected void updateItem(String v, boolean empty) {
                super.updateItem(v, empty);
                if (empty || v == null) { setText(null); setStyle(""); return; }
                String color = switch (v) {
                    case "RUNNING" -> "#16a34a"; case "ERROR" -> "#dc2626";
                    case "STARTING","RECONNECTING" -> "#d97706";
                    case "TTL_EXPIRED" -> "#9333ea"; default -> "#6b7280";
                };
                setText("● " + v);
                setStyle("-fx-text-fill: " + color + "; -fx-font-weight: bold;");
            }
        });

        TableColumn<Forward, String> uptimeCol = col("Uptime", f -> {
            SessionState s = states.get(f.id());
            if (s == null || s.startedAt() == null) return "-";
            Duration d = Duration.between(s.startedAt(), Instant.now());
            return String.format("%dh %dm", d.toHours(), d.toMinutesPart());
        });
        TableColumn<Forward, String> latencyCol = col("Latency", f -> {
            SessionState s = states.get(f.id());
            return (s == null || s.probeLatencyMs() == 0) ? "-" : s.probeLatencyMs() + "ms";
        });
        TableColumn<Forward, String> reconnCol = col("Reconnects", f -> {
            SessionState s = states.get(f.id());
            return s == null ? "0" : String.valueOf(s.reconnectCount());
        });
        TableColumn<Forward, String> errorCol = col("Last Error", f -> {
            SessionState s = states.get(f.id());
            return (s == null || s.lastError() == null) ? "" : s.lastError();
        });

        table.getColumns().addAll(nameCol, statusCol, uptimeCol, latencyCol, reconnCol, errorCol);
        VBox.setVgrow(table, Priority.ALWAYS);

        getChildren().addAll(title, summary, table);

        eventBus.onState(s -> Platform.runLater(() -> {
            states.put(s.forwardId(), s);
            table.refresh();
            updateSummary(summary);
        }));
        refresh();
        updateSummary(summary);
    }

    private void refresh() {
        rows.setAll(manager.list());
        for (Forward f : rows) states.putIfAbsent(f.id(), manager.state(f.id()));
    }

    private void updateSummary(Label summary) {
        long running = 0, error = 0, stopped = 0;
        for (Forward f : rows) {
            SessionState s = states.get(f.id());
            if (s == null || s.status() == SessionState.Status.STOPPED) stopped++;
            else if (s.status() == SessionState.Status.RUNNING) running++;
            else error++;
        }
        summary.setText(running + " running, " + error + " degraded/error, " + stopped + " stopped");
    }

    private TableColumn<Forward, String> col(String name, java.util.function.Function<Forward, String> fn) {
        TableColumn<Forward, String> c = new TableColumn<>(name);
        c.setCellValueFactory(cd -> new SimpleStringProperty(fn.apply(cd.getValue())));
        return c;
    }
}
