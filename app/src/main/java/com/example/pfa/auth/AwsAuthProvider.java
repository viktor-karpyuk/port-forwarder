package com.example.pfa.auth;

import com.example.pfa.core.AwsHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

public class AwsAuthProvider implements CloudAuthProvider {

    private static final Logger log = LoggerFactory.getLogger(AwsAuthProvider.class);

    @Override
    public String providerId() { return "aws"; }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<CloudAuthInfo> detect(Map<String, Object> execBlock) {
        if (execBlock == null) return Optional.empty();
        String command = String.valueOf(execBlock.get("command"));
        // Match both "aws" and "aws-iam-authenticator"
        if (!command.contains("aws")) return Optional.empty();

        List<String> args = execBlock.get("args") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : List.of();

        Map<String, String> props = new LinkedHashMap<>();
        props.put("command", command);
        extractFlag(args, "--region").ifPresent(v -> props.put("region", v));
        extractFlag(args, "--cluster-name").ifPresent(v -> props.put("clusterName", v));
        extractFlag(args, "-i").ifPresent(v -> props.put("clusterName", v)); // aws-iam-authenticator uses -i
        extractFlag(args, "--role-arn").ifPresent(v -> props.put("roleArn", v));
        extractFlag(args, "-r").ifPresent(v -> props.put("roleArn", v));
        extractFlag(args, "--profile").ifPresent(v -> props.put("profile", v));

        // Check env vars in exec block
        if (execBlock.get("env") instanceof List<?> envList) {
            for (Object item : envList) {
                if (item instanceof Map<?, ?> m) {
                    String name = String.valueOf(m.get("name"));
                    String value = String.valueOf(m.get("value"));
                    if ("AWS_PROFILE".equals(name)) props.put("profile", value);
                    if ("AWS_DEFAULT_REGION".equals(name) && !props.containsKey("region"))
                        props.put("region", value);
                }
            }
        }

        // Detect if this might be MFA-required (has role-arn but no SSO config)
        if (props.containsKey("roleArn")) props.put("mfaRisk", "true");

        return Optional.of(new CloudAuthInfo("aws", Map.copyOf(props)));
    }

    @Override
    public AuthStatus checkStatus(CloudAuthInfo info) {
        String profile = info.get("profile");
        try {
            boolean ok = AwsHelper.isAuthenticated(profile);
            return ok ? AuthStatus.VALID : AuthStatus.EXPIRED;
        } catch (Exception e) {
            log.warn("AWS auth check failed for {}: {}", profile, e.getMessage());
            return AuthStatus.ERROR;
        }
    }

    @Override
    public CompletableFuture<Boolean> reAuthenticate(CloudAuthInfo info) {
        String profile = info.get("profile");
        return CompletableFuture.supplyAsync(() -> {
            log.info("Starting AWS SSO login for profile: {}", profile);
            AwsHelper.RunResult result = AwsHelper.ssoLogin(profile);
            if (result.ok()) {
                log.info("AWS SSO login succeeded for profile: {}", profile);
                return true;
            } else {
                log.warn("AWS SSO login failed for {}: {}", profile, result.output());
                return false;
            }
        }, Executors.newVirtualThreadPerTaskExecutor());
    }

    @Override
    public String displayLabel(CloudAuthInfo info) {
        String profile = info.getOrDefault("profile", "default");
        String region = info.get("region");
        String role = info.get("roleArn");
        StringBuilder sb = new StringBuilder("AWS");
        if (info.get("command") != null && info.get("command").contains("aws-iam-authenticator"))
            sb.append(" (iam-auth)");
        else
            sb.append(" SSO");
        sb.append(": ").append(profile);
        if (region != null) sb.append(" (").append(region).append(")");
        if (role != null) {
            String shortRole = role.contains("/") ? role.substring(role.lastIndexOf('/') + 1) : role;
            sb.append(" → ").append(shortRole);
        }
        return sb.toString();
    }

    @Override
    public String expiredMessage(CloudAuthInfo info) {
        String profile = info.getOrDefault("profile", "default");
        if ("true".equals(info.get("mfaRisk"))) {
            return "AWS credentials expired for profile '" + profile + "'. "
                    + "This cluster may require MFA — authenticate in your terminal first: "
                    + "aws sts assume-role --profile " + profile;
        }
        return "AWS SSO session expired for profile '" + profile + "'. "
                + "Click 'Re-authenticate' to log in again.";
    }

    private static Optional<String> extractFlag(List<String> args, String flag) {
        for (int i = 0; i < args.size() - 1; i++) {
            if (flag.equals(args.get(i))) return Optional.of(args.get(i + 1));
        }
        return Optional.empty();
    }
}
