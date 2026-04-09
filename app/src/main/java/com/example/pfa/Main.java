package com.example.pfa;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import com.example.pfa.core.*;
import com.example.pfa.events.EventBus;
import com.example.pfa.store.*;
import com.example.pfa.ui.MainView;
import com.example.pfa.ui.TrayIconSupport;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.kordamp.ikonli.javafx.FontIcon;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public class Main extends Application {

    static {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        String home = System.getProperty("user.home");
        String dir;
        if (os.contains("mac")) dir = home + "/Library/Logs/PortForwardApp";
        else if (os.contains("win")) {
            String local = System.getenv("LOCALAPPDATA");
            dir = (local != null ? local : home) + "/PortForwardApp/logs";
        } else {
            String xdg = System.getenv("XDG_STATE_HOME");
            dir = (xdg != null ? xdg : home + "/.local/state") + "/port-forward-app";
        }
        System.setProperty("LOG_DIR", dir);
    }

    private static final Logger log = LoggerFactory.getLogger(Main.class);

    private Database db;
    private KubeconfigDiscoveryService discovery;
    private KubeClientFactory clientFactory;
    private ClusterRegistryService registry;
    private ForwardManager forwardManager;

    @Override
    public void start(Stage stage) throws Exception {
        System.setProperty("java.awt.headless", "false");
        List<String> args = getParameters().getRaw();
        boolean noAutoStart = args.contains("--no-autostart");

        db = new Database();
        SourceStore sourceStore = new SourceStore(db);
        ClusterStore clusterStore = new ClusterStore(db);
        ForwardStore forwardStore = new ForwardStore(db);
        GroupStore groupStore = new GroupStore(db);
        ProfileStore profileStore = new ProfileStore(db);
        SettingsStore settingsStore = new SettingsStore(db);
        EventBus eventBus = new EventBus();

        // Apply theme.
        applyTheme(settingsStore.getTheme());

        discovery = new KubeconfigDiscoveryService(sourceStore);
        clientFactory = new KubeClientFactory(clusterStore, sourceStore);
        registry = new ClusterRegistryService(sourceStore, clusterStore, clientFactory, discovery);
        TargetResolver resolver = new TargetResolver();
        forwardManager = new ForwardManager(forwardStore, clientFactory, resolver, eventBus, settingsStore, profileStore);
        PfaConfigService configService = new PfaConfigService(forwardStore, groupStore, profileStore);

        // Cloud auth.
        com.example.pfa.auth.CloudAuthService cloudAuthService = new com.example.pfa.auth.CloudAuthService(
                List.of(new com.example.pfa.auth.AwsAuthProvider(),
                        new com.example.pfa.auth.GcpAuthProvider(),
                        new com.example.pfa.auth.AzureAuthProvider(),
                        new com.example.pfa.auth.GenericAuthProvider()),
                new com.example.pfa.store.AuthSessionStore(db), clusterStore, eventBus);
        registry.setCloudAuthService(cloudAuthService);
        forwardManager.setCloudAuthService(cloudAuthService);

        discovery.scan();
        cloudAuthService.startPeriodicChecks();

        MainView root = new MainView(discovery, registry, forwardManager, eventBus,
                groupStore, profileStore, settingsStore, configService, clusterStore, cloudAuthService);
        Scene scene = new Scene(root, 1100, 700);
        installShortcuts(scene, root);
        stage.setTitle("K8S Port Forward");
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> { e.consume(); requestQuit(stage); });
        stage.show();

        TrayIconSupport.install(stage, forwardManager,
                () -> Platform.runLater(() -> requestQuit(stage)), eventBus, groupStore);

        if (!noAutoStart) forwardManager.startAutoStart();
        else log.info("--no-autostart: skipping auto-start");
    }

    public static void applyTheme(String theme) {
        if ("dark".equals(theme)) Application.setUserAgentStylesheet(new PrimerDark().getUserAgentStylesheet());
        else Application.setUserAgentStylesheet(new PrimerLight().getUserAgentStylesheet());
    }

    private void installShortcuts(Scene scene, MainView root) {
        scene.addEventFilter(KeyEvent.KEY_PRESSED, ev -> {
            if (new KeyCodeCombination(KeyCode.N, KeyCombination.SHORTCUT_DOWN).match(ev)) {
                root.triggerNewForward(); ev.consume();
            } else if (new KeyCodeCombination(KeyCode.F, KeyCombination.SHORTCUT_DOWN).match(ev)) {
                root.focusSearch(); ev.consume();
            } else if (new KeyCodeCombination(KeyCode.COMMA, KeyCombination.SHORTCUT_DOWN).match(ev)) {
                root.showSettings(); ev.consume();
            }
        });
    }

    private void requestQuit(Stage stage) {
        if (!stage.isShowing()) stage.show();
        stage.toFront();
        Dialog<String> d = new Dialog<>();
        d.initOwner(stage);
        d.initModality(Modality.APPLICATION_MODAL);
        d.setTitle("K8S Port Forward");

        FontIcon icon = new FontIcon("fth-power");
        icon.setIconSize(36); icon.setIconColor(Color.web("#dc2626"));
        Label title = new Label("Quit K8S Port Forward?");
        title.setStyle("-fx-font-size: 16px; -fx-font-weight: bold;");
        Label sub = new Label("All running port-forwards will be stopped.\n"
                + "Use \"Hide to tray\" to keep them running in the background.");
        sub.setStyle("-fx-text-fill: #6b7280;"); sub.setWrapText(true);
        VBox texts = new VBox(4, title, sub);
        HBox header = new HBox(16, icon, texts);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(20, 24, 16, 24));
        header.setPrefWidth(440);
        d.getDialogPane().setContent(header);

        ButtonType quit = new ButtonType("Quit", ButtonBar.ButtonData.OK_DONE);
        ButtonType hide = new ButtonType("Hide to tray", ButtonBar.ButtonData.OTHER);
        ButtonType cancel = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
        d.getDialogPane().getButtonTypes().setAll(cancel, hide, quit);
        ((Button) d.getDialogPane().lookupButton(quit))
                .setStyle("-fx-background-color: #dc2626; -fx-text-fill: white; -fx-font-weight: bold;");
        ((Button) d.getDialogPane().lookupButton(hide)).setDefaultButton(true);

        d.setResultConverter(bt -> bt == null ? null : bt.getText());
        d.showAndWait().ifPresent(r -> {
            if ("Quit".equals(r)) Platform.exit();
            else if ("Hide to tray".equals(r)) stage.hide();
        });
    }

    @Override
    public void stop() throws Exception {
        log.info("shutting down");
        if (forwardManager != null) forwardManager.close();
        if (registry != null) registry.close();
        if (clientFactory != null) clientFactory.close();
        if (discovery != null) discovery.close();
        if (db != null) db.close();
        System.exit(0);
    }

    public static void main(String[] args) { launch(args); }
}
