package com.example.pfa.model;

import java.time.Instant;
import java.util.List;

public record Profile(String id, String name, List<String> forwardIds, Instant createdAt) {}
