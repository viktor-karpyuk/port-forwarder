package com.example.pfa.store;

import com.example.pfa.model.KubeconfigSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class SourceStore {

    private final Connection conn;

    public SourceStore(Database db) {
        this.conn = db.connection();
    }

    public KubeconfigSource upsert(String path, KubeconfigSource.Origin origin) {
        Optional<KubeconfigSource> existing = findByPath(path);
        if (existing.isPresent()) return existing.get();

        KubeconfigSource src = new KubeconfigSource(
                UUID.randomUUID().toString(),
                path,
                origin,
                Instant.now(),
                null,
                null
        );
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO kubeconfig_sources(id,path,origin,added_at,last_scan_at,error) VALUES(?,?,?,?,?,?)")) {
            ps.setString(1, src.id());
            ps.setString(2, src.path());
            ps.setString(3, src.origin().name());
            ps.setLong(4, src.addedAt().toEpochMilli());
            ps.setObject(5, null);
            ps.setObject(6, null);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("upsert source failed", e);
        }
        return src;
    }

    public void delete(String id) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM kubeconfig_sources WHERE id=?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("delete source failed", e);
        }
    }

    public void markScanned(String id, Instant when, String error) {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE kubeconfig_sources SET last_scan_at=?, error=? WHERE id=?")) {
            ps.setLong(1, when.toEpochMilli());
            ps.setString(2, error);
            ps.setString(3, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("markScanned failed", e);
        }
    }

    public Optional<KubeconfigSource> findByPath(String path) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id,path,origin,added_at,last_scan_at,error FROM kubeconfig_sources WHERE path=?")) {
            ps.setString(1, path);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return Optional.of(map(rs));
            }
        } catch (SQLException e) {
            throw new RuntimeException("findByPath failed", e);
        }
        return Optional.empty();
    }

    public List<KubeconfigSource> findAll() {
        List<KubeconfigSource> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id,path,origin,added_at,last_scan_at,error FROM kubeconfig_sources ORDER BY added_at");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(map(rs));
        } catch (SQLException e) {
            throw new RuntimeException("findAll failed", e);
        }
        return out;
    }

    private KubeconfigSource map(ResultSet rs) throws SQLException {
        String id = rs.getString("id");
        String path = rs.getString("path");
        KubeconfigSource.Origin origin = KubeconfigSource.Origin.valueOf(rs.getString("origin"));
        long addedAt = rs.getLong("added_at");
        long lastScan = rs.getLong("last_scan_at");
        boolean lastScanNull = rs.wasNull();
        String error = rs.getString("error");
        return new KubeconfigSource(
                id, path, origin,
                Instant.ofEpochMilli(addedAt),
                lastScanNull ? null : Instant.ofEpochMilli(lastScan),
                error
        );
    }
}
