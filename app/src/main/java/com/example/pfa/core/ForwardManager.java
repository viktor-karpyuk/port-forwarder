package com.example.pfa.core;

import com.example.pfa.events.EventBus;
import com.example.pfa.model.EnvTier;
import com.example.pfa.model.Forward;
import com.example.pfa.model.Profile;
import com.example.pfa.model.SessionState;
import com.example.pfa.store.ForwardStore;
import com.example.pfa.store.ProfileStore;
import com.example.pfa.store.SettingsStore;

import com.example.pfa.auth.CloudAuthService;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

public class ForwardManager implements AutoCloseable {

    private final ForwardStore store;
    private final KubeClientFactory clientFactory;
    private final TargetResolver resolver;
    private final EventBus eventBus;
    private final SettingsStore settings;
    private final ProfileStore profileStore;
    private volatile CloudAuthService cloudAuthService;
    private final ScheduledExecutorService scheduler =
            Executors.newScheduledThreadPool(4, r -> {
                Thread t = new Thread(r, "forward-scheduler");
                t.setDaemon(true);
                return t;
            });
    private final Map<String, ForwardSession> sessions = new ConcurrentHashMap<>();

    public ForwardManager(ForwardStore store, KubeClientFactory clientFactory,
                          TargetResolver resolver, EventBus eventBus,
                          SettingsStore settings, ProfileStore profileStore) {
        this.store = store;
        this.clientFactory = clientFactory;
        this.resolver = resolver;
        this.eventBus = eventBus;
        this.settings = settings;
        this.profileStore = profileStore;
    }

    public List<Forward> list() { return store.findAll(); }

    public Forward create(Forward f) {
        Forward saved = store.create(f);
        sessionFor(saved);
        return saved;
    }

    public Forward update(Forward f) {
        ForwardSession existing = sessions.get(f.id());
        if (existing != null) existing.stop();
        sessions.remove(f.id());
        return store.update(f);
    }

    public void delete(String id) {
        ForwardSession s = sessions.remove(id);
        if (s != null) s.stop();
        store.delete(id);
    }

    public void start(String id) {
        Forward f = store.findById(id).orElseThrow();
        sessionFor(f).start();
    }

    public void stop(String id) {
        ForwardSession s = sessions.get(id);
        if (s != null) s.stop();
    }

    public SessionState state(String id) {
        ForwardSession s = sessions.get(id);
        return s == null ? SessionState.stopped(id) : s.snapshot();
    }

    public void startGroup(String groupId) {
        for (Forward f : store.findAll()) {
            if (Objects.equals(f.groupId(), groupId)) start(f.id());
        }
    }

    public void stopGroup(String groupId) {
        for (Forward f : store.findAll()) {
            if (Objects.equals(f.groupId(), groupId)) stop(f.id());
        }
    }

    public void setCloudAuthService(CloudAuthService cas) { this.cloudAuthService = cas; }

    /**
     * After a successful re-auth for a session, restart all forwards whose
     * cluster is linked to that session and that are in AUTH_EXPIRED state.
     */
    public void recoverAfterReAuth(String authSessionId) {
        if (cloudAuthService == null) return;
        List<String> clusterIds = cloudAuthService.clusterIdsForSession(authSessionId);
        Set<String> affected = new HashSet<>(clusterIds);
        for (Forward f : store.findAll()) {
            if (!affected.contains(f.clusterId())) continue;
            ForwardSession s = sessions.get(f.id());
            if (s != null) {
                var snap = s.snapshot();
                if (snap.status() == SessionState.Status.AUTH_EXPIRED
                        || snap.status() == SessionState.Status.ERROR) {
                    clientFactory.invalidate(f.clusterId());
                    sessions.remove(f.id());
                    start(f.id());
                }
            }
        }
    }

    public void startAutoStart() {
        for (Forward f : store.findAll()) { if (f.autoStart()) start(f.id()); }
    }

    /** Stop all forwards NOT in the profile, start all forwards that ARE. */
    public void switchProfile(String profileId) {
        Set<String> target = new HashSet<>(profileStore.getForwardIds(profileId));
        for (Forward f : store.findAll()) {
            if (target.contains(f.id())) {
                SessionState s = state(f.id());
                if (s.status() != SessionState.Status.RUNNING) start(f.id());
            } else {
                stop(f.id());
            }
        }
    }

    /** Save the currently running set as a profile. */
    public Profile saveCurrentAsProfile(String name) {
        Profile p = profileStore.create(name);
        List<String> running = new ArrayList<>();
        for (Forward f : store.findAll()) {
            SessionState s = state(f.id());
            if (s.status() == SessionState.Status.RUNNING) running.add(f.id());
        }
        profileStore.setForwards(p.id(), running);
        return profileStore.findById(p.id()).orElse(p);
    }

    private int ttlForForward(Forward f) {
        var cluster = clientFactory.clusterStore().findById(f.clusterId());
        if (cluster.isEmpty()) return 0;
        EnvTier tier = cluster.get().envTier();
        int custom = settings.getTtl(tier.name());
        return custom > 0 ? custom : tier.defaultTtlSeconds();
    }

    private ForwardSession sessionFor(Forward f) {
        return sessions.computeIfAbsent(f.id(),
                id -> new ForwardSession(f, clientFactory, resolver, eventBus, scheduler, ttlForForward(f), cloudAuthService));
    }

    @Override
    public void close() {
        sessions.values().forEach(ForwardSession::stop);
        scheduler.shutdownNow();
    }
}
