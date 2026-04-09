package com.example.pfa.model;

import java.time.Instant;
import java.util.List;

public record SessionState(
        String forwardId,
        Status status,
        List<Integer> actualLocalPorts,
        Instant startedAt,
        String lastError,
        List<String> logTail,
        long probeLatencyMs,
        int reconnectCount
) {
    public enum Status { STOPPED, STARTING, RUNNING, ERROR, RECONNECTING, TTL_EXPIRED, AUTH_EXPIRED }

    public static SessionState stopped(String id) {
        return new SessionState(id, Status.STOPPED, List.of(), null, null, List.of(), 0, 0);
    }

    /** Compat with single-port code. */
    public int actualLocalPort() {
        return actualLocalPorts.isEmpty() ? 0 : actualLocalPorts.getFirst();
    }
}
