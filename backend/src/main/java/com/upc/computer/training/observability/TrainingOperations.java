package com.upc.computer.training.observability;

import com.upc.computer.common.BusinessException;
import com.upc.computer.common.Result;
import com.upc.computer.training.security.TrainingIdentity;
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
        return Result.success(metrics.collect());
    }
}
