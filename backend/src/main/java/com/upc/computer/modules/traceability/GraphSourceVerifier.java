package com.upc.computer.modules.traceability;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.upc.computer.assistant.v2.tools.graphexport.GraphExport;
import com.upc.computer.common.BusinessException;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.util.*;

/** Graph identity and facts must agree with the authoritative SQL projection. */
public final class GraphSourceVerifier {
    // Same limits as the Python publisher. Read one extra row to detect truncation.
    static final int MAX_ITEMS = 5000;
    static final int PROBE_LIMIT = MAX_ITEMS + 1;

    private GraphSourceVerifier() {}

    static void requireWithinLimit(GraphExport source) {
        if (source.nodes().size() > MAX_ITEMS || source.edges().size() > MAX_ITEMS) {
            throw new BusinessException(413, "追溯样本超过5000个节点或关系，请缩小来源范围");
        }
    }

    /** Only persisted facts participate. Request IDs and observation times vary on each read. */
    public static String fingerprint(GraphExport source) {
        try {
            var facts = Map.of("scope", source.scope(), "complete", source.complete(),
                    "nodes", source.nodes(), "edges", source.edges(), "missingLinks", source.missingLinks());
            byte[] bytes = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsBytes(facts);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception error) {
            throw new IllegalStateException("Cannot fingerprint graph source", error);
        }
    }

    public static void verify(GraphExport source,JsonNode nodes,JsonNode edges){
        if(!nodes.isArray()||!edges.isArray()||nodes.size()!=source.nodes().size()||edges.size()!=source.edges().size())fail();
        var actual=new HashMap<String,JsonNode>();for(var n:nodes)if(actual.put(n.path("id").asText(),n)!=null)fail();
        for(var n:source.nodes()){
            var p=actual.get(n.id());if(p==null||!same(p,"kind",n.kind())||!same(p,"source_table",n.source_table())||!same(p,"source_id",n.source_id()))fail();
            for(var entry:n.properties().entrySet()){
                var value=p.get(entry.getKey());if(value==null||value.isNull())fail();
                if(entry.getValue() instanceof Number){try{if(new BigDecimal(value.asText()).compareTo(new BigDecimal(entry.getValue().toString()))!=0)fail();}catch(NumberFormatException bad){fail();}}
                else if(!value.asText().equals(entry.getValue().toString()))fail();
            }
        }
        actual.clear();for(var e:edges)if(actual.put(e.path("id").asText(),e)!=null)fail();
        for(var e:source.edges()){
            var p=actual.get(e.id());if(p==null||!same(p,"source",e.source())||!same(p,"target",e.target())||!same(p,"type",e.type())||!same(p,"source_table",e.source_table())||!same(p,"source_id",e.source_id())||!same(p,"reliability",e.reliability()))fail();
        }
    }
    private static boolean same(JsonNode node,String key,String value){return value.equals(node.path(key).asText());}
    private static void fail(){throw new IllegalStateException("Graph source records differ from SQL");}
}
