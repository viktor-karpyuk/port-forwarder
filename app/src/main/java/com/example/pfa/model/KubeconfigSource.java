package com.example.pfa.model;

import java.time.Instant;

public record KubeconfigSource(
        String id,
        String path,
        Origin origin,
        Instant addedAt,
        Instant lastScanAt,
        String error
) {
    public enum Origin {
        ENV, DEFAULT, LENS_DIR, USER_ADDED, IMPORTED
    }
}
