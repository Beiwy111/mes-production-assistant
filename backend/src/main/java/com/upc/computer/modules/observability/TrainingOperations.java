package com.upc.computer.modules.observability;

import com.upc.computer.common.BusinessException;
import com.upc.computer.common.Result;
import com.upc.computer.modules.security.TrainingIdentity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@ConditionalOnProperty(name="mes.training.metrics.enabled", havingValue="true")
public class TrainingOperations {
    private final TrainingIdentity identity;
    private final OperationsSnapshot metrics;

    public TrainingOperations(TrainingIdentity identity, OperationsSnapshot metrics) {
        this.identity=identity;
        this.metrics=metrics;
    }

    void requireAdmin() {
        if (!"ADMIN".equalsIgnoreCase(identity.requireCurrent().getRoleCode()))
            throw new BusinessException(403,"仅管理员可查看运行指标");
    }

    @GetMapping("/training/operations")
    public Result<Map<String,Object>> operations() {
        requireAdmin();
        var snapshot=metrics.collect();
        TeachingLog.LOG.info("[MES][运行监控] 节点={} 主库={} 从库检查={} RabbitMQ={} 缓存={} WebSocket已认证={}",
                snapshot.get("instanceId"),snapshot.get("primaryServerId"),snapshot.get("replica"),
                snapshot.get("broker"),snapshot.get("cache"),snapshot.get("authenticatedWebsockets"));
        return Result.success(snapshot);
    }
}
