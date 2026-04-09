package com.example.pfa.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

public class SettingsStore {

    private final Connection conn;

    public SettingsStore(Database db) { this.conn = db.connection(); }

    public Optional<String> get(String key) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT value FROM app_settings WHERE key=?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return Optional.ofNullable(rs.getString("value"));
            }
        } catch (SQLException e) { throw new RuntimeException(e); }
        return Optional.empty();
    }

    public void set(String key, String value) {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR REPLACE INTO app_settings(key,value) VALUES(?,?)")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public int getInt(String key, int defaultValue) {
        return get(key).map(v -> { try { return Integer.parseInt(v); } catch (Exception e) { return defaultValue; } }).orElse(defaultValue);
    }

    public String getTheme() { return get("theme").orElse("light"); }
    public void setTheme(String t) { set("theme", t); }
    public int getTtl(String tier) { return getInt("ttl." + tier, 0); }
}
