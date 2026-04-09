package com.example.pfa.model;

public enum EnvTier {
    DEV("#22c55e", "Dev"),
    STAGING("#d97706", "Staging"),
    PROD("#dc2626", "Prod"),
    CUSTOM("#6b7280", "Custom");

    private final String color;
    private final String displayName;

    EnvTier(String color, String displayName) {
        this.color = color;
        this.displayName = displayName;
    }

    public String color() { return color; }
    public String displayName() { return displayName; }
    public int defaultTtlSeconds() {
        return switch (this) {
            case PROD -> 7200;    // 2 hours
            case STAGING -> 28800; // 8 hours
            case DEV, CUSTOM -> 0; // unlimited
        };
    }
}
