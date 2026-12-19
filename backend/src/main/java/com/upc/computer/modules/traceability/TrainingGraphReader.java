package com.upc.computer.modules.traceability;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.upc.computer.assistant.v2.tools.graphexport.GraphExport;
import com.upc.computer.common.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** Fixed Cypher read adapter for the existing BusinessNode/GraphRelease model. */
@Component @ConditionalOnProperty(name="mes.training.graph.enabled",havingValue="true")
public class TrainingGraphReader {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(TrainingGraphReader.class);
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofMillis(900)).build();
    private final ObjectMapper json=new ObjectMapper();private final URI endpoint;private final String authorization;
    @Value("${mes.training.graph.auto-sync.enabled:false}") private boolean automatic;
    public TrainingGraphReader(@Value("${mes.training.graph.url}")String url,@Value("${mes.training.graph.password}")String password){
        endpoint=URI.create(url+"/db/neo4j/tx/commit");if(!Set.of("http://neo4j:7474","http://127.0.0.1:28474").contains(url)||password.length()<32)throw new IllegalArgumentException("Dedicated training graph required");
        authorization="Basic "+Base64.getEncoder().encodeToString(("neo4j:"+password).getBytes(StandardCharsets.UTF_8));
    }
    public Map<String,Object> read(GraphExport sql){
        GraphSourceVerifier.requireWithinLimit(sql);
        try{
            if (!automatic) requireReadonly();
            String active = automatic
                    ? "MATCH (h:TrainingGraphHead {project:'mes-training-20261130',scope_order_id:$order}) MATCH (g:GraphRelease {id:h.generation,scope_order_id:$order,domain:'business_reference',status:'READY'}) RETURN properties(g)"
                    : "MATCH (g:GraphRelease {scope_order_id:$order,domain:'business_reference',status:'READY',training_project:'mes-training-20261130'}) RETURN properties(g) ORDER BY g.training_published_at DESC LIMIT 1";
            var release=readQuery(active,Map.of("order",sql.scope().get("orderPk")));
            if(release.isEmpty())throw new BusinessException(409,automatic ? "该订单的关系正在等待首次同步" : "该样本尚未发布图谱快照");var metadata=release.get(0);String generation=metadata.path("id").asText(),fingerprint=GraphSourceVerifier.fingerprint(sql);
            if(!fingerprint.equals(metadata.path("training_source_hash").asText()))throw new BusinessException(409,automatic ? "业务已提交，关系正在同步，请稍后核对" : "业务数据已变化，请重新发布图谱快照");
            var parameters=Map.<String,Object>of("order",sql.scope().get("orderPk"),"g",generation);
            var nodes=readQuery("MATCH (n:BusinessNode {graph_release:$g,scope_order_id:$order,domain:'business_reference'}) RETURN properties(n) ORDER BY n.id LIMIT "+GraphSourceVerifier.PROBE_LIMIT,parameters);
            var edges=readQuery("MATCH (s:BusinessNode {graph_release:$g,scope_order_id:$order,domain:'business_reference'})-[e {graph_release:$g,scope_order_id:$order,domain:'business_reference'}]->(t:BusinessNode {graph_release:$g,scope_order_id:$order,domain:'business_reference'}) RETURN {id:e.id,source:s.id,target:t.id,type:type(e),source_table:e.source_table,source_id:e.source_id,reliability:e.reliability} ORDER BY e.id LIMIT "+GraphSourceVerifier.PROBE_LIMIT,parameters);
            GraphSourceVerifier.verify(sql,nodes,edges);if (!automatic) requireReadonly();
            var result=new LinkedHashMap<String,Object>(Map.of("generation",generation,"sourceHash",fingerprint,"publishedAt",metadata.path("training_published_at").asText(),"sqlMatched",true,"readOnly",true,"nodes",sql.nodes(),"edges",sql.edges(),"missingLinks",sql.missingLinks(),"nodeCount",nodes.size(),"edgeCount",edges.size()));
            result.put("syncMode",automatic ? "AUTOMATIC" : "MANUAL");
            return result;
        }catch(BusinessException expected){throw expected;}catch(IllegalStateException inconsistent){throw new BusinessException(409,"图谱来源核对失败，请重新发布快照");}catch(Exception unavailable){LOG.warn("Training graph read unavailable: {}",unavailable.getClass().getSimpleName());throw new BusinessException(503,"图谱暂不可用，生产业务可继续使用");}
    }
    private void requireReadonly()throws Exception{var rows=readQuery("SHOW DATABASE neo4j YIELD access RETURN access",Map.of());if(rows.size()!=1||!"read-only".equals(rows.get(0).asText()))throw new BusinessException(503,"图谱维护中，生产业务可继续使用");}
    // Only fixed, read-only Cypher statements reach this path. A cold plan can
    // take longer than the first response deadline. Do not retry stale data,
    // oversized bodies, application errors or the background monitor's probes.
    ArrayNode readQuery(String statement, Map<String,Object> parameters) throws Exception {
        try {
            return query(statement, parameters);
        } catch (HttpTimeoutException timeout) {
            LOG.info("Training graph read timed out before headers, retrying once");
            return query(statement, parameters);
        }
    }
    /** Fixed read for the monitoring collector. An empty set of heads is different from an unreachable graph. */
    public Map<String,String> monitoringHeads(List<String> orders) throws Exception {
        var rows=query("MATCH (h:TrainingGraphHead {project:'mes-training-20261130'}) WHERE h.scope_order_id IN $orders "
                +"MATCH (g:GraphRelease {id:h.generation,status:'READY',domain:'business_reference',scope_order_id:h.scope_order_id}) "
                +"RETURN {scope:h.scope_order_id, fingerprint:g.training_source_hash}",Map.of("orders",orders));
        var result=new HashMap<String,String>();
        for(var row:rows) result.put(row.path("scope").asText(),row.path("fingerprint").asText());
        return result;
    }
    protected ArrayNode query(String statement,Map<String,Object> parameters)throws Exception{
        var body=json.writeValueAsString(Map.of("statements",List.of(Map.of("statement",statement,"parameters",parameters,"resultDataContents",List.of("row")))));
        var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(3)).header("Access-Mode","READ").header("Authorization",authorization).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        // Bounded streaming read prevents an oversized graph response consuming arbitrary heap.
        var response=http.send(request,HttpResponse.BodyHandlers.ofInputStream());try(var input=response.body()){
            byte[] bytes=GraphResponseBody.read(input,8_000_000,Duration.ofSeconds(3));if(response.statusCode()!=200)throw new java.io.IOException("Graph unavailable");var packet=json.readTree(bytes);if(!packet.path("errors").isEmpty())throw new java.io.IOException("Graph rejected query");
            var rows=json.createArrayNode();for(var entry:packet.path("results").path(0).path("data"))rows.add(entry.path("row").get(0));return rows;
        }
    }
}
