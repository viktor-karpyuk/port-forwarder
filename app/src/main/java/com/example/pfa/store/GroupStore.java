package com.example.pfa.store;

import com.example.pfa.model.ForwardGroup;

import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class GroupStore {

    private final Connection conn;

    public GroupStore(Database db) { this.conn = db.connection(); }

    public ForwardGroup create(String name) {
        ForwardGroup g = new ForwardGroup(UUID.randomUUID().toString(), name, Instant.now());
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO forward_groups(id,name,created_at) VALUES(?,?,?)")) {
            ps.setString(1, g.id());
            ps.setString(2, g.name());
            ps.setLong(3, g.createdAt().toEpochMilli());
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
        return g;
    }

    public void rename(String id, String newName) {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE forward_groups SET name=? WHERE id=?")) {
            ps.setString(1, newName);
            ps.setString(2, id);
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public void delete(String id) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM forward_groups WHERE id=?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public Optional<ForwardGroup> findById(String id) {
        if (id == null) return Optional.empty();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id,name,created_at FROM forward_groups WHERE id=?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return Optional.of(map(rs));
            }
        } catch (SQLException e) { throw new RuntimeException(e); }
        return Optional.empty();
    }

    public List<ForwardGroup> findAll() {
        List<ForwardGroup> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id,name,created_at FROM forward_groups ORDER BY name");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(map(rs));
        } catch (SQLException e) { throw new RuntimeException(e); }
        return out;
    }

    private ForwardGroup map(ResultSet rs) throws SQLException {
        return new ForwardGroup(
                rs.getString("id"),
                rs.getString("name"),
                Instant.ofEpochMilli(rs.getLong("created_at"))
        );
    }
}
