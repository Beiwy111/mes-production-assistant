package com.upc.computer.controller;

import com.upc.computer.common.Result;
import com.upc.computer.service.QualityExceptionQuery;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/mes/quality/exceptions")
public class QualityExceptionController {
    private final QualityExceptionQuery query;
    public QualityExceptionController(QualityExceptionQuery query){this.query=query;}
    @PostMapping("/options") public Result<?> options(){return Result.success(query.options());}
    @PostMapping("/trend") public Result<?> trend(@RequestBody QualityExceptionQuery.Filter filter){return Result.success(query.trend(filter));}
    public record Lookup(String inspectionNo) {}
    @PostMapping("/find") public Result<?> find(@RequestBody Lookup body){return Result.success(query.find(body.inspectionNo()));}
    @PostMapping("/{id}/detail") public Result<?> detail(@PathVariable long id){return Result.success(query.detail(id));}
}
