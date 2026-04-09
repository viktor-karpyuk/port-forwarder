package com.example.pfa.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PortScanner {

    private static final Logger log = LoggerFactory.getLogger(PortScanner.class);
    private static final Pattern LSOF_LINE = Pattern.compile(
            "^(\\S+)\\s+(\\d+)\\s+.*TCP\\s+\\S+:(\\d+)\\s+\\(LISTEN\\)");

    public record PortInfo(int port, String processName, int pid, boolean ownedByUs) {}

    private final Set<Integer> ourPorts;

    public PortScanner(Set<Integer> ourPorts) { this.ourPorts = ourPorts; }

    public List<PortInfo> scan() {
        Map<Integer, PortInfo> map = new TreeMap<>();
        try {
            ProcessBuilder pb = new ProcessBuilder("lsof", "-iTCP", "-sTCP:LISTEN", "-P", "-n");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) {
                    Matcher m = LSOF_LINE.matcher(line);
                    if (m.find()) {
                        String name = m.group(1);
                        int pid = Integer.parseInt(m.group(2));
                        int port = Integer.parseInt(m.group(3));
                        map.putIfAbsent(port, new PortInfo(port, name, pid, ourPorts.contains(port)));
                    }
                }
            }
            p.waitFor();
        } catch (Exception e) {
            log.warn("port scan failed", e);
        }
        return new ArrayList<>(map.values());
    }
}
