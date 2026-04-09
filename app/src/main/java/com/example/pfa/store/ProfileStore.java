package com.example.pfa.store;

import com.example.pfa.model.Profile;

import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class ProfileStore {

    private final Connection conn;

    public ProfileStore(Database db) { this.conn = db.connection(); }

    public Profile create(String name) {
        String id = UUID.randomUUID().toString();
        Instant now = Instant.now();
        exec("INSERT INTO profiles(id,name,created_at) VALUES(?,?,?)", ps -> {
            ps.setString(1, id); ps.setString(2, name); ps.setLong(3, now.toEpochMilli());
        });
        return new Profile(id, name, List.of(), now);
    }

    public void rename(String id, String name) {
        exec("UPDATE profiles SET name=? WHERE id=?", ps -> { ps.setString(1, name); ps.setString(2, id); });
    }

    public void delete(String id) {
        exec("DELETE FROM profiles WHERE id=?", ps -> ps.setString(1, id));
    }

    public void setForwards(String profileId, List<String> forwardIds) {
        exec("DELETE FROM profile_forwards WHERE profile_id=?", ps -> ps.setString(1, profileId));
        for (String fid : forwardIds) {
            exec("INSERT INTO profile_forwards(profile_id,forward_id) VALUES(?,?)", ps -> {
                ps.setString(1, profileId); ps.setString(2, fid);
            });
        }
    }

    public List<String> getForwardIds(String profileId) {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT forward_id FROM profile_forwards WHERE profile_id=?")) {
            ps.setString(1, profileId);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(rs.getString(1)); }
        } catch (SQLException e) { throw new RuntimeException(e); }
        return out;
    }

    public Optional<Profile> findById(String id) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT id,name,created_at FROM profiles WHERE id=?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return Optional.of(map(rs));
            }
        } catch (SQLException e) { throw new RuntimeException(e); }
        return Optional.empty();
    }

    public List<Profile> findAll() {
        List<Profile> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT id,name,created_at FROM profiles ORDER BY name");
             ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(map(rs)); }
        catch (SQLException e) { throw new RuntimeException(e); }
        return out;
    }

    private Profile map(ResultSet rs) throws SQLException {
        String id = rs.getString("id");
        return new Profile(id, rs.getString("name"), getForwardIds(id),
                Instant.ofEpochMilli(rs.getLong("created_at")));
    }

    @FunctionalInterface private interface Binder { void bind(PreparedStatement ps) throws SQLException; }
    private void exec(String sql, Binder b) {
        try (PreparedStatement ps = conn.prepareStatement(sql)) { b.bind(ps); ps.executeUpdate(); }
        catch (SQLException e) { throw new RuntimeException(e); }
    }
}
