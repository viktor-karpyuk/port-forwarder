package com.example.pfa.auth;

import java.util.Map;

/**
 * Provider-specific auth metadata extracted from a kubeconfig exec block.
 * Properties vary by provider:
 *   AWS:   {profile, region, clusterName, roleArn, command}
 *   GCP:   {project, zone, clusterName}
 *   Azure: {subscription, resourceGroup, clusterName, loginMode}
 */
public record CloudAuthInfo(
        String providerId,
        Map<String, String> properties
) {
    public String get(String key) { return properties.getOrDefault(key, null); }
    public String getOrDefault(String key, String def) { return properties.getOrDefault(key, def); }

    /** Stable session key for deduplication (e.g. "aws:prod-admin" or "gcp:my-project"). */
    public String sessionKey() {
        return providerId + ":" + switch (providerId) {
            case "aws" -> getOrDefault("profile", "default");
            case "gcp" -> getOrDefault("project", "default");
            case "azure" -> getOrDefault("subscription", "default");
            default -> "unknown";
        };
    }
}
