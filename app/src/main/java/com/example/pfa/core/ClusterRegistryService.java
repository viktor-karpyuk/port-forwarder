package com.example.pfa.core;

import com.example.pfa.model.ClusterEntry;
import com.example.pfa.model.KubeconfigSource;
import com.example.pfa.store.ClusterStore;
import com.example.pfa.store.SourceStore;
import io.fabric8.kubernetes.client.KubernetesClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * Builds the cluster registry by parsing every known kubeconfig source and
 * extracting its contexts. Also runs reachability probes.
 */
public class ClusterRegistryService implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ClusterRegistryService.class);

    private final SourceStore sourceStore;
    private final ClusterStore clusterStore;
    private final KubeClientFactory clientFactory;
    private final ExecutorService probeExecutor =
            Executors.newVirtualThreadPerTaskExecutor();
    private final List<Consumer<List<ClusterEntry>>> listeners = new CopyOnWriteArrayList<>();
    private volatile com.example.pfa.auth.CloudAuthService cloudAuthService;

    public ClusterRegistryService(SourceStore sourceStore,
                                  ClusterStore clusterStore,
                                  KubeClientFactory clientFactory,
                                  KubeconfigDiscoveryService discovery) {
        this.sourceStore = sourceStore;
        this.clusterStore = clusterStore;
        this.clientFactory = clientFactory;
        discovery.addListener(this::onSourcesChanged);
    }

    public void setCloudAuthService(com.example.pfa.auth.CloudAuthService cas) { this.cloudAuthService = cas; }
    public void addListener(Consumer<List<ClusterEntry>> l) { listeners.add(l); }

    public List<ClusterEntry> list() { return clusterStore.findAll(); }
    public List<ClusterEntry> enabled() { return clusterStore.findEnabled(); }

    public void setEnabled(String clusterId, boolean enabled) {
        clusterStore.setEnabled(clusterId, enabled);
        emit();
    }

    public void rescan() {
        java.util.Set<String> liveSources = new java.util.HashSet<>();
        for (KubeconfigSource src : sourceStore.findAll()) {
            liveSources.add(src.id());
            try {
                parseSource(src);
            } catch (Exception e) {
                log.warn("parse failed for {}: {}", src.path(), e.getMessage());
            }
        }
        // Drop clusters whose source has been removed.
        for (ClusterEntry c : clusterStore.findAll()) {
            if (!liveSources.contains(c.sourceId())) {
                clientFactory.invalidate(c.id());
                clusterStore.deleteBySource(c.sourceId());
            }
        }
        emit();
    }

    private void onSourcesChanged(List<KubeconfigSource> sources) {
        rescan();
    }

    @SuppressWarnings("unchecked")
    private void parseSource(KubeconfigSource src) throws Exception {
        try (InputStream in = Files.newInputStream(Paths.get(src.path()))) {
            Object root = new Yaml().load(in);
            if (!(root instanceof Map<?, ?> m)) return;
            Object ctxObj = m.get("contexts");
            Object clObj = m.get("clusters");
            List<Map<String, Object>> contexts = ctxObj instanceof List<?> l ? (List<Map<String, Object>>) (List<?>) l : List.of();
            List<Map<String, Object>> clusters = clObj instanceof List<?> l ? (List<Map<String, Object>>) (List<?>) l : List.of();
            Map<String, String> serverByName = new HashMap<>();
            for (Map<String, Object> c : clusters) {
                String name = String.valueOf(c.get("name"));
                Map<String, Object> body = (Map<String, Object>) c.get("cluster");
                if (body != null) serverByName.put(name, String.valueOf(body.get("server")));
            }
            for (Map<String, Object> ctx : contexts) {
                Object nameObj = ctx.get("name");
                if (nameObj == null) continue;
                String name = nameObj.toString();
                Map<String, Object> body = (Map<String, Object>) ctx.get("context");
                String clusterName = body == null ? null : (String) body.get("cluster");
                String user = body == null ? null : (String) body.get("user");
                String ns = body == null ? null : (String) body.get("namespace");
                String id = ClusterStore.stableId(src.id(), name);
                clusterStore.upsertFromScan(new ClusterEntry(
                        id, src.id(), name,
                        clusterName == null ? "" : clusterName,
                        serverByName.getOrDefault(clusterName, ""),
                        user == null ? "" : user,
                        ns == null ? "default" : ns,
                        true, false, null, null,
                        com.example.pfa.model.EnvTier.DEV, null
                ));
                // Detect cloud auth from user exec block.
                if (cloudAuthService != null && user != null) {
                    Map<String, Object> execBlock = findExecBlock(m, user);
                    if (execBlock != null) cloudAuthService.detectAndLink(id, execBlock);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> findExecBlock(Map<?, ?> root, String userName) {
        Object usersObj = root.get("users");
        if (!(usersObj instanceof List<?> users)) return null;
        for (Object u : users) {
            if (!(u instanceof Map<?, ?> um)) continue;
            if (userName.equals(String.valueOf(um.get("name")))) {
                Object userBody = um.get("user");
                if (userBody instanceof Map<?, ?> ub && ub.get("exec") instanceof Map<?, ?> exec) {
                    return (Map<String, Object>) exec;
                }
            }
        }
        return null;
    }

    public CompletableFuture<Void> probe(String clusterId) {
        return CompletableFuture.runAsync(() -> {
            try {
                clientFactory.invalidate(clusterId);
                KubernetesClient c = clientFactory.forCluster(clusterId);
                String version = c.getKubernetesVersion() == null ? "?" : c.getKubernetesVersion().getGitVersion();
                clusterStore.recordProbe(clusterId, true, null);
                log.info("probe ok {} -> {}", clusterId, version);
            } catch (Exception e) {
                clusterStore.recordProbe(clusterId, false, e.getMessage());
                log.warn("probe failed {}: {}", clusterId, e.getMessage());
            } finally {
                emit();
            }
        }, probeExecutor);
    }

    public List<String> listResources(String clusterId, String namespace, com.example.pfa.model.Forward.TargetKind kind) {
        try {
            KubernetesClient c = clientFactory.forCluster(clusterId);
            return switch (kind) {
                case POD -> c.pods().inNamespace(namespace).list().getItems().stream()
                        .map(p -> p.getMetadata().getName()).sorted().toList();
                case SERVICE -> c.services().inNamespace(namespace).list().getItems().stream()
                        .map(s -> s.getMetadata().getName()).sorted().toList();
                case DEPLOYMENT -> c.apps().deployments().inNamespace(namespace).list().getItems().stream()
                        .map(d -> d.getMetadata().getName()).sorted().toList();
            };
        } catch (Exception e) {
            log.warn("listResources failed: {}", e.getMessage());
            return List.of();
        }
    }

    /** First container/service port for the named resource, or empty if none. */
    public java.util.Optional<Integer> firstPort(String clusterId, String namespace,
                                                 com.example.pfa.model.Forward.TargetKind kind, String name) {
        try {
            KubernetesClient c = clientFactory.forCluster(clusterId);
            return switch (kind) {
                case POD -> {
                    var pod = c.pods().inNamespace(namespace).withName(name).get();
                    if (pod == null) yield java.util.Optional.empty();
                    yield pod.getSpec().getContainers().stream()
                            .flatMap(ct -> ct.getPorts() == null ? java.util.stream.Stream.empty() : ct.getPorts().stream())
                            .map(p -> p.getContainerPort()).filter(java.util.Objects::nonNull).findFirst();
                }
                case SERVICE -> {
                    var svc = c.services().inNamespace(namespace).withName(name).get();
                    if (svc == null || svc.getSpec().getPorts() == null) yield java.util.Optional.empty();
                    yield svc.getSpec().getPorts().stream().map(p -> p.getPort()).filter(java.util.Objects::nonNull).findFirst();
                }
                case DEPLOYMENT -> {
                    var d = c.apps().deployments().inNamespace(namespace).withName(name).get();
                    if (d == null) yield java.util.Optional.empty();
                    yield d.getSpec().getTemplate().getSpec().getContainers().stream()
                            .flatMap(ct -> ct.getPorts() == null ? java.util.stream.Stream.empty() : ct.getPorts().stream())
                            .map(p -> p.getContainerPort()).filter(java.util.Objects::nonNull).findFirst();
                }
            };
        } catch (Exception e) {
            log.warn("firstPort failed: {}", e.getMessage());
            return java.util.Optional.empty();
        }
    }

    public List<String> listNamespaces(String clusterId) {
        try {
            KubernetesClient c = clientFactory.forCluster(clusterId);
            return c.namespaces().list().getItems().stream()
                    .map(n -> n.getMetadata().getName()).toList();
        } catch (Exception e) {
            log.warn("listNamespaces failed: {}", e.getMessage());
            return List.of();
        }
    }

    public void setEnvTier(String clusterId, com.example.pfa.model.EnvTier tier) {
        clusterStore.setEnvTier(clusterId, tier);
        emit();
    }

    public List<com.example.pfa.model.DiscoveredResource> discoverResources(String clusterId, String namespace) {
        List<com.example.pfa.model.DiscoveredResource> out = new java.util.ArrayList<>();
        try {
            io.fabric8.kubernetes.client.KubernetesClient c = clientFactory.forCluster(clusterId);
            c.services().inNamespace(namespace).list().getItems().forEach(svc -> {
                List<Integer> ports = svc.getSpec().getPorts() == null ? List.of()
                        : svc.getSpec().getPorts().stream().map(p -> p.getPort()).filter(java.util.Objects::nonNull).toList();
                java.util.Map<String, String> labels = svc.getMetadata().getLabels() == null
                        ? java.util.Map.of() : svc.getMetadata().getLabels();
                out.add(new com.example.pfa.model.DiscoveredResource(
                        svc.getMetadata().getName(), com.example.pfa.model.Forward.TargetKind.SERVICE, ports, labels));
            });
            c.apps().deployments().inNamespace(namespace).list().getItems().forEach(d -> {
                List<Integer> ports = d.getSpec().getTemplate().getSpec().getContainers().stream()
                        .flatMap(ct -> ct.getPorts() == null ? java.util.stream.Stream.empty() : ct.getPorts().stream())
                        .map(p -> p.getContainerPort()).filter(java.util.Objects::nonNull).toList();
                java.util.Map<String, String> labels = d.getMetadata().getLabels() == null
                        ? java.util.Map.of() : d.getMetadata().getLabels();
                out.add(new com.example.pfa.model.DiscoveredResource(
                        d.getMetadata().getName(), com.example.pfa.model.Forward.TargetKind.DEPLOYMENT, ports, labels));
            });
        } catch (Exception e) {
            log.warn("discoverResources failed: {}", e.getMessage());
        }
        return out;
    }

    public List<Integer> allPorts(String clusterId, String namespace,
                                  com.example.pfa.model.Forward.TargetKind kind, String name) {
        try {
            io.fabric8.kubernetes.client.KubernetesClient c = clientFactory.forCluster(clusterId);
            return switch (kind) {
                case POD -> {
                    var pod = c.pods().inNamespace(namespace).withName(name).get();
                    if (pod == null) yield List.<Integer>of();
                    yield pod.getSpec().getContainers().stream()
                            .flatMap(ct -> ct.getPorts() == null ? java.util.stream.Stream.<io.fabric8.kubernetes.api.model.ContainerPort>empty() : ct.getPorts().stream())
                            .map(p -> p.getContainerPort()).filter(java.util.Objects::nonNull).toList();
                }
                case SERVICE -> {
                    var svc = c.services().inNamespace(namespace).withName(name).get();
                    if (svc == null || svc.getSpec().getPorts() == null) yield List.<Integer>of();
                    yield svc.getSpec().getPorts().stream().map(p -> p.getPort()).filter(java.util.Objects::nonNull).toList();
                }
                case DEPLOYMENT -> {
                    var d = c.apps().deployments().inNamespace(namespace).withName(name).get();
                    if (d == null) yield List.<Integer>of();
                    yield d.getSpec().getTemplate().getSpec().getContainers().stream()
                            .flatMap(ct -> ct.getPorts() == null ? java.util.stream.Stream.<io.fabric8.kubernetes.api.model.ContainerPort>empty() : ct.getPorts().stream())
                            .map(p -> p.getContainerPort()).filter(java.util.Objects::nonNull).toList();
                }
            };
        } catch (Exception e) {
            log.warn("allPorts failed: {}", e.getMessage());
            return List.of();
        }
    }

    @Override
    public void close() {
        probeExecutor.shutdownNow();
    }

    private void emit() {
        List<ClusterEntry> all = clusterStore.findAll();
        for (Consumer<List<ClusterEntry>> l : listeners) {
            try { l.accept(all); } catch (Exception e) { log.warn("listener error", e); }
        }
    }
}
