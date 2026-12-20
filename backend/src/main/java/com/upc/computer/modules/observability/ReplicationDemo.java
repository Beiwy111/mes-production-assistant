package com.upc.computer.modules.observability;

import com.upc.computer.common.BusinessException;
import com.upc.computer.common.Result;
import com.upc.computer.modules.replication.ReplicaHealth;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/training/operations/replication-demo")
@ConditionalOnProperty(name = {"mes.training.metrics.enabled", "mes.training.datasource.enabled"}, havingValue = "true")
public class ReplicationDemo {
    private static final String INSERT =
            "INSERT INTO mes_replication_demo (probe_id, quantity, written_utc, edit_key) VALUES (?, ?, UTC_TIMESTAMP(3), ?)";
    private static final String UPDATE =
            "UPDATE mes_replication_demo SET quantity = ?, written_utc = UTC_TIMESTAMP(3) WHERE probe_id = ? AND edit_key = ? AND quantity = ?";
    private static final String DELETE =
            "DELETE FROM mes_replication_demo WHERE probe_id = ? AND edit_key = ? AND quantity = ?";
    private static final String SELECT =
            "SELECT id, quantity FROM mes_replication_demo WHERE probe_id = ?";

    // Use the two physical pools directly. A read-router fallback would invalidate the demo.
    private final JdbcTemplate primary;
    private final JdbcTemplate replica;
    private final TrainingOperations access;
    private final ReplicaHealth health;

    public ReplicationDemo(TrainingOperations access, @Qualifier("trainingPrimary") DataSource primary,
                           @Qualifier("trainingReplica") DataSource replica, ReplicaHealth health) {
        this.access = access;
        this.health = health;
        this.primary = new JdbcTemplate(primary);
        this.replica = new JdbcTemplate(replica);
        this.primary.setQueryTimeout(3);
        this.replica.setQueryTimeout(2);
    }

    public record Entry(long id, String probeId, String writtenAt, Integer quantity) {}
    public record Sample(long serverId, boolean readOnly, List<Entry> rows) {}
    public record Comparison(Sample primary, Sample replica, boolean caughtUp) {}
    public record Edit(String probeId, String editKey, Integer expected, Integer quantity) {}
    public record Execution(String sql, List<Object> parameters, long serverId, String executedAt,
                            double durationMs, int rowCount, Long id, Integer quantity) {}
    public record Receipt(String probeId, String editKey, Sample primary, Execution execution) {}

    @PostMapping
    public Result<Receipt> write(@RequestParam(defaultValue = "10") int quantity) {
        access.requireAdmin();
        requireQuantity(quantity);
        String probe = randomKey();
        String key = randomKey();
        return mutate(probe, key, INSERT, probe, quantity, key);
    }

    @PostMapping("/update")
    public Result<Receipt> update(@RequestBody Edit edit) {
        access.requireAdmin();
        validate(edit);
        requireQuantity(edit.quantity());
        if (edit.expected().equals(edit.quantity())) throw new BusinessException(400, "请设置新的数量");
        return mutate(edit.probeId(), edit.editKey(), UPDATE, edit.quantity(), edit.probeId(), edit.editKey(), edit.expected());
    }

    @PostMapping("/delete")
    public Result<Receipt> delete(@RequestBody Edit edit) {
        access.requireAdmin();
        validate(edit);
        return mutate(edit.probeId(), edit.editKey(), DELETE, edit.probeId(), edit.editKey(), edit.expected());
    }

    private static String randomKey() { return UUID.randomUUID().toString().replace("-", ""); }

    private static void requireQuantity(Integer value) {
        if (value == null || value < 1 || value > 9999) throw new BusinessException(400, "验证数量应为 1 到 9999");
    }

    private static void requireKey(String value) {
        if (value == null || !value.matches("[0-9a-f]{32}")) throw new BusinessException(400, "验证编号或凭证无效");
    }

    private static void validate(Edit edit) {
        requireKey(edit.probeId());
        requireKey(edit.editKey());
        requireQuantity(edit.expected());
    }

    private Result<Receipt> mutate(String probe, String key, String sql, Object... args) {
        try {
            Execution execution = primary.execute((ConnectionCallback<Execution>) connection ->
                    run(connection, sql, key, args));
            if (execution.rowCount() != 1) {
                throw new BusinessException(409, "记录已变化或不属于本轮验证，请重新核对");
            }
            return Result.success(new Receipt(probe, key, sample(primary, probe), execution));
        } catch (DataAccessException failure) {
            throw new BusinessException(503, "无法确认主库操作，请刷新同步验证记录核对");
        }
    }

    @GetMapping("/read")
    public Result<Execution> read(@RequestParam String probe) {
        access.requireAdmin();
        requireKey(probe);
        try {
            return Result.success(replica.execute((ConnectionCallback<Execution>) connection ->
                    run(connection, SELECT, null, probe)));
        } catch (DataAccessException failure) {
            throw new BusinessException(503, "从库查询失败，未切换到主库");
        }
    }

    // Measure only statement execution and result retrieval, not connection acquisition or replication.
    private Execution run(Connection connection, String sql, String key, Object... args) throws SQLException {
        long server;
        try (var meta = connection.createStatement()) {
            meta.setQueryTimeout(2);
            try (var result = meta.executeQuery("SELECT @@server_id, @@global.read_only")) {
                if (!result.next() || result.getBoolean(2) != (key == null))
                    throw new BusinessException(503, "数据库读写角色与配置不符");
                server = result.getLong(1);
            }
        }
        try (var statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(3);
            var params = new java.util.ArrayList<>();
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
                params.add(args[i].equals(key) ? "（隐藏凭证）" : args[i]);
            }
            String at = Instant.now().toString();
            long start = System.nanoTime();
            int count;
            Long id = null;
            Integer quantity = null;
            if (key == null) {
                try (var result = statement.executeQuery()) {
                    count = result.next() ? 1 : 0;
                    if (count == 1) {
                        id = result.getLong(1);
                        quantity = result.getObject(2, Integer.class);
                    }
                }
            } else {
                count = statement.executeUpdate();
            }
            double ms = Math.round((System.nanoTime() - start) / 1000.0) / 1000.0;
            TeachingLog.LOG.info("[MES][读写分离] {} 数据库={} 执行时间={} {}={} SQL耗时={} ms SQL={}",
                    key == null ? "从库查询" : "主库写操作", server, at, key == null ? "返回行数" : "影响行数",
                    count, ms, sql);
            return new Execution(sql, params, server, at, ms, count, id, quantity);
        }
    }

    @GetMapping
    public Result<Comparison> compare(@RequestParam(defaultValue = "") String probe) {
        access.requireAdmin();
        if (!probe.isEmpty()) requireKey(probe);
        long start = System.nanoTime();
        Sample source;
        try {
            source = sample(primary, probe);
        } catch (DataAccessException failure) {
            throw new BusinessException(503, "无法读取主库验证表，请检查实训库和迁移脚本 007、008");
        }
        // Absence alone cannot prove a delete replicated: the replica may not have seen the insert yet.
        var observation = health.inspect();
        boolean caughtUp = observation.caughtUp();
        Sample copy;
        try {
            copy = sample(replica, probe);
        } catch (DataAccessException unavailable) {
            copy = null;
        }
        TeachingLog.LOG.info("[MES][主从同步] 主库={} 只读={} -> 从库={} 只读={} GTID={} {} 样本核对={} 检查耗时={} ms",
                source.serverId(), source.readOnly(), copy == null ? "不可用" : copy.serverId(),
                copy == null ? "未知" : copy.readOnly(), observation.state(), caughtUp ? "已追平" : "未确认追平",
                copy == null ? "不可用" : source.rows().equals(copy.rows()) ? "一致" : "不一致", TeachingLog.ms(start));
        return Result.success(new Comparison(source, copy, caughtUp));
    }

    // Pin the requested row even when several presenters click at the same time.
    private Sample sample(JdbcTemplate db, String probe) {
        return db.query("""
                SELECT @@server_id, @@global.read_only, d.id, d.probe_id,
                       DATE_FORMAT(d.written_utc, '%Y-%m-%dT%H:%i:%s.%fZ'), d.quantity
                  FROM (SELECT 1) AS server_info
                  LEFT JOIN (
                    (SELECT id, probe_id, written_utc, quantity FROM mes_replication_demo ORDER BY id DESC LIMIT 3)
                    UNION DISTINCT
                    (SELECT id, probe_id, written_utc, quantity FROM mes_replication_demo WHERE probe_id = ?)
                  ) AS d ON TRUE
                 ORDER BY (d.probe_id = ?) DESC, d.id DESC LIMIT 3
                """, rs -> {
            if (!rs.next()) throw new IllegalStateException("Missing database identity");
            long server = rs.getLong(1);
            boolean readOnly = rs.getBoolean(2);
            var rows = new java.util.ArrayList<Entry>();
            do {
                if (rs.getString(4) != null) {
                    rows.add(new Entry(rs.getLong(3), rs.getString(4), rs.getString(5), rs.getObject(6, Integer.class)));
                }
            } while (rs.next());
            return new Sample(server, readOnly, rows);
        }, probe, probe);
    }
}
