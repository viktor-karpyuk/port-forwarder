package com.example.pfa.core;

import com.example.pfa.model.KubeconfigSource;
import com.example.pfa.store.AppPaths;
import com.example.pfa.store.SourceStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Discovers kubeconfig files in well-known locations and watches them for
 * changes. The service maintains its own registry in {@link SourceStore} and
 * never mutates the user's kubeconfig.
 */
public class KubeconfigDiscoveryService implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(KubeconfigDiscoveryService.class);
    private static final long DEBOUNCE_MS = 250;

    private final SourceStore store;
    private final List<Consumer<List<KubeconfigSource>>> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "kubeconfig-watcher");
                t.setDaemon(true);
                return t;
            });

    private WatchService watchService;
    private ScheduledFuture<?> debounce;

    public KubeconfigDiscoveryService(SourceStore store) {
        this.store = store;
    }

    /** Run discovery: register all detected files and emit a refresh event. */
    public List<KubeconfigSource> scan() {
        for (Path p : detectPaths()) {
            KubeconfigSource.Origin origin = classify(p);
            try {
                String error = validate(p);
                KubeconfigSource src = store.upsert(p.toString(), origin);
                store.markScanned(src.id(), Instant.now(), error);
            } catch (Exception e) {
                log.warn("scan failed for {}: {}", p, e.getMessage());
            }
        }
        List<KubeconfigSource> all = store.findAll();
        notifyListeners(all);
        ensureWatching(all);
        return all;
    }

    public KubeconfigSource addUserPath(Path path) {
        KubeconfigSource src = store.upsert(path.toString(), KubeconfigSource.Origin.USER_ADDED);
        store.markScanned(src.id(), Instant.now(), validate(path));
        List<KubeconfigSource> all = store.findAll();
        notifyListeners(all);
        ensureWatching(all);
        return src;
    }

    public void remove(String id) {
        store.delete(id);
        notifyListeners(store.findAll());
    }

    /** Copy an external kubeconfig into the app data dir as a managed source. */
    public KubeconfigSource importKubeconfig(Path source, String displayName) throws IOException {
        Files.createDirectories(AppPaths.importedKubeconfigsDir());
        String fname = (displayName == null || displayName.isBlank() ? UUID.randomUUID().toString() : displayName)
                .replaceAll("[^a-zA-Z0-9._-]", "_") + ".yaml";
        Path dest = AppPaths.importedKubeconfigsDir().resolve(fname);
        Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING);
        KubeconfigSource src = store.upsert(dest.toString(), KubeconfigSource.Origin.IMPORTED);
        store.markScanned(src.id(), Instant.now(), validate(dest));
        notifyListeners(store.findAll());
        ensureWatching(store.findAll());
        return src;
    }

    public List<KubeconfigSource> list() {
        return store.findAll();
    }

    public void addListener(Consumer<List<KubeconfigSource>> listener) {
        listeners.add(listener);
    }

    private void notifyListeners(List<KubeconfigSource> sources) {
        for (Consumer<List<KubeconfigSource>> l : listeners) {
            try { l.accept(sources); } catch (Exception e) { log.warn("listener error", e); }
        }
    }

    /* ---------- discovery rules ---------- */

    private List<Path> detectPaths() {
        LinkedHashSet<Path> out = new LinkedHashSet<>();

        String env = System.getenv("KUBECONFIG");
        if (env != null && !env.isBlank()) {
            String sep = System.getProperty("path.separator");
            for (String p : env.split(java.util.regex.Pattern.quote(sep))) {
                if (!p.isBlank()) out.add(Paths.get(p));
            }
        }

        Path defaultCfg = Paths.get(System.getProperty("user.home"), ".kube", "config");
        if (Files.isRegularFile(defaultCfg)) out.add(defaultCfg);

        Path lensDir = Paths.get(System.getProperty("user.home"), ".kube", "configs");
        if (Files.isDirectory(lensDir)) {
            try (Stream<Path> s = Files.list(lensDir)) {
                s.filter(Files::isRegularFile)
                 .filter(p -> {
                     String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                     return n.endsWith(".yaml") || n.endsWith(".yml") || n.endsWith(".config");
                 })
                 .forEach(out::add);
            } catch (IOException e) {
                log.warn("failed to list {}: {}", lensDir, e.getMessage());
            }
        }

        for (KubeconfigSource s : store.findAll()) {
            if (s.origin() == KubeconfigSource.Origin.USER_ADDED || s.origin() == KubeconfigSource.Origin.IMPORTED) {
                out.add(Paths.get(s.path()));
            }
        }
        return new ArrayList<>(out);
    }

    private KubeconfigSource.Origin classify(Path p) {
        String env = System.getenv("KUBECONFIG");
        if (env != null) {
            String sep = System.getProperty("path.separator");
            for (String e : env.split(java.util.regex.Pattern.quote(sep))) {
                if (!e.isBlank() && Paths.get(e).equals(p)) return KubeconfigSource.Origin.ENV;
            }
        }
        Path def = Paths.get(System.getProperty("user.home"), ".kube", "config");
        if (p.equals(def)) return KubeconfigSource.Origin.DEFAULT;
        Path lens = Paths.get(System.getProperty("user.home"), ".kube", "configs");
        if (p.startsWith(lens)) return KubeconfigSource.Origin.LENS_DIR;
        return KubeconfigSource.Origin.USER_ADDED;
    }

    /** Returns null if the file parses as a kubeconfig, otherwise an error string. */
    String validate(Path p) {
        try (InputStream in = Files.newInputStream(p)) {
            Object root = new Yaml().load(in);
            if (!(root instanceof Map<?, ?> m)) return "not a YAML mapping";
            Object kind = m.get("kind");
            if (kind != null && !"Config".equals(kind.toString())) return "kind != Config";
            if (!(m.get("contexts") instanceof List)) return "missing contexts";
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    /* ---------- file watching ---------- */

    private synchronized void ensureWatching(List<KubeconfigSource> sources) {
        try {
            if (watchService == null) {
                watchService = FileSystems.getDefault().newWatchService();
                scheduler.submit(this::pollWatcher);
            }
            Set<Path> dirs = new HashSet<>();
            for (KubeconfigSource s : sources) {
                Path parent = Paths.get(s.path()).getParent();
                if (parent != null && Files.isDirectory(parent)) dirs.add(parent);
            }
            for (Path dir : dirs) {
                dir.register(watchService,
                        StandardWatchEventKinds.ENTRY_CREATE,
                        StandardWatchEventKinds.ENTRY_MODIFY,
                        StandardWatchEventKinds.ENTRY_DELETE);
            }
        } catch (IOException e) {
            log.warn("watcher setup failed", e);
        }
    }

    private void pollWatcher() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                WatchKey key = watchService.take();
                key.pollEvents();
                key.reset();
                scheduleDebouncedRescan();
            }
        } catch (ClosedWatchServiceException | InterruptedException ignored) {
        }
    }

    private synchronized void scheduleDebouncedRescan() {
        if (debounce != null) debounce.cancel(false);
        debounce = scheduler.schedule(this::scan, DEBOUNCE_MS, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        try { if (watchService != null) watchService.close(); } catch (IOException ignored) {}
        scheduler.shutdownNow();
    }
}
