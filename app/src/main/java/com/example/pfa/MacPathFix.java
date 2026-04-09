package com.example.pfa;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * macOS GUI apps launched from Finder/Launchpad inherit only a minimal
 * PATH like {@code /usr/bin:/bin:/usr/sbin:/sbin}, which breaks any
 * kubeconfig exec credential plugin (aws, gke-gcloud-auth-plugin, …) the
 * user installed via Homebrew/asdf/conda.
 *
 * On startup we discover a richer PATH from several sources and inject it
 * into the JVM's environment so child processes spawned by fabric8 see it.
 */
public final class MacPathFix {

    /** The enriched PATH, available after {@link #apply()} for any code that spawns subprocesses. */
    private static volatile String enrichedPath;

    private MacPathFix() {}

    public static String getEnrichedPath() { return enrichedPath; }

    public static void apply() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!os.contains("mac")) return;
        try {
            Set<String> entries = new LinkedHashSet<>();

            tryShell(entries, "/bin/zsh",  "-ilc");
            tryShell(entries, "/bin/zsh",  "-lc");
            tryShell(entries, "/bin/bash", "-ilc");
            tryShell(entries, "/bin/bash", "-lc");
            tryPathHelper(entries);

            // Hard fallbacks: common locations for user-installed CLIs.
            String home = System.getProperty("user.home");
            for (String p : List.of(
                    "/opt/homebrew/bin", "/opt/homebrew/sbin",
                    "/usr/local/bin", "/usr/local/sbin",
                    home + "/.local/bin",
                    home + "/bin",
                    home + "/google-cloud-sdk/bin")) {
                if (Files.isDirectory(Path.of(p))) entries.add(p);
            }

            // Existing JVM PATH last (so user shell wins).
            String current = System.getenv("PATH");
            if (current != null && !current.isBlank()) {
                for (String p : current.split(":")) if (!p.isBlank()) entries.add(p);
            }

            String merged = String.join(":", entries);
            enrichedPath = merged;
            injectEnv("PATH", merged);
            debugLog("PATH injected: " + merged);
        } catch (Throwable t) {
            debugLog("apply failed: " + t);
        }
    }

    private static void tryShell(Set<String> out, String shell, String flag) {
        try {
            if (!Files.isExecutable(Path.of(shell))) return;
            ProcessBuilder pb = new ProcessBuilder(shell, flag,
                    "printf '___PFA_PATH___%s\\n' \"$PATH\"");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String got = null;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String l;
                while ((l = r.readLine()) != null) {
                    if (l.startsWith("___PFA_PATH___")) got = l.substring("___PFA_PATH___".length());
                }
            }
            p.waitFor();
            if (got != null && !got.isBlank()) {
                for (String e : got.split(":")) if (!e.isBlank()) out.add(e);
                debugLog(shell + " " + flag + " -> " + got);
            }
        } catch (Throwable t) {
            debugLog(shell + " " + flag + " failed: " + t);
        }
    }

    private static void tryPathHelper(Set<String> out) {
        try {
            ProcessBuilder pb = new ProcessBuilder("/usr/libexec/path_helper", "-s");
            Process p = pb.start();
            String line;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                while ((line = r.readLine()) != null) {
                    int eq = line.indexOf("PATH=\"");
                    if (eq >= 0) {
                        int end = line.indexOf("\"", eq + 6);
                        if (end > 0) {
                            String v = line.substring(eq + 6, end);
                            for (String e : v.split(":")) if (!e.isBlank()) out.add(e);
                            debugLog("path_helper -> " + v);
                        }
                    }
                }
            }
            p.waitFor();
        } catch (Throwable t) {
            debugLog("path_helper failed: " + t);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void injectEnv(String key, String value) throws Exception {
        Class<?> pe = Class.forName("java.lang.ProcessEnvironment");
        Class<?> varCls = Class.forName("java.lang.ProcessEnvironment$Variable");
        Class<?> valCls = Class.forName("java.lang.ProcessEnvironment$Value");
        java.lang.reflect.Method varOf = varCls.getDeclaredMethod("valueOf", String.class);
        java.lang.reflect.Method valOf = valCls.getDeclaredMethod("valueOf", String.class);
        varOf.setAccessible(true);
        valOf.setAccessible(true);
        Object varKey = varOf.invoke(null, key);
        Object valVal = valOf.invoke(null, value);
        try {
            Field theEnv = pe.getDeclaredField("theEnvironment");
            theEnv.setAccessible(true);
            ((Map) theEnv.get(null)).put(varKey, valVal);
        } catch (NoSuchFieldException ignored) {}
        try {
            Field theCase = pe.getDeclaredField("theCaseInsensitiveEnvironment");
            theCase.setAccessible(true);
            ((Map) theCase.get(null)).put(key, value);
        } catch (NoSuchFieldException ignored) {}
    }

    private static void debugLog(String msg) {
        try {
            Path dir = Path.of(System.getProperty("user.home"), "Library", "Logs", "PortForwardApp");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("path-fix.log"),
                    java.time.Instant.now() + " " + msg + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Throwable ignored) {}
    }
}
