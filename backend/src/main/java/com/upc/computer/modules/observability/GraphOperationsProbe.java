package com.upc.computer.modules.observability;

import com.upc.computer.modules.traceability.GraphSourceVerifier;
import com.upc.computer.modules.traceability.TrainingGraphReader;
import com.upc.computer.modules.traceability.TrainingGraphSource;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
@ConditionalOnProperty(name="mes.training.monitoring.enabled", havingValue="true")
public class GraphOperationsProbe {
    private final ObjectProvider<TrainingGraphReader> reader;
    private final ObjectProvider<TrainingGraphSource> source;
    private final ObjectProvider<RabbitTemplate> rabbit;
    private final List<String> orders;
    private final boolean enabled;

    public GraphOperationsProbe(ObjectProvider<TrainingGraphReader> reader, ObjectProvider<TrainingGraphSource> source,
            ObjectProvider<RabbitTemplate> rabbit, @Value("${assistant.v2.graph-export.allowed-order-ids:}") String orders,
            @Value("${mes.training.graph.auto-sync.enabled:false}") boolean enabled) {
        this.reader=reader; this.source=source; this.rabbit=rabbit; this.enabled=enabled;
        this.orders=Arrays.stream(orders.split(",")).map(String::trim).filter(s->!s.isEmpty()).distinct().toList();
    }

    public Map<String,Object> collect() {
        if (!enabled) return Map.of("enabled",false,"state","DISABLED");
        var result=new LinkedHashMap<String,Object>();
        result.put("enabled",true);
        var broker=rabbit.getIfAvailable();
        Map<String,Long> queues=null;
        try {
            if (broker!=null) queues=broker.execute(c-> Map.of("ready",c.messageCount("mes.training.graph.orders"),
                    "retry",c.messageCount("mes.training.graph.orders.retry"),"invalid",c.messageCount("mes.training.graph.orders.invalid")));
        } catch (RuntimeException unavailable) { /* a missing reading is serialized as null */ }
        result.put("queues",queues);
        boolean waiting=queues!=null && queues.values().stream().anyMatch(n->n>0);
        Map<String,String> heads;
        try {
            heads=reader.getObject().monitoringHeads(orders);
            result.put("reachable",true);
        } catch (Exception unavailable) {
            result.put("reachable",false);
            result.put("state",waiting?"DOWN_BACKLOG":"DOWN");
            return result;
        }
        try {
            int behind=0;
            for (String order:orders) {
                var packet=source.getObject().export(Long.parseLong(order));
                if (!packet.complete() || !GraphSourceVerifier.fingerprint(packet).equals(heads.get(order))) behind++;
            }
            result.put("checkedOrders",orders.size());
            result.put("unmatched",behind);
            result.put("state",queues==null || orders.isEmpty()?"UNKNOWN":
                    queues.get("invalid")>0?"INVALID":waiting?"BACKLOG":behind>0?"CATCHING_UP":"HEALTHY");
        } catch (RuntimeException noSource) { result.put("state",waiting?"BACKLOG":"UNKNOWN"); }
        return result;
    }
}
