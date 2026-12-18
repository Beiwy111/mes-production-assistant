package com.upc.computer.modules.replication;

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
        var actor = identity.requireCurrent();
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
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-MES-DB-Server-Id", data.get("serverId").toString())
                .body(Result.success(data));
    }
}
