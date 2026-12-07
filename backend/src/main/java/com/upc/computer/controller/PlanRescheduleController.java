package com.upc.computer.controller;

import com.upc.computer.common.Result;
import com.upc.computer.config.CoreBusinessAccessInterceptor;
import com.upc.computer.dto.LoginResponse;
import com.upc.computer.service.PlanRescheduleService;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/mes/planner/reschedule/{planNo}")
public class PlanRescheduleController {
    private final PlanRescheduleService service;
    public PlanRescheduleController(PlanRescheduleService service){this.service=service;}

    @PostMapping("/options")
    public Result<?> options(@PathVariable String planNo){return Result.success(service.options(planNo));}
    @PostMapping("/preview")
    public Result<?> preview(@PathVariable String planNo,@RequestBody PlanRescheduleService.Scenario input){
        return Result.success(service.preview(planNo,input));
    }
    @PostMapping("/confirm")
    public Result<?> confirm(@PathVariable String planNo,@RequestBody PlanRescheduleService.Confirmation input,
            @RequestAttribute(CoreBusinessAccessInterceptor.SESSION_ATTRIBUTE) LoginResponse actor){
        return Result.success(service.confirm(planNo,input,actor));
    }
    @ExceptionHandler({TransientDataAccessException.class,DuplicateKeyException.class})
    public Result<?> contention(){return Result.fail(409,"计划或资源正在被其他操作更新，请重新预览");}
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<?> invalid(){return Result.fail(400,"请核对异常类型、数量及日期格式");}
}
