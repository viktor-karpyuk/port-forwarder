package com.example.pfa.model;

import java.util.List;
import java.util.Map;

public record DiscoveredResource(
        String name,
        Forward.TargetKind kind,
        List<Integer> ports,
        Map<String, String> labels
) {}
