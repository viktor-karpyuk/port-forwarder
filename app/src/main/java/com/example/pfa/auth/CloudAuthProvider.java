package com.example.pfa.auth;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Detects, checks, and re-authenticates cloud provider credentials from
 * kubeconfig exec blocks. One implementation per cloud (AWS, GCP, Azure).
 */
public interface CloudAuthProvider {

    /** E.g. "aws", "gcp", "azure". */
    String providerId();

    /**
     * Try to detect auth metadata from a kubeconfig exec block.
     * Returns empty if this provider doesn't recognize the exec command.
     */
    Optional<CloudAuthInfo> detect(Map<String, Object> execBlock);

    /** Check whether the current session is valid. May run a subprocess (5-10s). */
    AuthStatus checkStatus(CloudAuthInfo info);

    /**
     * Launch re-authentication (may open a browser). Runs asynchronously.
     * Returns true on success, false on failure/timeout.
     */
    CompletableFuture<Boolean> reAuthenticate(CloudAuthInfo info);

    /** Human-readable label, e.g. "AWS SSO: prod-admin (us-east-1)". */
    String displayLabel(CloudAuthInfo info);

    /** Actionable error message when auth is expired. */
    String expiredMessage(CloudAuthInfo info);
}
