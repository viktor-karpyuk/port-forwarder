package com.example.pfa.core;

import com.example.pfa.model.*;
import com.example.pfa.store.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;

import java.io.IOException;
import java.util.*;

public class PfaConfigService {

    private final ForwardStore forwardStore;
    private final GroupStore groupStore;
    private final ProfileStore profileStore;

    public PfaConfigService(ForwardStore fs, GroupStore gs, ProfileStore ps) {
        this.forwardStore = fs; this.groupStore = gs; this.profileStore = ps;
    }

    public record PfaConfig(List<GroupDef> groups, List<ForwardDef> forwards, List<ProfileDef> profiles) {}
    public record GroupDef(String name) {}
    public record ForwardDef(String name, String contextName, String namespace, String kind,
                             String target, List<PortMapping> ports, String address,
                             boolean autoStart, boolean autoRestart, boolean useSubprocess,
                             String group) {}
    public record ProfileDef(String name, List<String> forwardNames) {}

    private static final ObjectMapper YAML = new ObjectMapper(
            new YAMLFactory().enable(YAMLGenerator.Feature.MINIMIZE_QUOTES))
            .setSerializationInclusion(JsonInclude.Include.NON_NULL);

    public String export(ClusterStore clusterStore) throws IOException {
        List<ForwardGroup> groups = groupStore.findAll();
        Map<String, String> groupNames = new HashMap<>();
        for (ForwardGroup g : groups) groupNames.put(g.id(), g.name());
        Map<String, String> contextNames = new HashMap<>();
        for (ClusterEntry c : clusterStore.findAll()) contextNames.put(c.id(), c.contextName());

        List<GroupDef> gd = groups.stream().map(g -> new GroupDef(g.name())).toList();
        List<ForwardDef> fd = forwardStore.findAll().stream().map(f -> new ForwardDef(
                f.name(), contextNames.getOrDefault(f.clusterId(), ""),
                f.namespace(), f.targetKind().name(), f.targetName(),
                f.portMappings(), f.address(), f.autoStart(), f.autoRestart(),
                f.useSubprocess(), f.groupId() == null ? null : groupNames.get(f.groupId())
        )).toList();
        List<ProfileDef> pd = profileStore.findAll().stream().map(p -> {
            List<String> fnames = p.forwardIds().stream()
                    .map(fid -> forwardStore.findById(fid).map(Forward::name).orElse(null))
                    .filter(Objects::nonNull).toList();
            return new ProfileDef(p.name(), fnames);
        }).toList();
        return YAML.writeValueAsString(new PfaConfig(gd, fd, pd));
    }

    public record ImportResult(int added, int skipped, List<String> warnings) {}

    public ImportResult importYaml(String yaml, ClusterStore clusterStore) throws IOException {
        PfaConfig cfg = YAML.readValue(yaml, PfaConfig.class);
        Map<String, String> contextToClusterId = new HashMap<>();
        for (ClusterEntry c : clusterStore.findAll()) contextToClusterId.put(c.contextName(), c.id());
        Map<String, String> groupNameToId = new HashMap<>();
        for (ForwardGroup g : groupStore.findAll()) groupNameToId.put(g.name(), g.id());

        List<String> warnings = new ArrayList<>();
        int added = 0, skipped = 0;
        if (cfg.groups() != null) for (GroupDef g : cfg.groups()) {
            if (!groupNameToId.containsKey(g.name())) {
                ForwardGroup created = groupStore.create(g.name());
                groupNameToId.put(g.name(), created.id());
            }
        }
        if (cfg.forwards() != null) for (ForwardDef fd : cfg.forwards()) {
            String cid = contextToClusterId.get(fd.contextName());
            if (cid == null) {
                warnings.add("Cluster not found: " + fd.contextName() + " — skipped " + fd.name());
                skipped++;
                continue;
            }
            boolean dup = forwardStore.findAll().stream().anyMatch(f ->
                    f.clusterId().equals(cid) && f.namespace().equals(fd.namespace())
                            && f.targetName().equals(fd.target())
                            && f.targetKind().name().equals(fd.kind())
                            && Objects.equals(f.portMappings(), fd.ports()));
            if (dup) { skipped++; continue; }
            String gid = fd.group() == null ? null : groupNameToId.get(fd.group());
            forwardStore.create(new Forward(null, fd.name(), cid, fd.namespace(),
                    Forward.TargetKind.valueOf(fd.kind()), fd.target(), fd.ports(),
                    fd.address(), fd.autoStart(), fd.autoRestart(), fd.useSubprocess(),
                    gid, java.time.Instant.now(), java.time.Instant.now()));
            added++;
        }
        return new ImportResult(added, skipped, warnings);
    }
}
