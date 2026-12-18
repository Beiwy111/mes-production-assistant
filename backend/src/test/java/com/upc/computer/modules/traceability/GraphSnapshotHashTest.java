package com.upc.computer.modules.traceability;
import com.upc.computer.assistant.v2.tools.graphexport.GraphExport;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class GraphSnapshotHashTest {
    @Test void transportIdsAndObservationTimesDoNotInvalidateAnUnchangedSourceButFactsDo()throws Exception{
        var node=new GraphExport.Node("Order:1","Order","customer_order","1",Map.of("status","APPROVED"));
        var a=new GraphExport("1","a",Map.of("orderPk","1"),"time1","time2",true,List.of(node),List.of(),List.of());var b=new GraphExport("1","b",a.scope(),"time3","time4",true,a.nodes(),a.edges(),a.missingLinks());assertThat(GraphSourceVerifier.fingerprint(a)).isEqualTo(GraphSourceVerifier.fingerprint(b));
        var changed=new GraphExport("1","c",a.scope(),"time3","time4",true,List.of(new GraphExport.Node("Order:1","Order","customer_order","1",Map.of("status","PLANNED"))),List.of(),List.of());assertThat(GraphSourceVerifier.fingerprint(changed)).isNotEqualTo(GraphSourceVerifier.fingerprint(a));
    }
}
