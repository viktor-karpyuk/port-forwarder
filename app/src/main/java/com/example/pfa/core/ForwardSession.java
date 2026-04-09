package com.example.pfa.core;

import com.example.pfa.events.EventBus;
import com.example.pfa.model.Forward;
import com.example.pfa.model.PortMapping;
import com.example.pfa.model.SessionState;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.LocalPortForward;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

public class ForwardSession {

    private static final Logger log = LoggerFactory.getLogger(ForwardSession.class);
    private static final int LOG_TAIL_MAX = 200;

    private final Forward forward;
    private final KubeClientFactory clientFactory;
    private final TargetResolver resolver;
    private final EventBus eventBus;
    private final ScheduledExecutorService scheduler;
    private final int ttlSeconds;
    private final com.example.pfa.auth.CloudAuthService cloudAuthService;

    private final List<LocalPortForward> fwds = new ArrayList<>();
    private volatile SubprocessForwardSession subSession;
    private volatile SessionState.Status status = SessionState.Status.STOPPED;
    private volatile List<Integer> actualLocalPorts = List.of();
    private volatile Instant startedAt;
    private volatile String lastError;
    private volatile long probeLatencyMs;
    private volatile int reconnectCount;
    private final Deque<String> logTail = new ArrayDeque<>();

    private ScheduledFuture<?> healthTask;
    private ScheduledFuture<?> ttlTask;
    private int restartAttempt;

    public ForwardSession(Forward forward, KubeClientFactory clientFactory,
                          TargetResolver resolver, EventBus eventBus,
                          ScheduledExecutorService scheduler, int ttlSeconds,
                          com.example.pfa.auth.CloudAuthService cloudAuthService) {
        this.forward = forward;
        this.clientFactory = clientFactory;
        this.resolver = resolver;
        this.eventBus = eventBus;
        this.scheduler = scheduler;
        this.ttlSeconds = ttlSeconds;
        this.cloudAuthService = cloudAuthService;
    }

    public synchronized void start() {
        if (status == SessionState.Status.RUNNING || status == SessionState.Status.STARTING) return;

        // Pre-start auth check.
        if (cloudAuthService != null) {
            var session = cloudAuthService.sessionForCluster(forward.clusterId());
            if (session.isPresent()) {
                var authStatus = cloudAuthService.checkSession(session.get().id());
                if (authStatus == com.example.pfa.auth.AuthStatus.EXPIRED) {
                    lastError = cloudAuthService.expiredMessageForCluster(forward.clusterId());
                    status = SessionState.Status.AUTH_EXPIRED;
                    appendLog("auth expired: " + lastError);
                    emit();
                    return; // Do NOT enter reconnect loop — pointless until re-auth.
                }
            }
        }

        if (forward.useSubprocess()) {
            startSubprocess();
            return;
        }
        status = SessionState.Status.STARTING;
        emit();
        try {
            startFabric8();
        } catch (Exception e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("Unauthorized") || msg.contains("401") || msg.contains("forbidden")) {
                lastError = cloudAuthService != null
                        ? cloudAuthService.expiredMessageForCluster(forward.clusterId())
                        : "Authentication failed: " + msg;
                status = SessionState.Status.AUTH_EXPIRED;
                appendLog("auth expired: " + lastError);
                emit();
                return;
            }
            appendLog("[fabric8 failed: " + msg + ", falling back to kubectl]");
            log.warn("fabric8 failed for {}, trying kubectl fallback", forward.name(), e);
            startSubprocess();
        }
    }

    private void startFabric8() throws Exception {
        KubernetesClient client = clientFactory.forCluster(forward.clusterId());
        String podName = resolver.resolvePodName(client, forward);
        appendLog("resolved pod " + podName);
        InetAddress addr = InetAddress.getByName(forward.address());
        List<Integer> ports = new ArrayList<>();
        for (PortMapping pm : forward.portMappings()) {
            int local = pm.localPort() == 0 ? 0 : pm.localPort();
            LocalPortForward fwd = client.pods()
                    .inNamespace(forward.namespace())
                    .withName(podName)
                    .portForward(pm.remotePort(), addr, local);
            fwds.add(fwd);
            ports.add(fwd.getLocalPort());
            appendLog("listening on " + forward.address() + ":" + fwd.getLocalPort()
                    + " → " + pm.remotePort());
        }
        actualLocalPorts = List.copyOf(ports);
        startedAt = Instant.now();
        lastError = null;
        restartAttempt = 0;
        status = SessionState.Status.RUNNING;
        emit();
        startHealthChecks();
        startTtlTimer();
    }

    private void startSubprocess() {
        try {
            String kubeconfigPath = null;
            String contextName = null;
            var ce = clientFactory.clusterStore().findById(forward.clusterId());
            if (ce.isPresent()) {
                contextName = ce.get().contextName();
                var src = clientFactory.sourceStore().findAll().stream()
                        .filter(s -> s.id().equals(ce.get().sourceId()))
                        .findFirst();
                if (src.isPresent()) kubeconfigPath = src.get().path();
            }
            subSession = new SubprocessForwardSession(
                    forward, kubeconfigPath, contextName, eventBus, scheduler);
            subSession.start();
        } catch (Exception e) {
            lastError = e.getMessage();
            status = SessionState.Status.ERROR;
            appendLog("subprocess start failed: " + e.getMessage());
            emit();
        }
    }

    public synchronized void stop() {
        cancelHealthChecks();
        cancelTtl();
        if (subSession != null) { subSession.stop(); subSession = null; }
        for (LocalPortForward f : fwds) { try { f.close(); } catch (Exception ignored) {} }
        fwds.clear();
        status = SessionState.Status.STOPPED;
        appendLog("stopped");
        emit();
    }

    private void startHealthChecks() {
        cancelHealthChecks();
        healthTask = scheduler.scheduleAtFixedRate(this::healthCheck, 5, 5, TimeUnit.SECONDS);
    }

    private void cancelHealthChecks() {
        if (healthTask != null) { healthTask.cancel(false); healthTask = null; }
    }

    private void startTtlTimer() {
        cancelTtl();
        if (ttlSeconds > 0) {
            ttlTask = scheduler.schedule(() -> {
                appendLog("TTL expired after " + ttlSeconds + "s — auto-stopping");
                stop();
                status = SessionState.Status.TTL_EXPIRED;
                emit();
            }, ttlSeconds, TimeUnit.SECONDS);
        }
    }

    private void cancelTtl() {
        if (ttlTask != null) { ttlTask.cancel(false); ttlTask = null; }
    }

    private void healthCheck() {
        for (int port : actualLocalPorts) {
            long t0 = System.nanoTime();
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(forward.address(), port), 1000);
                probeLatencyMs = (System.nanoTime() - t0) / 1_000_000;
            } catch (Exception e) {
                log.info("health probe failed for {}:{}: {}", forward.name(), port, e.getMessage());
                handleFailure(e.getMessage());
                return;
            }
        }
    }

    private synchronized void handleFailure(String err) {
        if (status != SessionState.Status.RUNNING) return;
        lastError = err;
        status = SessionState.Status.ERROR;
        cancelHealthChecks();
        cancelTtl();
        for (LocalPortForward f : fwds) { try { f.close(); } catch (Exception ignored) {} }
        fwds.clear();
        appendLog("error: " + err);
        emit();
        scheduleRestartIfEnabled();
    }

    private void scheduleRestartIfEnabled() {
        if (!forward.autoRestart()) return;
        restartAttempt++;
        reconnectCount++;
        long delay = Math.min(30, (long) Math.pow(2, Math.min(restartAttempt, 5)));
        appendLog("reconnecting in " + delay + "s (attempt " + restartAttempt + ")");
        status = SessionState.Status.RECONNECTING;
        emit();
        scheduler.schedule(this::start, delay, TimeUnit.SECONDS);
    }

    public Forward forward() { return forward; }

    public synchronized SessionState snapshot() {
        if (subSession != null) return subSession.snapshot();
        return new SessionState(forward.id(), status, actualLocalPorts, startedAt, lastError,
                new ArrayList<>(logTail), probeLatencyMs, reconnectCount);
    }

    private synchronized void appendLog(String line) {
        String stamped = Instant.now() + " " + line;
        if (logTail.size() >= LOG_TAIL_MAX) logTail.removeFirst();
        logTail.addLast(stamped);
        eventBus.publishLog(forward.id(), stamped);
    }

    private void emit() { eventBus.publishState(snapshot()); }
}
