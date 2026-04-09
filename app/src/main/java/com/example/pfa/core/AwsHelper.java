package com.example.pfa.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Helpers for AWS EKS authentication: SSO login, token refresh, cluster
 * discovery, and kubeconfig generation.
 */
public class AwsHelper {

    private static final Logger log = LoggerFactory.getLogger(AwsHelper.class);

    public record AwsClusterInfo(String profile, String region, String clusterName) {}

    /**
     * Parse kubeconfig exec args to detect if this is an EKS cluster and
     * extract the AWS profile + region.
     * Typical kubeconfig exec block:
     * <pre>
     * exec:
     *   command: aws
     *   args: [--region, us-east-1, eks, get-token, --cluster-name, my-cluster, --output, json]
     *   env:
     *     - name: AWS_PROFILE
     *       value: my-profile
     * </pre>
     */
    @SuppressWarnings("unchecked")
    public static Optional<AwsClusterInfo> parseExecConfig(Map<String, Object> execBlock) {
        if (execBlock == null) return Optional.empty();
        String command = String.valueOf(execBlock.get("command"));
        if (!command.contains("aws")) return Optional.empty();

        List<String> args = execBlock.get("args") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : List.of();

        String region = extractFlag(args, "--region");
        String cluster = extractFlag(args, "--cluster-name");
        String profile = null;

        // Check env vars in exec block.
        if (execBlock.get("env") instanceof List<?> envList) {
            for (Object item : envList) {
                if (item instanceof Map<?, ?> m) {
                    if ("AWS_PROFILE".equals(m.get("name"))) profile = String.valueOf(m.get("value"));
                }
            }
        }
        // Also check --profile in args.
        if (profile == null) profile = extractFlag(args, "--profile");

        if (region == null && cluster == null) return Optional.empty();
        return Optional.of(new AwsClusterInfo(profile, region, cluster));
    }

    /**
     * Detect AWS info from a full kubeconfig YAML (parsed as a Map) for a
     * specific context name.
     */
    @SuppressWarnings("unchecked")
    public static Optional<AwsClusterInfo> detectFromKubeconfig(Object root, String contextName) {
        if (!(root instanceof Map<?, ?> m)) return Optional.empty();
        List<Map<String, Object>> contexts = (List<Map<String, Object>>) m.get("contexts");
        List<Map<String, Object>> users = (List<Map<String, Object>>) m.get("users");
        if (contexts == null || users == null) return Optional.empty();

        String userName = null;
        for (Map<String, Object> ctx : contexts) {
            if (contextName.equals(String.valueOf(ctx.get("name")))) {
                Map<String, Object> body = (Map<String, Object>) ctx.get("context");
                if (body != null) userName = String.valueOf(body.get("user"));
            }
        }
        if (userName == null) return Optional.empty();

        for (Map<String, Object> u : users) {
            if (userName.equals(String.valueOf(u.get("name")))) {
                Map<String, Object> userBody = (Map<String, Object>) u.get("user");
                if (userBody != null && userBody.get("exec") instanceof Map<?, ?> exec) {
                    return parseExecConfig((Map<String, Object>) exec);
                }
            }
        }
        return Optional.empty();
    }

    /** Run {@code aws sso login} for the given profile. Returns exit code. */
    public static RunResult ssoLogin(String profile) {
        List<String> cmd = new ArrayList<>(List.of("aws", "sso", "login"));
        if (profile != null && !profile.isBlank()) { cmd.add("--profile"); cmd.add(profile); }
        return run(cmd, 120);
    }

    /** Run {@code aws sts get-caller-identity} to check if credentials are valid. */
    public static boolean isAuthenticated(String profile) {
        List<String> cmd = new ArrayList<>(List.of("aws", "sts", "get-caller-identity"));
        if (profile != null && !profile.isBlank()) { cmd.add("--profile"); cmd.add(profile); }
        RunResult r = run(cmd, 10);
        return r.exitCode == 0;
    }

    /** List EKS cluster names in a region. */
    public static List<String> listEksClusters(String region, String profile) {
        List<String> cmd = new ArrayList<>(List.of("aws", "eks", "list-clusters", "--output", "text",
                "--query", "clusters[*]"));
        if (region != null) { cmd.add("--region"); cmd.add(region); }
        if (profile != null && !profile.isBlank()) { cmd.add("--profile"); cmd.add(profile); }
        RunResult r = run(cmd, 30);
        if (r.exitCode != 0) {
            log.warn("list-clusters failed: {}", r.output);
            return List.of();
        }
        return Arrays.stream(r.output.split("\\s+"))
                .map(String::trim).filter(s -> !s.isBlank()).toList();
    }

    /** Run {@code aws eks update-kubeconfig} to add a cluster to kubeconfig. */
    public static RunResult updateKubeconfig(String clusterName, String region, String profile, String alias) {
        List<String> cmd = new ArrayList<>(List.of("aws", "eks", "update-kubeconfig",
                "--name", clusterName));
        if (region != null) { cmd.add("--region"); cmd.add(region); }
        if (profile != null && !profile.isBlank()) { cmd.add("--profile"); cmd.add(profile); }
        if (alias != null && !alias.isBlank()) { cmd.add("--alias"); cmd.add(alias); }
        return run(cmd, 30);
    }

    /** List available AWS regions (common subset). */
    public static List<String> commonRegions() {
        return List.of(
                "us-east-1", "us-east-2", "us-west-1", "us-west-2",
                "eu-west-1", "eu-west-2", "eu-west-3", "eu-central-1", "eu-north-1",
                "ap-southeast-1", "ap-southeast-2", "ap-northeast-1", "ap-northeast-2",
                "ap-south-1", "sa-east-1", "ca-central-1", "ca-west-1",
                "me-south-1", "af-south-1");
    }

    /** List AWS profiles from ~/.aws/config. */
    public static List<String> listProfiles() {
        RunResult r = run(List.of("aws", "configure", "list-profiles"), 10);
        if (r.exitCode != 0) return List.of();
        return Arrays.stream(r.output.split("\n"))
                .map(String::trim).filter(s -> !s.isBlank()).toList();
    }

    public record RunResult(int exitCode, String output) {
        public boolean ok() { return exitCode == 0; }
    }

    private static RunResult run(List<String> cmd, int timeoutSec) {
        try {
            // Resolve the command to a full path since macOS GUI apps have
            // a minimal PATH and ProcessBuilder.start() uses the parent's
            // PATH for executable lookup, not the child's env.
            List<String> resolved = new java.util.ArrayList<>(cmd);
            resolved.set(0, resolveCommand(cmd.getFirst()));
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

    private static String extractFlag(List<String> args, String flag) {
        for (int i = 0; i < args.size() - 1; i++) {
            if (flag.equals(args.get(i))) return args.get(i + 1);
        }
        return null;
    }

    /**
     * Resolve a command name to its full path by searching the enriched PATH.
     * Falls back to the original name if not found (will fail at exec time
     * with a clear error).
     */
    public static String resolveCommand(String cmd) {
        if (cmd.contains("/")) return cmd; // already absolute
        String path = com.example.pfa.MacPathFix.getEnrichedPath();
        if (path == null) path = System.getenv("PATH");
        if (path == null) return cmd;
        for (String dir : path.split(":")) {
            java.nio.file.Path p = java.nio.file.Path.of(dir, cmd);
            if (java.nio.file.Files.isExecutable(p)) return p.toString();
        }
        return cmd;
    }
}
