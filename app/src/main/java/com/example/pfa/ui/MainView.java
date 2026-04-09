package com.example.pfa.ui;

import com.example.pfa.auth.CloudAuthService;
import com.example.pfa.core.*;
import com.example.pfa.events.EventBus;
import com.example.pfa.store.*;
import javafx.scene.Node;
import javafx.scene.control.ListView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;

import java.util.LinkedHashMap;
import java.util.Map;

public class MainView extends BorderPane {

    private final Map<String, Node> views = new LinkedHashMap<>();
    private final StackPane content = new StackPane();
    private final ForwardsView forwardsView;
    private final ListView<String> sidebar = new ListView<>();

    public MainView(KubeconfigDiscoveryService discovery,
                    ClusterRegistryService registry,
                    ForwardManager manager,
                    EventBus eventBus,
                    GroupStore groupStore,
                    ProfileStore profileStore,
                    SettingsStore settingsStore,
                    PfaConfigService configService,
                    ClusterStore clusterStore,
                    CloudAuthService cloudAuthService) {
        forwardsView = new ForwardsView(manager, registry, eventBus, groupStore, profileStore, configService, clusterStore);
        forwardsView.setCloudAuthService(cloudAuthService);
        views.put("Clusters", new ClustersView(registry, cloudAuthService));
        views.put("Forwards", forwardsView);
        views.put("Health", new HealthView(manager, registry, eventBus));
        views.put("Ports", new PortsView(manager));
        views.put("Settings", new SettingsView(discovery, settingsStore));

        sidebar.getItems().addAll(views.keySet());
        sidebar.setPrefWidth(170);
        sidebar.getSelectionModel().selectedItemProperty().addListener((o, ov, nv) -> {
            if (nv != null) content.getChildren().setAll(views.get(nv));
        });
        sidebar.getSelectionModel().select("Forwards");

        setLeft(sidebar);
        setCenter(content);
    }

    public void triggerNewForward() {
        sidebar.getSelectionModel().select("Forwards");
        forwardsView.openNewForward();
    }

    public void focusSearch() {
        sidebar.getSelectionModel().select("Forwards");
        forwardsView.focusSearch();
    }

    public void showSettings() {
        sidebar.getSelectionModel().select("Settings");
    }
}
