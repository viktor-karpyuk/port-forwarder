package com.example.pfa.core;

import com.example.pfa.events.EventBus;
import com.example.pfa.model.Forward;
import com.example.pfa.model.PortMapping;
import com.example.pfa.model.SessionState;
import com.example.pfa.store.SettingsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs port-forward via a {@code kubectl} subprocess. Used as a fallback
 * when fabric8 SPDY fails, or when the user forces subprocess mode.
 */
public class SubprocessForwardSession {

    private static final Logger log = LoggerFactory.getLogger(SubprocessForwardSession.class);
    private static final int LOG_TAIL_MAX = 200;
    private static final Pattern FORWARDING = Pattern.compile("Forwarding from .+:(\\d+) -> \\d+");

    private final Forward forward;
    private final String kubeconfigPath;
    private final String contextName;
    private final EventBus eventBus;
    private final ScheduledExecutorService scheduler;

    private volatile Process process;
    private volatile SessionState.Status status = SessionState.Status.STOPPED;
    private volatile List<Integer> actualLocalPorts = List.of();
    private volatile Instant startedAt;
    private volatile String lastError;
    private volatile long probeLatencyMs;
    private volatile int reconnectCount;
    private final Deque<String> logTail = new ArrayDeque<>();
    private ScheduledFuture<?> healthTask;
    private int restartAttempt;

    public SubprocessForwardSession(Forward forward, String kubeconfigPath, String contextName,
                                    EventBus eventBus, ScheduledExecutorService scheduler) {
        this.forward = forward;
        this.kubeconfigPath = kubeconfigPath;
        this.contextName = contextName;
        this.eventBus = eventBus;
        this.scheduler = scheduler;
    }

    public synchronized void start() {
        if (status == SessionState.Status.RUNNING || status == SessionState.Status.STARTING) return;
        status = SessionState.Status.STARTING;
        emit();
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add("kubectl");
            cmd.add("port-forward");
            cmd.add("--address"); cmd.add(forward.address());
            cmd.add("-n"); cmd.add(forward.namespace());
            if (kubeconfigPath != null) { cmd.add("--kubeconfig"); cmd.add(kubeconfigPath); }
            if (contextName != null) { cmd.add("--context"); cmd.add(contextName); }
            String target = forward.targetKind().name().toLowerCase() + "/" + forward.targetName();
            cmd.add(target);
            for (PortMapping pm : forward.portMappings()) {
                cmd.add((pm.localPort() == 0 ? "0" : String.valueOf(pm.localPort())) + ":" + pm.remotePort());
            }
            // Resolve kubectl to full path for macOS GUI launches.
            cmd.set(0, AwsHelper.resolveCommand(cmd.getFirst()));
            appendLog("exec: " + String.join(" ", cmd));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            String enriched = com.example.pfa.MacPathFix.getEnrichedPath();
            if (enriched != null) pb.environment().put("PATH", enriched);
            process = pb.start();

            Thread.ofVirtual().start(() -> captureOutput(process));
        } catch (Exception e) {
            lastError = e.getMessage();
            status = SessionState.Status.ERROR;
            appendLog("start failed: " + e.getMessage());
            emit();
            scheduleRestartIfEnabled();
        }
    }

    private void captureOutput(Process p) {
        List<Integer> ports = new ArrayList<>();
        int expected = forward.portMappings().size();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) {
                appendLog(line);
                Matcher m = FORWARDING.matcher(line);
                if (m.find()) {
                    ports.add(Integer.parseInt(m.group(1)));
                    if (ports.size() >= expected) {
                        synchronized (this) {
                            actualLocalPorts = List.copyOf(ports);
                            startedAt = Instant.now();
                            lastError = null;
                            restartAttempt = 0;
                            status = SessionState.Status.RUNNING;
                        }
                        emit();
                        startHealthChecks();
                    }
                }
            }
        } catch (Exception e) {
            if (status == SessionState.Status.RUNNING) handleFailure("process ended: " + e.getMessage());
        }
        if (status == SessionState.Status.RUNNING) handleFailure("kubectl process exited");
    }

    public synchronized void stop() {
        cancelHealthChecks();
        if (process != null) {
            process.destroy();
            try { if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly(); }
            catch (InterruptedException ignored) {}
            process = null;
        }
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

    private void healthCheck() {
        for (int port : actualLocalPorts) {
            long t0 = System.nanoTime();
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(forward.address(), port), 1000);
                probeLatencyMs = (System.nanoTime() - t0) / 1_000_000;
            } catch (Exception e) {
                handleFailure("health probe failed port " + port + ": " + e.getMessage());
                return;
            }
        }
    }

    private synchronized void handleFailure(String err) {
        if (status != SessionState.Status.RUNNING) return;
        lastError = err;
        status = SessionState.Status.ERROR;
        cancelHealthChecks();
        if (process != null) { process.destroy(); process = null; }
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
