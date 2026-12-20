package com.upc.computer.modules.quality;
import com.upc.computer.modules.observability.TeachingLog;
import com.upc.computer.common.BusinessException;
import com.upc.computer.modules.security.TrainingIdentity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController @ConditionalOnProperty(name="mes.training.exports.enabled",havingValue="true")
public class QualityExcelController {
    private final TrainingIdentity identity;private final QualityExcelExporter exporter;
    public QualityExcelController(TrainingIdentity identity,QualityExcelExporter exporter){this.identity=identity;this.exporter=exporter;}
    @GetMapping("/training/quality/export") public ResponseEntity<byte[]> export(@RequestParam long inspectionId){
        var actor=identity.requireCurrent();if(!Set.of("ADMIN","MANAGER","QC").contains(actor.getRoleCode().toUpperCase(Locale.ROOT)))throw new BusinessException(403,"当前角色无权导出质检记录");
        long start=System.nanoTime();
        byte[] file=exporter.export(inspectionId);
        TeachingLog.LOG.info("[MES][Apache POI] 已生成质检 Excel 大小={}字节 耗时={} ms",file.length,TeachingLog.ms(start));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")).header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=inspection-"+inspectionId+".xlsx").cacheControl(CacheControl.noStore()).body(file);
    }
}
