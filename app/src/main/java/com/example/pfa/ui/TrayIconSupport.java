package com.example.pfa.ui;

import com.example.pfa.core.ForwardManager;
import com.example.pfa.events.EventBus;
import com.example.pfa.model.Forward;
import com.example.pfa.model.ForwardGroup;
import com.example.pfa.model.SessionState;
import com.example.pfa.store.GroupStore;
import javafx.application.Platform;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.*;
import java.util.List;

public final class TrayIconSupport {

    private static final Logger log = LoggerFactory.getLogger(TrayIconSupport.class);

    private TrayIconSupport() {}

    public static void install(Stage stage, ForwardManager manager, Runnable onQuit) {
        install(stage, manager, onQuit, null, null);
    }

    public static void install(Stage stage, ForwardManager manager, Runnable onQuit,
                               EventBus eventBus, GroupStore groupStore) {
        if (!SystemTray.isSupported()) { log.info("System tray not supported"); return; }
        Platform.setImplicitExit(false);
        try {
            SystemTray tray = SystemTray.getSystemTray();
            BufferedImage img;
            try (InputStream in = TrayIconSupport.class.getResourceAsStream("/icons/tray.png")) {
                img = in != null ? ImageIO.read(in) : fallbackImage();
            }
            PopupMenu menu = buildMenu(stage, manager, onQuit, groupStore);
            TrayIcon icon = new TrayIcon(img, "K8S Port Forward", menu);
            icon.setImageAutoSize(true);
            tray.add(icon);

            if (eventBus != null) {
                // Rebuild menu on state changes (debounced).
                eventBus.onState(s -> {
                    PopupMenu m = buildMenu(stage, manager, onQuit, groupStore);
                    icon.setPopupMenu(m);
                });
            }
        } catch (AWTException | java.io.IOException e) {
            log.warn("tray install failed", e);
        }
    }

    private static PopupMenu buildMenu(Stage stage, ForwardManager manager, Runnable onQuit, GroupStore groupStore) {
        PopupMenu menu = new PopupMenu();

        // Only show currently running forwards, grouped.
        List<Forward> running = new ArrayList<>();
        for (Forward f : manager.list()) {
            SessionState s = manager.state(f.id());
            if (s.status() == SessionState.Status.RUNNING
                    || s.status() == SessionState.Status.STARTING
                    || s.status() == SessionState.Status.RECONNECTING) {
                running.add(f);
            }
        }

        if (running.isEmpty()) {
            menu.add(disabledItem("No active forwards"));
        } else if (groupStore != null) {
            List<ForwardGroup> groups = groupStore.findAll();
            Map<String, List<Forward>> byGroup = new LinkedHashMap<>();
            for (ForwardGroup g : groups) byGroup.put(g.id(), new ArrayList<>());
            List<Forward> ungrouped = new ArrayList<>();
            for (Forward f : running) {
                if (f.groupId() != null && byGroup.containsKey(f.groupId())) byGroup.get(f.groupId()).add(f);
                else ungrouped.add(f);
            }
            for (ForwardGroup g : groups) {
                List<Forward> members = byGroup.get(g.id());
                if (members.isEmpty()) continue;
                menu.add(disabledItem("── " + g.name() + " (" + members.size() + ") ──"));
                for (Forward f : members) menu.add(runningItem(f, manager));
            }
            if (!ungrouped.isEmpty()) {
                if (byGroup.values().stream().anyMatch(l -> !l.isEmpty()))
                    menu.add(disabledItem("── Ungrouped ──"));
                for (Forward f : ungrouped) menu.add(runningItem(f, manager));
            }
        } else {
            for (Forward f : running) menu.add(runningItem(f, manager));
        }

        menu.addSeparator();
        MenuItem stopAll = new MenuItem("Stop all (" + running.size() + ")");
        stopAll.addActionListener(e -> { for (Forward f : manager.list()) manager.stop(f.id()); });
        stopAll.setEnabled(!running.isEmpty());
        menu.add(stopAll);
        menu.addSeparator();
        MenuItem show = new MenuItem("Show window");
        show.addActionListener(e -> Platform.runLater(stage::show));
        MenuItem quit = new MenuItem("Quit");
        quit.addActionListener(e -> onQuit.run());
        menu.add(show);
        menu.add(quit);
        return menu;
    }

    private static MenuItem runningItem(Forward f, ForwardManager manager) {
        SessionState s = manager.state(f.id());
        String ports = s.actualLocalPorts().isEmpty()
                ? String.valueOf(f.localPort())
                : s.actualLocalPorts().stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        MenuItem item = new MenuItem("\uD83D\uDFE2 " + f.name() + "  :" + ports);
        item.addActionListener(e -> manager.stop(f.id()));
        return item;
    }

    private static MenuItem disabledItem(String text) {
        MenuItem item = new MenuItem(text);
        item.setEnabled(false);
        return item;
    }

    private static BufferedImage fallbackImage() {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE); g.fillOval(0, 0, 16, 16); g.dispose();
        return img;
    }
}
