package com.upc.computer.modules.production;
import com.upc.computer.modules.observability.TeachingLog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.upc.computer.common.BusinessException;
import com.upc.computer.common.Result;
import com.upc.computer.modules.cache.ProductionReferenceCache;
import com.upc.computer.modules.security.TrainingIdentity;
import com.upc.computer.service.ProductionProcessService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
@ConditionalOnProperty(name = "mes.training.cache.enabled", havingValue = "true")
public class ProcessRouteQueryController {
    private final TrainingIdentity identity;
    private final ProductionProcessService service;
    private final ProductionReferenceCache cache;
    private final ObjectMapper json;
    private final String instance;

    public ProcessRouteQueryController(TrainingIdentity identity, ProductionProcessService service,
            ProductionReferenceCache cache, ObjectMapper json, @Value("${mes.instance-id:local}") String instance) {
        this.identity = identity;
        this.service = service;
        this.cache = cache;
        this.json = json;
        this.instance = instance;
    }

    @GetMapping("/production/process/routes/search")
    public ResponseEntity<Result<Object>> search(@RequestParam(defaultValue = "") String code,
            @RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "") String material)
            throws JsonProcessingException {
        var actor = identity.requireCurrent();
        if (!Set.of("ADMIN", "PLANNER").contains(actor.getRoleCode())) {
            throw new BusinessException(403, "仅计划员和管理员可查询工艺路线");
        }
        var filters = List.of(code, name, material);
        if (filters.stream().anyMatch(s -> s.length() > 128)) throw new BusinessException(400, "查询条件过长");
        String scope = actor.getUserId() + ":" + actor.getRoleCode();
        String query = "process-route-search:v1:" + json.writeValueAsString(filters);
        var type = json.getTypeFactory().constructType(new TypeReference<List<Map<String, Object>>>() {});
        long start = System.nanoTime();
        var read = cache.lookup(scope, query, type, () -> service.searchRoutes(code, name, material));
        double elapsed = Math.round((System.nanoTime() - start) / 1000.0) / 1000.0;
        TeachingLog.LOG.info("[MES][Memcached] 工艺路线 节点={} 缓存标识={} 状态={} {} 返回={}条 查询耗时={} ms",
                instance, read.keyId(), read.outcome(), switch (read.outcome()) {
                    case HIT -> "命中缓存";
                    case MISS -> "未命中，已回源并写入缓存";
                    case BYPASS -> "事务内绕过缓存";
                    case FALLBACK -> "缓存异常，已回源";
                    case PENDING -> "回源完成，等待事务提交后回填";
                }, read.value().size(), elapsed);
        var receipt = Map.of("outcome", read.outcome(), "keyId", read.keyId(), "node", instance,
                "count", read.value().size(), "durationMs", elapsed, "at", Instant.now().toEpochMilli());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Result.success(Map.of("routes", read.value(), "receipt", receipt)));
    }
}
