package com.upc.computer.modules.traceability;

import com.upc.computer.assistant.v2.security.GraphExportAccess;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/** Internal, allow-listed projection source. Event payloads never supply graph facts. */
@RestController
@RequestMapping("/ai-internal/training-graph")
@ConditionalOnProperty(name = "mes.training.graph.auto-sync.enabled", havingValue = "true")
public class TrainingGraphSyncController {
    private final GraphExportAccess access;
    private final TrainingGraphSource source;
    private final NamedParameterJdbcTemplate db;
    private final List<Long> allowed;

    public TrainingGraphSyncController(GraphExportAccess access, TrainingGraphSource source, NamedParameterJdbcTemplate db,
                                      @Value("${assistant.v2.graph-export.allowed-order-ids}") String ids) {
        this.access = access;
        this.source = source;
        this.db = db;
        this.allowed = Arrays.stream(ids.split(",")).map(String::trim).map(Long::valueOf).distinct().toList();
    }

    @GetMapping("/snapshot/{order}")
    public ResponseEntity<?> snapshot(@PathVariable String order, @RequestHeader("Authorization") String authorization,
                                      @RequestHeader(value="If-None-Match", required=false) String previous) {
        var packet = source.export(access.requireOrder(authorization, order));
        GraphSourceVerifier.requireWithinLimit(packet);
        if (!packet.complete()) return ResponseEntity.status(409).build();
        String hash = GraphSourceVerifier.fingerprint(packet);
        if (("\"" + hash + "\"").equals(previous)) return ResponseEntity.status(304).eTag(hash).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).eTag(hash)
                .body(Map.of("fingerprint", hash, "export", packet));
    }

    public record EventRef(String type, String reference) {}

    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public ResponseEntity<Void> denied(org.springframework.web.server.ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).build();
    }

    @PostMapping("/targets")
    public ResponseEntity<List<Long>> targets(@RequestBody EventRef event, @RequestHeader("Authorization") String authorization) {
        access.requireCredential(authorization);
        if (event == null || event.type() == null || event.reference() == null || event.reference().isBlank()
                || event.reference().length() > 100) return ResponseEntity.badRequest().build();
        if (event.type().equals("production.plan.submitted")) {
            return ResponseEntity.ok(db.queryForList("""
                    SELECT p.source_order_id FROM production_plan p WHERE p.plan_no=:ref AND p.source_order_id IN (:allowed)
                    UNION SELECT oi.order_id FROM production_plan p JOIN production_plan_item pi ON pi.plan_id=p.plan_id
                    JOIN customer_order_item oi ON oi.order_item_id=pi.order_item_id
                    WHERE p.plan_no=:ref AND oi.order_id IN (:allowed) ORDER BY 1
                    """, Map.of("ref", event.reference(), "allowed", allowed), Long.class));
        }
        String selection = switch (event.type()) {
            case "production.dispatch.created", "production.dispatch.reassigned" -> "JOIN dispatch_task d ON d.work_order_id=w.work_order_id WHERE d.dispatch_no=:ref";
            case "production.reported" -> "JOIN work_report r ON r.work_order_id=w.work_order_id WHERE r.report_no=:ref";
            case "quality.inspection.submitted", "quality.inspection.changed", "quality.inspection.passed", "warehouse.inbound.confirmed" ->
                    "JOIN quality_inspection q ON q.work_order_id=w.work_order_id WHERE q.inspection_no=:ref";
            default -> null;
        };
        if (selection == null) return ResponseEntity.ok(List.of());
        String sql = "SELECT DISTINCT oi.order_id FROM work_order w JOIN production_plan_item pi ON pi.plan_item_id=w.plan_item_id AND pi.plan_id=w.plan_id "
                   + "JOIN customer_order_item oi ON oi.order_item_id=pi.order_item_id " + selection + " AND oi.order_id IN (:allowed) ORDER BY oi.order_id";
        return ResponseEntity.ok(db.queryForList(sql, Map.of("ref", event.reference(), "allowed", allowed), Long.class));
    }
}
