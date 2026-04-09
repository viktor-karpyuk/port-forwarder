package com.example.pfa.store;

import com.example.pfa.model.ClusterEntry;

import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

public class ClusterStore {

    private final Connection conn;

    public ClusterStore(Database db) {
        this.conn = db.connection();
    }

    public static String stableId(String sourceId, String contextName) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] h = md.digest((sourceId + "|" + contextName).getBytes());
            return HexFormat.of().formatHex(h).substring(0, 16);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public ClusterEntry upsertFromScan(ClusterEntry seed) {
        Optional<ClusterEntry> existing = findById(seed.id());
        if (existing.isPresent()) {
            ClusterEntry e = existing.get();
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE clusters SET cluster_name=?, server=?, user=?, namespace=? WHERE id=?")) {
                ps.setString(1, seed.clusterName());
                ps.setString(2, seed.server());
                ps.setString(3, seed.user());
                ps.setString(4, seed.namespace());
                ps.setString(5, seed.id());
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new RuntimeException(ex);
            }
            return findById(seed.id()).orElse(e);
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO clusters(id,source_id,context_name,cluster_name,server,user,namespace,enabled,reachable) VALUES(?,?,?,?,?,?,?,1,0)")) {
            ps.setString(1, seed.id());
            ps.setString(2, seed.sourceId());
            ps.setString(3, seed.contextName());
            ps.setString(4, seed.clusterName());
            ps.setString(5, seed.server());
            ps.setString(6, seed.user());
            ps.setString(7, seed.namespace());
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new RuntimeException(ex);
        }
        return findById(seed.id()).orElseThrow();
    }

    public void setEnvTier(String id, com.example.pfa.model.EnvTier tier) {
        update("UPDATE clusters SET env_tier=? WHERE id=?", ps -> {
            ps.setString(1, tier.name());
            ps.setString(2, id);
        });
    }

    public void setAuthSession(String clusterId, String authSessionId) {
        update("UPDATE clusters SET auth_session_id=? WHERE id=?", ps -> {
            ps.setString(1, authSessionId);
            ps.setString(2, clusterId);
        });
    }

    public void setEnabled(String id, boolean enabled) {
        update("UPDATE clusters SET enabled=? WHERE id=?", ps -> {
            ps.setInt(1, enabled ? 1 : 0);
            ps.setString(2, id);
        });
    }

    public void recordProbe(String id, boolean reachable, String error) {
        update("UPDATE clusters SET reachable=?, last_check_at=?, last_error=? WHERE id=?", ps -> {
            ps.setInt(1, reachable ? 1 : 0);
            ps.setLong(2, Instant.now().toEpochMilli());
            ps.setString(3, error);
            ps.setString(4, id);
        });
    }

    public void deleteBySource(String sourceId) {
        update("DELETE FROM clusters WHERE source_id=?", ps -> ps.setString(1, sourceId));
    }

    public Optional<ClusterEntry> findById(String id) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM clusters WHERE id=?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return Optional.of(map(rs));
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return Optional.empty();
    }

    public List<ClusterEntry> findAll() {
        List<ClusterEntry> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM clusters ORDER BY context_name");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(map(rs));
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return out;
    }

    public List<ClusterEntry> findEnabled() {
        return findAll().stream().filter(ClusterEntry::enabled).toList();
    }

    private ClusterEntry map(ResultSet rs) throws SQLException {
        long lc = rs.getLong("last_check_at");
        com.example.pfa.model.EnvTier tier;
        try { tier = com.example.pfa.model.EnvTier.valueOf(rs.getString("env_tier")); }
        catch (Exception e) { tier = com.example.pfa.model.EnvTier.DEV; }
        String authSessionId;
        try { authSessionId = rs.getString("auth_session_id"); } catch (java.sql.SQLException e) { authSessionId = null; }
        return new ClusterEntry(
                rs.getString("id"),
                rs.getString("source_id"),
                rs.getString("context_name"),
                rs.getString("cluster_name"),
                rs.getString("server"),
                rs.getString("user"),
                rs.getString("namespace"),
                rs.getInt("enabled") == 1,
                rs.getInt("reachable") == 1,
                lc == 0 ? null : Instant.ofEpochMilli(lc),
                rs.getString("last_error"),
                tier,
                authSessionId
        );
    }

    @FunctionalInterface
    private interface Binder { void bind(PreparedStatement ps) throws SQLException; }

    private void update(String sql, Binder b) {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            b.bind(ps);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }
}
