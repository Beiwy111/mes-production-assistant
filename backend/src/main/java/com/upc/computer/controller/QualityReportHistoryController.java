package com.upc.computer.controller;

import com.upc.computer.common.Result;
import com.upc.computer.service.QualityReportHistoryService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.Map;

@RestController
@RequestMapping("/quality/reports/history")
public class QualityReportHistoryController {
    private final QualityReportHistoryService history;

    public QualityReportHistoryController(QualityReportHistoryService history) {
        this.history = history;
    }

    @GetMapping("/catalog")
    public ResponseEntity<Result<QualityReportHistoryService.Catalog>> catalog(@RequestParam String category) {
        return response(history.catalog(category));
    }

    @GetMapping("/inspection")
    public ResponseEntity<Result<Map<String,Object>>> inspection(@RequestParam String category, @RequestParam long inspectionId) {
        return response(history.inspection(category, inspectionId));
    }

    private static <T> ResponseEntity<Result<T>> response(QualityReportHistoryService.Read<T> result) {
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (result.serverId() != null) response.header("X-MES-DB-Server-Id", result.serverId().toString());
        return response.body(Result.success(result.data()));
    }
}
