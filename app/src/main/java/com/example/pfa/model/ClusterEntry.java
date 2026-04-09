package com.example.pfa.model;

import java.time.Instant;

public record ClusterEntry(
        String id,
        String sourceId,
        String contextName,
        String clusterName,
        String server,
        String user,
        String namespace,
        boolean enabled,
        boolean reachable,
        Instant lastCheckAt,
        String lastError,
        EnvTier envTier,
        String authSessionId   // nullable — links to cloud_auth_sessions.id
) {}
