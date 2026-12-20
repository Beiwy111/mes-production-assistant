package com.upc.computer.modules.observability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.upc.computer.common.BusinessException;
import com.upc.computer.common.Result;
import com.upc.computer.modules.messaging.TrainingNotificationClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.time.Instant;
import java.util.*;

@RestController
@ConditionalOnProperty(prefix="mes.training", name={"metrics.enabled","notifications.enabled","events.enabled"}, havingValue="true")
public class PlanDeliveryController {
    private final TrainingOperations operations;
    private final TrainingNotificationClient notifications;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public PlanDeliveryController(TrainingOperations operations, TrainingNotificationClient notifications,
                                  JdbcTemplate db, ObjectMapper json) {
        this.operations = operations;
        this.notifications = notifications;
        this.db = db;
        this.json = json;
    }

    @PostMapping("/training/notifications/plan-open/{id}")
    public Result<Boolean> open(@PathVariable("id") long id) {
        notifications.openPlan(id);
        return Result.success(true);
    }

    @GetMapping("/training/operations/plan-deliveries")
    public Result<Map<String,Object>> deliveries(@RequestParam(value="planNo", defaultValue="") String planNo) {
        operations.requireAdmin();
        String key = planNo.trim();
        if (key.length() > 50) throw new BusinessException(400,"计划编号过长");
        var rows = db.query("""
                SELECT event_id, aggregate_id, trace_id, payload, status, attempt_count, created_at, published_at
                FROM mes_event_outbox WHERE event_type='production.plan.submitted'
                AND (?='' OR aggregate_id=?) ORDER BY created_at DESC, event_id DESC LIMIT 30
                """, (rs,n) -> {
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("eventId",rs.getString("event_id"));
            row.put("planNo",rs.getString("aggregate_id"));
            row.put("traceId",rs.getString("trace_id"));
            row.put("status",rs.getString("status"));
            row.put("retries",rs.getInt("attempt_count"));
            row.put("createdAt",rs.getTimestamp("created_at").getTime());
            var published = rs.getTimestamp("published_at");
            row.put("publishedAt",published == null ? null : published.getTime());
            try {
                var event = json.readTree(rs.getString("payload"));
                row.put("createdAt",Instant.parse(event.path("occurredAt").asText()).toEpochMilli());
                row.put("instance",event.path("data").path("instance").asText(""));
                row.put("request",event.path("data").path("request").asText(""));
            } catch (IOException | java.time.DateTimeException ignored) {
                // Older envelopes can still be traced by event ID and database timestamps.
            }
            return row;
        }, key, key);
        rows.sort(Comparator.comparingLong((Map<String,Object> row) -> (long)row.get("createdAt")).reversed());
        boolean available = true;
        try {
            var byId = new LinkedHashMap<String,Map<String,Object>>();
            for (var row : rows) byId.put((String)row.get("eventId"), row);
            for (var receipt : notifications.receipts(List.copyOf(byId.keySet()))) {
                var row = byId.get(receipt.get("eventId"));
                if (row != null && row.get("planNo").equals(receipt.get("planNo"))) {
                    for (String field : List.of("notificationId","receivedAt","openedAt"))
                        row.put(field,receipt.get(field));
                }
            }
        } catch (BusinessException unavailable) {
            available = false;
        }
        return Result.success(Map.of("events",rows, "receiptsAvailable",available));
    }
}
