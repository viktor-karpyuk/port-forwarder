package com.example.pfa.auth;

import com.example.pfa.events.EventBus;
import com.example.pfa.model.ClusterEntry;
import com.example.pfa.store.AuthSessionStore;
import com.example.pfa.store.ClusterStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * Orchestrator: detects auth providers from kubeconfig exec blocks, manages
 * auth sessions, deduplicates concurrent re-auth attempts, runs periodic
 * status checks, and publishes auth events.
 */
public class CloudAuthService implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(CloudAuthService.class);

    private final List<CloudAuthProvider> providers;
    private final AuthSessionStore sessionStore;
    private final ClusterStore clusterStore;
    private final EventBus eventBus;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "auth-checker");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

    /** Active re-auth futures, keyed by session ID for deduplication. */
    private final Map<String, CompletableFuture<Boolean>> activeReAuths = new ConcurrentHashMap<>();

    private final List<Consumer<AuthSession>> listeners = new CopyOnWriteArrayList<>();

    public CloudAuthService(List<CloudAuthProvider> providers,
                            AuthSessionStore sessionStore,
                            ClusterStore clusterStore,
                            EventBus eventBus) {
        this.providers = List.copyOf(providers);
        this.sessionStore = sessionStore;
        this.clusterStore = clusterStore;
        this.eventBus = eventBus;
    }

    public void addListener(Consumer<AuthSession> l) { listeners.add(l); }

    /** Start periodic auth checks every 5 minutes. */
    public void startPeriodicChecks() {
        scheduler.scheduleAtFixedRate(this::checkAllSessions, 30, 300, TimeUnit.SECONDS);
    }

    /**
     * Detect auth info for a cluster from a kubeconfig exec block.
     * Creates/updates the auth session and links it to the cluster.
     */
    @SuppressWarnings("unchecked")
    public void detectAndLink(String clusterId, Map<String, Object> execBlock) {
        if (execBlock == null) return;
        for (CloudAuthProvider p : providers) {
            Optional<CloudAuthInfo> info = p.detect(execBlock);
            if (info.isPresent()) {
                CloudAuthInfo ai = info.get();
                String sessionId = ai.sessionKey();
                AuthSession session = sessionStore.findById(sessionId).orElse(null);
                if (session == null) {
                    session = new AuthSession(sessionId, p.providerId(),
                            ai.getOrDefault("profile", "default"),
                            AuthStatus.UNKNOWN, null, null,
                            p.displayLabel(ai), toJson(ai.properties()));
                    sessionStore.upsert(session);
                }
                clusterStore.setAuthSession(clusterId, sessionId);
                log.debug("linked cluster {} to auth session {}", clusterId, sessionId);
                return;
            }
        }
    }

    /** Check status of a specific session. */
    public AuthStatus checkSession(String sessionId) {
        AuthSession session = sessionStore.findById(sessionId).orElse(null);
        if (session == null) return AuthStatus.UNKNOWN;

        CloudAuthProvider provider = findProvider(session.provider());
        CloudAuthInfo info = fromSession(session);
        AuthStatus status = provider.checkStatus(info);
        sessionStore.updateStatus(sessionId, status);

        AuthSession updated = sessionStore.findById(sessionId).orElse(session);
        notifyListeners(updated);
        return status;
    }

    /** Check all known sessions. */
    public void checkAllSessions() {
        for (AuthSession s : sessionStore.findAll()) {
            pool.submit(() -> {
                try { checkSession(s.id()); }
                catch (Exception e) { log.warn("auth check failed for {}: {}", s.id(), e.getMessage()); }
            });
        }
    }

    /**
     * Re-authenticate a session. Deduplicated: concurrent calls for the
     * same session share a single future.
     */
    public CompletableFuture<Boolean> reAuthenticate(String sessionId) {
        return activeReAuths.computeIfAbsent(sessionId, id -> {
            AuthSession session = sessionStore.findById(id).orElse(null);
            if (session == null) return CompletableFuture.completedFuture(false);
            CloudAuthProvider provider = findProvider(session.provider());
            CloudAuthInfo info = fromSession(session);
            sessionStore.updateStatus(id, AuthStatus.CHECKING);
            notifyListeners(sessionStore.findById(id).orElse(session));

            return provider.reAuthenticate(info).whenComplete((ok, ex) -> {
                activeReAuths.remove(id);
                AuthStatus newStatus = (ok != null && ok) ? AuthStatus.VALID : AuthStatus.EXPIRED;
                sessionStore.updateStatus(id, newStatus);
                AuthSession updated = sessionStore.findById(id).orElse(session);
                notifyListeners(updated);
                log.info("re-auth for {} completed: {}", id, newStatus);
            });
        });
    }

    /** Get the auth session linked to a cluster, if any. */
    public Optional<AuthSession> sessionForCluster(String clusterId) {
        return clusterStore.findById(clusterId)
                .flatMap(c -> c.authSessionId() == null ? Optional.empty()
                        : sessionStore.findById(c.authSessionId()));
    }

    /** Get all cluster IDs linked to a given auth session. */
    public List<String> clusterIdsForSession(String sessionId) {
        return clusterStore.findAll().stream()
                .filter(c -> sessionId.equals(c.authSessionId()))
                .map(ClusterEntry::id)
                .toList();
    }

    public Optional<AuthSession> findSession(String sessionId) {
        return sessionStore.findById(sessionId);
    }

    public List<AuthSession> allSessions() { return sessionStore.findAll(); }

    /** Get the provider that can generate actionable messages. */
    public CloudAuthProvider findProvider(String providerId) {
        return providers.stream()
                .filter(p -> p.providerId().equals(providerId))
                .findFirst()
                .orElse(new GenericAuthProvider());
    }

    /** Get the expired message for a cluster. */
    public String expiredMessageForCluster(String clusterId) {
        return sessionForCluster(clusterId).map(s -> {
            CloudAuthProvider p = findProvider(s.provider());
            return p.expiredMessage(fromSession(s));
        }).orElse("Authentication may be expired.");
    }

    private CloudAuthInfo fromSession(AuthSession s) {
        Map<String, String> props = fromJson(s.properties());
        return new CloudAuthInfo(s.provider(), props);
    }

    private void notifyListeners(AuthSession s) {
        for (Consumer<AuthSession> l : listeners) {
            try { l.accept(s); } catch (Exception e) { log.warn("auth listener error", e); }
        }
    }

    private static String toJson(Map<String, String> m) {
        if (m == null || m.isEmpty()) return "{}";
        StringBuilder sb = new StringBuilder("{");
        int i = 0;
        for (var e : m.entrySet()) {
            if (i++ > 0) sb.append(",");
            sb.append("\"").append(e.getKey()).append("\":\"").append(e.getValue().replace("\"", "\\\"")).append("\"");
        }
        return sb.append("}").toString();
    }

    private static Map<String, String> fromJson(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        if (json == null || json.length() < 3) return out;
        json = json.substring(1, json.length() - 1); // strip { }
        for (String pair : json.split(",")) {
            String[] kv = pair.split(":", 2);
            if (kv.length == 2) {
                out.put(kv[0].replace("\"", "").trim(), kv[1].replace("\"", "").trim());
            }
        }
        return out;
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
