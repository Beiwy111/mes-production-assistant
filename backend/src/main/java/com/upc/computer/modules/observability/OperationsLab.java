package com.upc.computer.modules.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.upc.computer.common.BusinessException;
import com.upc.computer.common.Result;
import com.upc.computer.modules.cache.ReferenceCacheBackend;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;

@RestController
@RequestMapping("/training/operations/lab")
@ConditionalOnProperty(name="mes.training.metrics.enabled", havingValue="true")
public class OperationsLab {
    private final TrainingOperations access;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ObjectProvider<ReferenceCacheBackend> cache;

    public OperationsLab(TrainingOperations access, JdbcTemplate db, ObjectMapper json,
                         ObjectProvider<ReferenceCacheBackend> cache) {
        this.access = access;
        this.db = db;
        this.json = json;
        this.cache = cache;
    }

    @GetMapping("/host")
    public Result<JsonNode> host() {
        access.requireAdmin();
        try {
            return Result.success(json.readTree(Path.of("/run/mes-monitor/sample.json").toFile()));
        } catch (IOException unavailable) {
            throw new BusinessException(503, "宿主机采样暂不可用");
        }
    }

    @GetMapping("/events")
    public Result<List<Map<String,Object>>> events() {
        access.requireAdmin();
        return Result.success(db.query("""
                SELECT event_id,event_type,aggregate_id,trace_id,status,attempt_count,
                       UNIX_TIMESTAMP(created_at)*1000,UNIX_TIMESTAMP(published_at)*1000,payload
                FROM mes_event_outbox
                WHERE event_type LIKE 'production.%' OR event_type LIKE 'quality.%' OR event_type LIKE 'warehouse.%'
                ORDER BY created_at DESC,event_id LIMIT 60
                """, (rs,i) -> {
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("eventId", rs.getString(1));
            row.put("eventType", rs.getString(2));
            row.put("aggregateId", rs.getString(3));
            row.put("traceId", rs.getString(4));
            row.put("status", rs.getString(5));
            row.put("attempts", rs.getInt(6));
            row.put("created", rs.getLong(7));
            row.put("published", rs.getObject(8));
            // Only expose the envelope. Recipients and arbitrary business fields stay private.
            try {
                var payload = json.readTree(rs.getString(9));
                var safe = json.createObjectNode();
                for (var name : List.of("eventId","eventType","aggregateId","traceId","schemaVersion","occurredAt")) {
                    if (payload.path(name).isValueNode()) safe.set(name,payload.get(name));
                }
                row.put("envelope",json.writerWithDefaultPrettyPrinter().writeValueAsString(safe));
            } catch (IOException malformed) {
                row.put("envelope",null);
            }
            return row;
        }));
    }

    @GetMapping("/choices")
    public Result<Map<String,Object>> choices() {
        access.requireAdmin();
        return Result.success(Map.of(
            "materials", db.queryForList("""
                SELECT DISTINCT m.material_code AS code, m.material_name AS name
                FROM inventory i JOIN material m ON i.material_id=m.material_id
                ORDER BY code LIMIT 120"""),
            "orders", db.queryForList("""
                SELECT w.work_order_no FROM work_order w
                ORDER BY EXISTS (SELECT 1 FROM work_report r WHERE r.work_order_id=w.work_order_id) DESC,
                         w.work_order_id DESC LIMIT 80""",String.class)));
    }

    private record Read(boolean hit, int quantity) {}
    private Read read(ReferenceCacheBackend backend, String key, String probe) throws IOException {
        long start = System.nanoTime();
        var value = backend.get(key);
        if (value != null) {
            int cached=Integer.parseInt(new String(value,StandardCharsets.US_ASCII));
            TeachingLog.LOG.info("[MES][Memcached] 更新验证 HIT 数量={} 耗时={} ms",cached,TeachingLog.ms(start));
            return new Read(true,cached);
        }
        int qty = db.queryForObject("SELECT quantity FROM mes_replication_demo WHERE probe_id=?", Integer.class, probe);
        backend.set(key,Integer.toString(qty).getBytes(StandardCharsets.US_ASCII),30);
        TeachingLog.LOG.info("[MES][Memcached] 更新验证 MISS 回源并回填 数量={} 耗时={} ms",qty,TeachingLog.ms(start));
        return new Read(false,qty);
    }

    // Reuse the isolated demonstration table. No work order update and no committed demo row.
    @PostMapping("/cache-change")
    @Transactional
    public Result<Map<String,Object>> change(@RequestParam int quantity) {
        access.requireAdmin();
        TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        if (quantity<1 || quantity>9999) throw new BusinessException(400,"数量范围 1 至 9999");
        var backend=cache.getIfAvailable();
        if (backend==null) throw new BusinessException(503,"未启用缓存");
        var order=db.queryForList("""
                SELECT work_order_no AS code, planned_quantity AS qty FROM work_order
                WHERE planned_quantity BETWEEN 1 AND 9999 AND planned_quantity=FLOOR(planned_quantity)
                  AND planned_quantity<>? ORDER BY work_order_id DESC LIMIT 1""",quantity);
        if(order.isEmpty()) throw new BusinessException(409,"没有可用的工单样本");
        String probe=UUID.randomUUID().toString().replace("-","");
        String key="mes:monitor:order:"+probe;
        db.update("INSERT INTO mes_replication_demo(probe_id,quantity,written_utc) VALUES(?,?,UTC_TIMESTAMP(3))",
                probe,order.get(0).get("qty"));
        try {
            try {
                var first=read(backend,key,probe);
                var warm=read(backend,key,probe);
                db.update("UPDATE mes_replication_demo SET quantity=? WHERE probe_id=?",quantity,probe);
                backend.delete(key);
                TeachingLog.LOG.info("[MES][Memcached] 已修改演示数量并失效旧键 演示事务将回滚");
                var after=read(backend,key,probe);
                var finalRead=read(backend,key,probe);
                return Result.success(Map.of("order",order.get(0).get("code"),"reads",List.of(first,warm,after,finalRead),
                        "quantity",quantity,"revision",db.queryForObject(
                        "SELECT revision FROM mes_reference_revision WHERE ref_key='production-reference'",Long.class)));
            } finally {
                backend.delete(key);
            }
        } catch(IOException | NumberFormatException failed) {
            throw new BusinessException(503,"缓存读写失败");
        }
    }
}
