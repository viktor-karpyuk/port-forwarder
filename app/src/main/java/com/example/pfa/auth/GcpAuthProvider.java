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

public class GcpAuthProvider implements CloudAuthProvider {

    private static final Logger log = LoggerFactory.getLogger(GcpAuthProvider.class);

    @Override public String providerId() { return "gcp"; }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<CloudAuthInfo> detect(Map<String, Object> execBlock) {
        if (execBlock == null) return Optional.empty();
        String command = String.valueOf(execBlock.get("command"));
        if (!command.contains("gke-gcloud-auth-plugin") && !command.contains("gcloud"))
            return Optional.empty();

        Map<String, String> props = new LinkedHashMap<>();
        props.put("command", command);

        // Try to detect project/zone from exec args or env
        List<String> args = execBlock.get("args") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : List.of();
        extractFlag(args, "--project").ifPresent(v -> props.put("project", v));
        extractFlag(args, "--zone").ifPresent(v -> props.put("zone", v));
        extractFlag(args, "--region").ifPresent(v -> props.put("region", v));

        if (execBlock.get("env") instanceof List<?> envList) {
            for (Object item : envList) {
                if (item instanceof Map<?, ?> m) {
                    if ("CLOUDSDK_CORE_PROJECT".equals(m.get("name")))
                        props.put("project", String.valueOf(m.get("value")));
                    if ("CLOUDSDK_ACTIVE_CONFIG_NAME".equals(m.get("name")))
                        props.put("configName", String.valueOf(m.get("value")));
                }
            }
        }

        return Optional.of(new CloudAuthInfo("gcp", Map.copyOf(props)));
    }

    @Override
    public AuthStatus checkStatus(CloudAuthInfo info) {
        try {
            var r = run(List.of("gcloud", "auth", "print-access-token", "--quiet"), 10);
            return r.exitCode == 0 && !r.output.isBlank() ? AuthStatus.VALID : AuthStatus.EXPIRED;
        } catch (Exception e) {
            log.warn("GCP auth check failed: {}", e.getMessage());
            return AuthStatus.ERROR;
        }
    }

    @Override
    public CompletableFuture<Boolean> reAuthenticate(CloudAuthInfo info) {
        return CompletableFuture.supplyAsync(() -> {
            log.info("Starting gcloud auth login");
            var r = run(List.of("gcloud", "auth", "login"), 120);
            if (r.ok()) { log.info("gcloud auth login succeeded"); return true; }
            log.warn("gcloud auth login failed: {}", r.output);
            return false;
        }, Executors.newVirtualThreadPerTaskExecutor());
    }

    @Override
    public String displayLabel(CloudAuthInfo info) {
        String project = info.getOrDefault("project", "?");
        String config = info.get("configName");
        return "GCP: " + (config != null ? config : project);
    }

    @Override
    public String expiredMessage(CloudAuthInfo info) {
        return "GCP credentials expired. Click 'Re-authenticate' to run gcloud auth login.";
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
