package com.example.pfa.auth;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Fallback for unrecognized exec plugins. Status is always UNKNOWN. */
public class GenericAuthProvider implements CloudAuthProvider {

    @Override public String providerId() { return "generic"; }

    @Override
    public Optional<CloudAuthInfo> detect(Map<String, Object> execBlock) {
        if (execBlock == null) return Optional.empty();
        String command = String.valueOf(execBlock.get("command"));
        return Optional.of(new CloudAuthInfo("generic", Map.of("command", command)));
    }

    @Override public AuthStatus checkStatus(CloudAuthInfo info) { return AuthStatus.UNKNOWN; }
    @Override public CompletableFuture<Boolean> reAuthenticate(CloudAuthInfo info) {
        return CompletableFuture.completedFuture(false);
    }
    @Override public String displayLabel(CloudAuthInfo info) {
        return "Exec: " + info.getOrDefault("command", "?");
    }
    @Override public String expiredMessage(CloudAuthInfo info) {
        return "Authentication may be expired. Re-authenticate manually in your terminal.";
    }
}
