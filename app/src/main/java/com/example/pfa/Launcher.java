package com.example.pfa;

/**
 * Non-JavaFX entry point used by jpackage. When the main class extends
 * {@code javafx.application.Application} directly, the runtime fires its
 * "JavaFX runtime components are missing" check; routing through this
 * launcher avoids it.
 */
public final class Launcher {
    public static void main(String[] args) {
        MacPathFix.apply();
        Main.main(args);
    }
}
