package com.upc.computer.controller;

import com.upc.computer.common.Result;
import com.upc.computer.config.CoreBusinessAccessInterceptor;
import com.upc.computer.dto.LoginResponse;
import com.upc.computer.service.*;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/warehouse/reconciliation")
public class WarehouseReconciliationController {
    private final WarehouseReconciliation inventory;
    private final WarehouseMaterialImpact impact;
    private final MesWorkflowService workflow;
    public WarehouseReconciliationController(WarehouseReconciliation inventory,WarehouseMaterialImpact impact,MesWorkflowService workflow){
        this.inventory=inventory;this.impact=impact;this.workflow=workflow;
    }
    @PostMapping("/options") public Result<?> options(){return Result.success(inventory.options());}
    @PostMapping("/list") public Result<?> list(@RequestBody WarehouseReconciliation.Filter filter){return Result.success(inventory.list(filter));}
    @PostMapping("/detail") public Result<?> detail(@RequestBody WarehouseReconciliation.Inspect input){return Result.success(inventory.detail(input));}
    @PostMapping("/count") public Result<?> count(@RequestBody WarehouseReconciliation.Count input,
            @RequestAttribute(CoreBusinessAccessInterceptor.SESSION_ATTRIBUTE) LoginResponse actor){return Result.success(inventory.count(input,actor));}
    @PostMapping("/materials/{id}/plans") public Result<?> plans(@PathVariable long id){return Result.success(impact.inspect(id));}
    public record Task(String taskId){}
    @PostMapping("/inbound-review") public Result<?> review(@RequestBody Task task){return Result.success(workflow.warehouseInboundReview(task.taskId()));}
    @ExceptionHandler({TransientDataAccessException.class,DuplicateKeyException.class})
    public Result<?> conflict(){return Result.fail(409,"库存或盘点记录正在变化，请刷新后核对");}
}
