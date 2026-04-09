package com.example.pfa.store;

import com.example.pfa.auth.AuthSession;
import com.example.pfa.auth.AuthStatus;

import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class AuthSessionStore {

    private final Connection conn;

    public AuthSessionStore(Database db) { this.conn = db.connection(); }

    public AuthSession upsert(AuthSession s) {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT OR REPLACE INTO cloud_auth_sessions(id,provider,profile_key,status,
                  last_check_at,expires_at,display_label,properties)
                VALUES(?,?,?,?,?,?,?,?)""")) {
            ps.setString(1, s.id());
            ps.setString(2, s.provider());
            ps.setString(3, s.profileKey());
            ps.setString(4, s.status().name());
            ps.setObject(5, s.lastCheckAt() == null ? null : s.lastCheckAt().toEpochMilli());
            ps.setObject(6, s.expiresAt() == null ? null : s.expiresAt().toEpochMilli());
            ps.setString(7, s.displayLabel());
            ps.setString(8, s.properties());
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
        return s;
    }

    public void updateStatus(String id, AuthStatus status) {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE cloud_auth_sessions SET status=?, last_check_at=? WHERE id=?")) {
            ps.setString(1, status.name());
            ps.setLong(2, Instant.now().toEpochMilli());
            ps.setString(3, id);
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public Optional<AuthSession> findById(String id) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM cloud_auth_sessions WHERE id=?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) { if (rs.next()) return Optional.of(map(rs)); }
        } catch (SQLException e) { throw new RuntimeException(e); }
        return Optional.empty();
    }

    public List<AuthSession> findAll() {
        List<AuthSession> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM cloud_auth_sessions ORDER BY id");
             ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(map(rs)); }
        catch (SQLException e) { throw new RuntimeException(e); }
        return out;
    }

    private AuthSession map(ResultSet rs) throws SQLException {
        long lc = rs.getLong("last_check_at");
        long ex = rs.getLong("expires_at");
        return new AuthSession(
                rs.getString("id"),
                rs.getString("provider"),
                rs.getString("profile_key"),
                AuthStatus.valueOf(rs.getString("status")),
                lc == 0 ? null : Instant.ofEpochMilli(lc),
                ex == 0 ? null : Instant.ofEpochMilli(ex),
                rs.getString("display_label"),
                rs.getString("properties")
        );
    }
}
