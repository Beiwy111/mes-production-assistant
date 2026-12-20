package com.upc.computer.modules.integration;
import com.upc.computer.modules.observability.TeachingLog;
import com.upc.computer.common.Result;
import com.upc.training.contracts.InventoryQueryResult;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController
@ConditionalOnProperty(name="mes.training.integration.enabled",havingValue="true")
public class TrainingIntegrationController {
    private final TrainingIntegrationClient queries;
    public TrainingIntegrationController(TrainingIntegrationClient queries){this.queries=queries;}
    @GetMapping("/training/inventory-reference") public Result<InventoryQueryResult> inventory(@RequestParam(defaultValue="")String materialCode){
        long start=System.nanoTime();
        var result=queries.inventory(materialCode);
        TeachingLog.LOG.info("[MES][RMI] integration-service 库存参考返回成功 耗时={} ms",TeachingLog.ms(start));
        return Result.success(result);
    }
    @GetMapping("/training/work-order-trace") public Result<Map<String,Object>> trace(@RequestParam String workOrderNo){
        long start=System.nanoTime();
        var result=queries.trace(workOrderNo);
        TeachingLog.LOG.info("[MES][WebService] integration-service SOAP 工单追溯成功 耗时={} ms",TeachingLog.ms(start));
        return Result.success(result);
    }
}
