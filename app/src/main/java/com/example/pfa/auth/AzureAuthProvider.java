package com.example.pfa.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

public class AzureAuthProvider implements CloudAuthProvider {

    private static final Logger log = LoggerFactory.getLogger(AzureAuthProvider.class);

    @Override public String providerId() { return "azure"; }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<CloudAuthInfo> detect(Map<String, Object> execBlock) {
        if (execBlock == null) return Optional.empty();
        String command = String.valueOf(execBlock.get("command"));
        List<String> args = execBlock.get("args") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : List.of();
        String allArgs = String.join(" ", args);

        if (!command.contains("kubelogin") && !(command.contains("az") && allArgs.contains("aks")))
            return Optional.empty();

        Map<String, String> props = new LinkedHashMap<>();
        props.put("command", command);
        extractFlag(args, "--subscription").ifPresent(v -> props.put("subscription", v));
        extractFlag(args, "--resource-group").ifPresent(v -> props.put("resourceGroup", v));
        extractFlag(args, "--server-id").ifPresent(v -> props.put("serverId", v));
        extractFlag(args, "--login").ifPresent(v -> props.put("loginMode", v));
        extractFlag(args, "--tenant-id").ifPresent(v -> props.put("tenantId", v));

        if (execBlock.get("env") instanceof List<?> envList) {
            for (Object item : envList) {
                if (item instanceof Map<?, ?> m) {
                    if ("AZURE_SUBSCRIPTION_ID".equals(m.get("name")))
                        props.put("subscription", String.valueOf(m.get("value")));
                }
            }
        }

        return Optional.of(new CloudAuthInfo("azure", Map.copyOf(props)));
    }

    @Override
    public AuthStatus checkStatus(CloudAuthInfo info) {
        try {
            var r = run(List.of("az", "account", "get-access-token", "--query", "expiresOn", "-o", "tsv"), 10);
            return r.ok() && !r.output.isBlank() ? AuthStatus.VALID : AuthStatus.EXPIRED;
        } catch (Exception e) {
            log.warn("Azure auth check failed: {}", e.getMessage());
            return AuthStatus.ERROR;
        }
    }

    @Override
    public CompletableFuture<Boolean> reAuthenticate(CloudAuthInfo info) {
        return CompletableFuture.supplyAsync(() -> {
            log.info("Starting az login");
            var r = run(List.of("az", "login"), 120);
            if (r.ok()) { log.info("az login succeeded"); return true; }
            log.warn("az login failed: {}", r.output);
            return false;
        }, Executors.newVirtualThreadPerTaskExecutor());
    }

    @Override
    public String displayLabel(CloudAuthInfo info) {
        String sub = info.getOrDefault("subscription", "?");
        String mode = info.getOrDefault("loginMode", "interactive");
        return "Azure: " + sub + " (" + mode + ")";
    }

    @Override
    public String expiredMessage(CloudAuthInfo info) {
        return "Azure credentials expired. Click 'Re-authenticate' to run az login.";
    }

    private record RunResult(int exitCode, String output) {
        boolean ok() { return exitCode == 0; }
    }

    private static RunResult run(List<String> cmd, int timeoutSec) {
        try {
            List<String> resolved = new java.util.ArrayList<>(cmd);
            resolved.set(0, com.example.pfa.core.AwsHelper.resolveCommand(cmd.getFirst()));
            ProcessBuilder pb = new ProcessBuilder(resolved);
            pb.redirectErrorStream(true);
            String enriched = com.example.pfa.MacPathFix.getEnrichedPath();
            if (enriched != null) pb.environment().put("PATH", enriched);
            Process p = pb.start();
            String output;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                output = r.lines().collect(Collectors.joining("\n"));
            }
            boolean ok = p.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!ok) { p.destroyForcibly(); return new RunResult(-1, "timeout"); }
            return new RunResult(p.exitValue(), output);
        } catch (Exception e) {
            return new RunResult(-1, e.getMessage());
        }
    }

    private static Optional<String> extractFlag(List<String> args, String flag) {
        for (int i = 0; i < args.size() - 1; i++) {
            if (flag.equals(args.get(i))) return Optional.of(args.get(i + 1));
        }
        return Optional.empty();
    }
}
