package com.example.pfa.core;

import com.example.pfa.model.ClusterEntry;
import com.example.pfa.store.ClusterStore;
import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import com.example.pfa.store.SourceStore;
import com.example.pfa.model.KubeconfigSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Builds (and caches) fabric8 KubernetesClients for ClusterEntry rows by
 * loading the original kubeconfig file and selecting the right context.
 */
public class KubeClientFactory implements AutoCloseable {

    private final ClusterStore clusterStore;
    private final SourceStore sourceStore;
    private final Map<String, KubernetesClient> cache = new ConcurrentHashMap<>();

    public KubeClientFactory(ClusterStore clusterStore, SourceStore sourceStore) {
        this.clusterStore = clusterStore;
        this.sourceStore = sourceStore;
    }

    public KubernetesClient forCluster(String clusterId) throws IOException {
        KubernetesClient cached = cache.get(clusterId);
        if (cached != null) return cached;

        ClusterEntry c = clusterStore.findById(clusterId)
                .orElseThrow(() -> new IllegalArgumentException("unknown cluster: " + clusterId));
        KubeconfigSource src = sourceStore.findAll().stream()
                .filter(s -> s.id().equals(c.sourceId()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("source missing for cluster " + clusterId));

        String yaml = Files.readString(Paths.get(src.path()));
        Config config = Config.fromKubeconfig(c.contextName(), yaml, src.path());
        KubernetesClient client = new KubernetesClientBuilder().withConfig(config).build();
        cache.put(clusterId, client);
        return client;
    }

    public ClusterStore clusterStore() { return clusterStore; }
    public SourceStore sourceStore() { return sourceStore; }

    public Optional<KubernetesClient> peek(String clusterId) {
        return Optional.ofNullable(cache.get(clusterId));
    }

    public void invalidate(String clusterId) {
        KubernetesClient c = cache.remove(clusterId);
        if (c != null) c.close();
    }

    @Override
    public void close() {
        cache.values().forEach(KubernetesClient::close);
        cache.clear();
    }
}
