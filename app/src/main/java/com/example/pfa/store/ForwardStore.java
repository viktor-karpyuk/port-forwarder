package com.example.pfa.store;

import com.example.pfa.model.Forward;
import com.example.pfa.model.PortMapping;

import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class ForwardStore {

    private final Connection conn;

    public ForwardStore(Database db) { this.conn = db.connection(); }

    public Forward create(Forward f) {
        String id = f.id() == null ? UUID.randomUUID().toString() : f.id();
        Instant now = Instant.now();
        List<PortMapping> pm = f.portMappings().isEmpty()
                ? List.of(new PortMapping(80, 0)) : f.portMappings();
        Forward s = new Forward(id, f.name(), f.clusterId(), f.namespace(),
                f.targetKind(), f.targetName(), pm, f.address(),
                f.autoStart(), f.autoRestart(), f.useSubprocess(), f.groupId(), now, now);
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO forwards(id,name,cluster_id,namespace,target_kind,target_name,
                  remote_port,local_port,address,auto_start,auto_restart,use_subprocess,group_id,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""")) {
            ps.setString(1, s.id()); ps.setString(2, s.name());
            ps.setString(3, s.clusterId()); ps.setString(4, s.namespace());
            ps.setString(5, s.targetKind().name()); ps.setString(6, s.targetName());
            ps.setInt(7, s.remotePort()); ps.setInt(8, s.localPort());
            ps.setString(9, s.address()); ps.setInt(10, s.autoStart() ? 1 : 0);
            ps.setInt(11, s.autoRestart() ? 1 : 0); ps.setInt(12, s.useSubprocess() ? 1 : 0);
            ps.setString(13, s.groupId());
            ps.setLong(14, s.createdAt().toEpochMilli()); ps.setLong(15, s.updatedAt().toEpochMilli());
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
        savePorts(s.id(), s.portMappings());
        return s;
    }

    public Forward update(Forward f) {
        Forward s = new Forward(f.id(), f.name(), f.clusterId(), f.namespace(),
                f.targetKind(), f.targetName(), f.portMappings(), f.address(),
                f.autoStart(), f.autoRestart(), f.useSubprocess(), f.groupId(),
                f.createdAt(), Instant.now());
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE forwards SET name=?,cluster_id=?,namespace=?,target_kind=?,target_name=?,
                  remote_port=?,local_port=?,address=?,auto_start=?,auto_restart=?,use_subprocess=?,
                  group_id=?,updated_at=? WHERE id=?""")) {
            ps.setString(1, s.name()); ps.setString(2, s.clusterId());
            ps.setString(3, s.namespace()); ps.setString(4, s.targetKind().name());
            ps.setString(5, s.targetName()); ps.setInt(6, s.remotePort());
            ps.setInt(7, s.localPort()); ps.setString(8, s.address());
            ps.setInt(9, s.autoStart() ? 1 : 0); ps.setInt(10, s.autoRestart() ? 1 : 0);
            ps.setInt(11, s.useSubprocess() ? 1 : 0); ps.setString(12, s.groupId());
            ps.setLong(13, s.updatedAt().toEpochMilli()); ps.setString(14, s.id());
            ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
        savePorts(s.id(), s.portMappings());
        return s;
    }

    public void delete(String id) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM forwards WHERE id=?")) {
            ps.setString(1, id); ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    public Optional<Forward> findById(String id) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM forwards WHERE id=?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) { if (rs.next()) return Optional.of(map(rs)); }
        } catch (SQLException e) { throw new RuntimeException(e); }
        return Optional.empty();
    }

    public List<Forward> findAll() {
        List<Forward> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM forwards ORDER BY name");
             ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(map(rs)); }
        catch (SQLException e) { throw new RuntimeException(e); }
        return out;
    }

    private void savePorts(String forwardId, List<PortMapping> ports) {
        try (PreparedStatement del = conn.prepareStatement("DELETE FROM forward_ports WHERE forward_id=?")) {
            del.setString(1, forwardId); del.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
        for (int i = 0; i < ports.size(); i++) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO forward_ports(forward_id,remote_port,local_port,ordinal) VALUES(?,?,?,?)")) {
                ps.setString(1, forwardId); ps.setInt(2, ports.get(i).remotePort());
                ps.setInt(3, ports.get(i).localPort()); ps.setInt(4, i);
                ps.executeUpdate();
            } catch (SQLException e) { throw new RuntimeException(e); }
        }
    }

    private List<PortMapping> loadPorts(String forwardId) {
        List<PortMapping> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT remote_port,local_port FROM forward_ports WHERE forward_id=? ORDER BY ordinal")) {
            ps.setString(1, forwardId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new PortMapping(rs.getInt(1), rs.getInt(2)));
            }
        } catch (SQLException e) { throw new RuntimeException(e); }
        return out;
    }

    private Forward map(ResultSet rs) throws SQLException {
        String id = rs.getString("id");
        String groupId;
        try { groupId = rs.getString("group_id"); } catch (SQLException e) { groupId = null; }
        boolean useSub;
        try { useSub = rs.getInt("use_subprocess") == 1; } catch (SQLException e) { useSub = false; }
        List<PortMapping> ports = loadPorts(id);
        if (ports.isEmpty()) {
            int rp = rs.getInt("remote_port"); int lp = rs.getInt("local_port");
            if (rp > 0) ports = List.of(new PortMapping(rp, lp));
        }
        return new Forward(id, rs.getString("name"), rs.getString("cluster_id"),
                rs.getString("namespace"), Forward.TargetKind.valueOf(rs.getString("target_kind")),
                rs.getString("target_name"), ports, rs.getString("address"),
                rs.getInt("auto_start") == 1, rs.getInt("auto_restart") == 1, useSub,
                groupId, Instant.ofEpochMilli(rs.getLong("created_at")),
                Instant.ofEpochMilli(rs.getLong("updated_at")));
    }
}
