package com.upc.computer.controller;

import com.upc.computer.common.Result;
import com.upc.computer.config.CoreBusinessAccessInterceptor;
import com.upc.computer.dto.LoginResponse;
import com.upc.computer.service.DispatchExceptionService;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/mes/manager/dispatch-exceptions")
public class DispatchExceptionController {
    private final DispatchExceptionService service;
    public DispatchExceptionController(DispatchExceptionService service){this.service=service;}

    @PostMapping("/list") public Result<?> list(){return Result.success(service.list());}
    @PostMapping("/{no}/detail") public Result<?> detail(@PathVariable String no){return Result.success(service.detail(no));}
    @PostMapping("/{no}/remind")
    public Result<?> remind(@PathVariable String no,@RequestBody DispatchExceptionService.Command command,
                            @RequestAttribute(CoreBusinessAccessInterceptor.SESSION_ATTRIBUTE) LoginResponse actor) {
        return Result.success(service.apply(no,command,false,actor));
    }
    @PostMapping("/{no}/adjust")
    public Result<?> adjust(@PathVariable String no,@RequestBody DispatchExceptionService.Command command,
                            @RequestAttribute(CoreBusinessAccessInterceptor.SESSION_ATTRIBUTE) LoginResponse actor) {
        return Result.success(service.apply(no,command,true,actor));
    }
    @ExceptionHandler(TransientDataAccessException.class)
    public Result<?> conflict(){return Result.fail(409,"派工资源正在被其他操作更新，请刷新后重试");}
}
