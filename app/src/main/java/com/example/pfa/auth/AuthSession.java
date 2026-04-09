package com.example.pfa.auth;

import java.time.Instant;

public record AuthSession(
        String id,            // e.g. "aws:prod-admin"
        String provider,      // "aws", "gcp", "azure", "generic"
        String profileKey,    // AWS profile, gcloud config, az subscription
        AuthStatus status,
        Instant lastCheckAt,
        Instant expiresAt,    // nullable
        String displayLabel,
        String properties     // JSON blob
) {}
