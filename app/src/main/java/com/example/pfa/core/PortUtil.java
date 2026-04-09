package com.example.pfa.core;

import java.net.ServerSocket;

public final class PortUtil {
    private PortUtil() {}

    /** Returns an unused TCP port on localhost. */
    public static int findFreePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (Exception e) {
            throw new RuntimeException("no free port", e);
        }
    }

    /** True if {@code port} is currently free to bind on the given address. */
    public static boolean isPortFree(String address, int port) {
        if (port <= 0) return true;
        try (ServerSocket s = new ServerSocket()) {
            s.setReuseAddress(false);
            s.bind(new java.net.InetSocketAddress(address, port));
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
