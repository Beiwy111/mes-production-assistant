package com.upc.computer.modules.replication;
import com.upc.computer.modules.observability.TeachingLog;

import com.upc.computer.common.BusinessException;
import com.upc.computer.common.Result;
import com.upc.computer.modules.security.TrainingIdentity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

@RestController
@ConditionalOnProperty(name = "mes.training.datasource.enabled", havingValue = "true")
public class TrainingHistoryController {
    private final TrainingIdentity identity;
    private final TrainingHistory history;

    public TrainingHistoryController(TrainingIdentity identity, TrainingHistory history) {
        this.identity = identity;
        this.history = history;
    }

    @GetMapping("/training/history/{kind}")
    public ResponseEntity<Result<Map<String, Object>>> history(@PathVariable String kind) {
        long start = System.nanoTime();
        var actor = identity.requireCurrent();
        long verified = System.nanoTime();
        String role = actor.getRoleCode().toUpperCase(Locale.ROOT);
        Set<String> roles = switch (kind) {
            case "production" -> Set.of("ADMIN", "MANAGER", "PLANNER", "OPERATOR");
            case "quality" -> Set.of("ADMIN", "MANAGER", "PLANNER", "QC");
            case "inventory" -> Set.of("ADMIN", "WAREHOUSE", "PLANNER", "MANAGER");
            default -> Set.of();
        };
        if (!roles.contains(role)) throw new BusinessException(403, "当前角色无权查询该历史记录");

        // Report the server sampled in the same read transaction, including fallback to primary.
        var data = history.history(kind, role, actor.getUserId());
        long finished = System.nanoTime();
        TeachingLog.LOG.info("[MES][读写分离] {} SELECT 实际路由={} 数据库={} 返回={}条 读事务耗时={} ms",
                switch (kind) {case "inventory" -> "库存流水"; case "production" -> "生产报工"; default -> "质检历史";},
                "replica".equals(data.get("route")) ? "从库" : "主库", data.get("serverId"),
                ((java.util.List<?>)data.get("rows")).size(), Math.round((finished-verified)/1000.0)/1000.0);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Server-Timing", String.format(Locale.ROOT, "session;dur=%.3f, history;dur=%.3f",
                        (verified-start)/1e6, (finished-verified)/1e6))
                .header("X-MES-DB-Server-Id", data.get("serverId").toString())
                .body(Result.success(data));
    }
}
