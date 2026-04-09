package com.example.pfa.auth;

public enum AuthStatus {
    VALID("#16a34a", "Valid"),
    EXPIRED("#dc2626", "Expired"),
    CHECKING("#d97706", "Checking…"),
    UNKNOWN("#6b7280", "Unknown"),
    ERROR("#dc2626", "Error");

    private final String color;
    private final String displayName;

    AuthStatus(String color, String displayName) {
        this.color = color;
        this.displayName = displayName;
    }

    public String color() { return color; }
    public String displayName() { return displayName; }
}
