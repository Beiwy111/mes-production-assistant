package com.upc.computer.training.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.upc.computer.common.BusinessException;
import com.upc.computer.common.Result;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

@RestController
@ConditionalOnProperty(name="mes.training.monitoring.enabled", havingValue="true")
public class OperationsHistoryController {
    private final TrainingOperations admin;
    private final OperationsSnapshot metrics;
    private final URI monitor;
    private final String bearer;
    private final ObjectMapper json;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    public OperationsHistoryController(TrainingOperations admin, OperationsSnapshot metrics, ObjectMapper json,
            @Value("${mes.training.monitoring.url}") URI monitor, @Value("${mes.training.monitoring.token}") String token) {
        if (!token.matches("[A-Za-z0-9_-]{32,256}") || !"http".equals(monitor.getScheme()) ||
                !Set.of("127.0.0.1","operations-monitor").contains(monitor.getHost()) ||
                monitor.getPort()<1 || monitor.getUserInfo()!=null || !monitor.getPath().isEmpty() ||
                monitor.getQuery()!=null || monitor.getFragment()!=null)
            throw new IllegalArgumentException("Use the private training monitor endpoint and credential");
        this.admin=admin; this.metrics=metrics; this.json=json; this.monitor=monitor; this.bearer="Bearer "+token;
    }

    @GetMapping("/ai-internal/training-operations/sample")
    public ResponseEntity<?> sample(@RequestHeader(value="Authorization",defaultValue="") String authorization) {
        if (!MessageDigest.isEqual(bearer.getBytes(StandardCharsets.UTF_8),authorization.getBytes(StandardCharsets.UTF_8)))
            return ResponseEntity.status(401).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(metrics.collect());
    }

    @GetMapping("/training/operations/{view:history|alerts|logs}")
    public Result<JsonNode> read(@PathVariable String view, @RequestParam MultiValueMap<String,String> params) {
        admin.requireAdmin();
        return Result.success(fetch("/"+view,params));
    }

    @GetMapping("/training/operations/alerts/{id}")
    public Result<JsonNode> incident(@PathVariable long id, @RequestParam MultiValueMap<String,String> params) {
        admin.requireAdmin();
        if(id<1) throw new BusinessException(400,"告警编号无效");
        return Result.success(fetch("/alerts/"+id,params));
    }

    private JsonNode fetch(String path, MultiValueMap<String,String> params) {
        var url=UriComponentsBuilder.fromUri(monitor).path(path);
        if(params!=null) {
            for(var p:params.entrySet()) {
                if(!Set.of("node","hours","status","traceId","eventId","limit","before").contains(p.getKey())
                        || p.getValue().size()!=1 || p.getValue().get(0).length()>128)
                    throw new BusinessException(400,"监控查询条件无效");
                url.queryParam(p.getKey(),p.getValue().get(0));
            }
        }
        var request=HttpRequest.newBuilder(url.build().encode().toUri()).timeout(Duration.ofSeconds(4))
                .header("Authorization",bearer).GET().build();
        try {
            var response=client.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(var body=response.body()){
                if(response.statusCode()==400) throw new BusinessException(400,"监控查询条件无效");
                if(response.statusCode()==404) throw new BusinessException(404,"告警记录不存在");
                if(response.statusCode()!=200) throw new BusinessException(503,"监控历史服务暂不可用");
                byte[] bytes=body.readNBytes(2_000_001);
                if(bytes.length>2_000_000) throw new BusinessException(503,"监控响应超出范围，请缩短查询时段");
                return json.readTree(bytes);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new BusinessException(503,"监控查询已中断");
        } catch (java.io.IOException unavailable) { throw new BusinessException(503,"监控历史服务暂不可用"); }
    }
}
