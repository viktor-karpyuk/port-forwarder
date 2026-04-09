package com.example.pfa.store;

import java.io.IOException;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

public class Database implements AutoCloseable {

    private final Connection connection;

    public Database() throws SQLException, IOException {
        Files.createDirectories(AppPaths.dataDir());
        String url = "jdbc:sqlite:" + AppPaths.databaseFile().toAbsolutePath();
        this.connection = DriverManager.getConnection(url);
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA foreign_keys=ON");
        }
        migrate();
    }

    public Connection connection() { return connection; }

    private void migrate() throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute("""
                CREATE TABLE IF NOT EXISTS kubeconfig_sources (
                    id TEXT PRIMARY KEY,
                    path TEXT NOT NULL UNIQUE,
                    origin TEXT NOT NULL,
                    added_at INTEGER NOT NULL,
                    last_scan_at INTEGER,
                    error TEXT
                )""");
            st.execute("""
                CREATE TABLE IF NOT EXISTS clusters (
                    id TEXT PRIMARY KEY,
                    source_id TEXT NOT NULL,
                    context_name TEXT NOT NULL,
                    cluster_name TEXT,
                    server TEXT,
                    user TEXT,
                    namespace TEXT,
                    enabled INTEGER NOT NULL DEFAULT 1,
                    reachable INTEGER NOT NULL DEFAULT 0,
                    last_check_at INTEGER,
                    last_error TEXT,
                    env_tier TEXT NOT NULL DEFAULT 'DEV',
                    FOREIGN KEY(source_id) REFERENCES kubeconfig_sources(id) ON DELETE CASCADE
                )""");
            st.execute("""
                CREATE TABLE IF NOT EXISTS forward_groups (
                    id TEXT PRIMARY KEY,
                    name TEXT NOT NULL UNIQUE,
                    created_at INTEGER NOT NULL
                )""");
            st.execute("""
                CREATE TABLE IF NOT EXISTS forwards (
                    id TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    cluster_id TEXT NOT NULL,
                    namespace TEXT NOT NULL,
                    target_kind TEXT NOT NULL,
                    target_name TEXT NOT NULL,
                    remote_port INTEGER NOT NULL DEFAULT 0,
                    local_port INTEGER NOT NULL DEFAULT 0,
                    address TEXT NOT NULL,
                    auto_start INTEGER NOT NULL DEFAULT 0,
                    auto_restart INTEGER NOT NULL DEFAULT 1,
                    use_subprocess INTEGER NOT NULL DEFAULT 0,
                    group_id TEXT,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    FOREIGN KEY(group_id) REFERENCES forward_groups(id) ON DELETE SET NULL
                )""");
            st.execute("""
                CREATE TABLE IF NOT EXISTS forward_ports (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    forward_id TEXT NOT NULL,
                    remote_port INTEGER NOT NULL,
                    local_port INTEGER NOT NULL DEFAULT 0,
                    ordinal INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY(forward_id) REFERENCES forwards(id) ON DELETE CASCADE
                )""");
            st.execute("""
                CREATE TABLE IF NOT EXISTS profiles (
                    id TEXT PRIMARY KEY,
                    name TEXT NOT NULL UNIQUE,
                    created_at INTEGER NOT NULL
                )""");
            st.execute("""
                CREATE TABLE IF NOT EXISTS profile_forwards (
                    profile_id TEXT NOT NULL,
                    forward_id TEXT NOT NULL,
                    PRIMARY KEY(profile_id, forward_id),
                    FOREIGN KEY(profile_id) REFERENCES profiles(id) ON DELETE CASCADE,
                    FOREIGN KEY(forward_id) REFERENCES forwards(id) ON DELETE CASCADE
                )""");
            st.execute("""
                CREATE TABLE IF NOT EXISTS cloud_auth_sessions (
                    id TEXT PRIMARY KEY,
                    provider TEXT NOT NULL,
                    profile_key TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'UNKNOWN',
                    last_check_at INTEGER,
                    expires_at INTEGER,
                    display_label TEXT,
                    properties TEXT
                )""");
            st.execute("""
                CREATE TABLE IF NOT EXISTS app_settings (
                    key TEXT PRIMARY KEY,
                    value TEXT
                )""");
            // Migrations for existing databases.
            safeAlter(st, "ALTER TABLE forwards ADD COLUMN group_id TEXT");
            safeAlter(st, "ALTER TABLE forwards ADD COLUMN use_subprocess INTEGER NOT NULL DEFAULT 0");
            safeAlter(st, "ALTER TABLE clusters ADD COLUMN env_tier TEXT NOT NULL DEFAULT 'DEV'");
            safeAlter(st, "ALTER TABLE clusters ADD COLUMN auth_session_id TEXT");
        }
    }

    private void safeAlter(Statement st, String sql) {
        try { st.execute(sql); } catch (SQLException ignored) {}
    }

    @Override
    public void close() throws SQLException { connection.close(); }
}
