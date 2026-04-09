package com.example.pfa.core;

import com.example.pfa.model.Forward;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Service;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.client.KubernetesClient;

import java.util.List;
import java.util.Map;

/** Resolves a Forward target to a concrete pod name to forward to. */
public class TargetResolver {

    public String resolvePodName(KubernetesClient client, Forward f) {
        return switch (f.targetKind()) {
            case POD -> f.targetName();
            case SERVICE -> resolveFromService(client, f);
            case DEPLOYMENT -> resolveFromDeployment(client, f);
        };
    }

    private String resolveFromService(KubernetesClient client, Forward f) {
        Service svc = client.services().inNamespace(f.namespace()).withName(f.targetName()).get();
        if (svc == null) throw new RuntimeException("service not found: " + f.targetName());
        Map<String, String> selector = svc.getSpec().getSelector();
        if (selector == null || selector.isEmpty()) throw new RuntimeException("service has no selector");
        return pickReadyPod(client.pods().inNamespace(f.namespace()).withLabels(selector).list().getItems());
    }

    private String resolveFromDeployment(KubernetesClient client, Forward f) {
        Deployment d = client.apps().deployments().inNamespace(f.namespace()).withName(f.targetName()).get();
        if (d == null) throw new RuntimeException("deployment not found: " + f.targetName());
        Map<String, String> labels = d.getSpec().getSelector().getMatchLabels();
        return pickReadyPod(client.pods().inNamespace(f.namespace()).withLabels(labels).list().getItems());
    }

    private String pickReadyPod(List<Pod> pods) {
        for (Pod p : pods) {
            if (p.getStatus() != null && "Running".equals(p.getStatus().getPhase())
                    && p.getStatus().getConditions().stream()
                        .anyMatch(c -> "Ready".equals(c.getType()) && "True".equals(c.getStatus()))) {
                return p.getMetadata().getName();
            }
        }
        throw new RuntimeException("no Ready pods");
    }
}
