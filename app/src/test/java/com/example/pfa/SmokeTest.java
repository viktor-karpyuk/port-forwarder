package com.example.pfa;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class SmokeTest {
    @Test
    void mainClassLoads() {
        assertNotNull(Main.class.getName());
    }
}
