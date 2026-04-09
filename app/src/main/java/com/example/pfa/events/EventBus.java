package com.example.pfa.events;

import com.example.pfa.model.SessionState;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Tiny in-process event bus for status + log line broadcasts. */
public class EventBus {

    private final List<Consumer<SessionState>> stateListeners = new CopyOnWriteArrayList<>();
    private final List<BiConsumer<String, String>> logListeners = new CopyOnWriteArrayList<>();

    public void onState(Consumer<SessionState> l) { stateListeners.add(l); }
    public void onLog(BiConsumer<String, String> l) { logListeners.add(l); }

    public void publishState(SessionState s) {
        for (Consumer<SessionState> l : stateListeners) {
            try { l.accept(s); } catch (Exception ignored) {}
        }
    }

    public void publishLog(String forwardId, String line) {
        for (BiConsumer<String, String> l : logListeners) {
            try { l.accept(forwardId, line); } catch (Exception ignored) {}
        }
    }
}
