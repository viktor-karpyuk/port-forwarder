package com.example.pfa.model;

import java.time.Instant;
import java.util.List;

public record Forward(
        String id,
        String name,
        String clusterId,
        String namespace,
        TargetKind targetKind,
        String targetName,
        List<PortMapping> portMappings,
        String address,
        boolean autoStart,
        boolean autoRestart,
        boolean useSubprocess,
        String groupId,
        Instant createdAt,
        Instant updatedAt
) {
    public enum TargetKind { POD, SERVICE, DEPLOYMENT }

    /** First remote port — convenience for display/compat. */
    public int remotePort() { return portMappings.isEmpty() ? 0 : portMappings.getFirst().remotePort(); }
    /** First local port — convenience. */
    public int localPort() { return portMappings.isEmpty() ? 0 : portMappings.getFirst().localPort(); }
}
