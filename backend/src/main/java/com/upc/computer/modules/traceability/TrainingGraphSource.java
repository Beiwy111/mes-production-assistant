package com.upc.computer.modules.traceability;

import com.upc.computer.assistant.v2.tools.graphexport.GraphExport;
import com.upc.computer.assistant.v2.tools.graphexport.GraphExportService;
import com.upc.computer.common.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@ConditionalOnProperty(name = "mes.training.graph.enabled", havingValue = "true")
public class TrainingGraphSource {
    private final GraphExportService exports;
    private final NamedParameterJdbcTemplate db;
    private final boolean automatic;

    public TrainingGraphSource(GraphExportService exports, NamedParameterJdbcTemplate db,
                               @Value("${mes.training.graph.auto-sync.enabled:false}") boolean automatic) {
        this.exports = exports;
        this.db = db;
        this.automatic = automatic;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 30)
    public GraphExport export(long orderId) {
        GraphExport base = exports.export(orderId);
        if (!automatic || !base.complete()) return base;
        var inspections = owners(base, "HAS_INSPECTION");
        if (inspections.isEmpty()) return base;
        var dispatches = owners(base, "HAS_DISPATCH");
        var ids = inspections.keySet().stream().map(id -> Long.parseLong(id.substring("Inspection:".length()))).toList();
        var params = Map.of("ids", ids);
        var nodes = new ArrayList<>(base.nodes());
        var edges = new ArrayList<>(base.edges());
        var roundOwners = new HashMap<String,String>();
        var rounds = db.queryForList("""
                SELECT r.round_id, r.inspection_id, r.event_type, r.inspection_result, r.sample_quantity,
                       r.qualified_quantity, r.unqualified_quantity
                FROM quality_inspection_round r JOIN quality_inspection q
                  ON q.inspection_id=r.inspection_id AND q.inspection_no=r.inspection_no
                WHERE r.inspection_id IN (:ids) ORDER BY r.round_id LIMIT 5001
                """, params);
        for (var row : rounds) {
            String pk = row.get("round_id").toString(), round = "InspectionRound:" + pk;
            String parent = "Inspection:" + row.get("inspection_id");
            var properties = new LinkedHashMap<String,Object>();
            for (String field : List.of("event_type", "sample_quantity", "qualified_quantity", "unqualified_quantity")) {
                if (row.get(field) != null) properties.put(field, row.get(field));
            }
            if (row.get("inspection_result") != null) properties.put("status", row.get("inspection_result"));
            nodes.add(new GraphExport.Node(round, "InspectionRound", "quality_inspection_round", pk, properties));
            edges.add(edge(parent, round, "HAS_ROUND", "quality_inspection_round", pk));
            roundOwners.put(round, parent);
        }
        var repairs = db.queryForList("""
                SELECT l.repair_id, l.source_id, l.dispatch_id, l.target_id, l.before_round_id, l.after_round_id,
                       q.inspection_id valid_source, d.dispatch_id valid_dispatch, t.inspection_id valid_target
                FROM quality_repair_link l
                LEFT JOIN quality_inspection q ON q.inspection_id=l.source_id AND q.inspection_no=l.source_no
                LEFT JOIN dispatch_task d ON d.dispatch_id=l.dispatch_id AND d.dispatch_no=l.dispatch_no
                LEFT JOIN quality_inspection t ON t.inspection_id=l.target_id AND t.inspection_no=l.target_no
                WHERE l.source_id IN (:ids) ORDER BY l.repair_id LIMIT 5001
                """, params);
        // A pending repair might not produce an edge yet. Detect a truncated source independently of edge count.
        if (repairs.size() > GraphSourceVerifier.MAX_ITEMS)
            throw new BusinessException(413, "返修来源超过追溯上限，请缩小样本范围");
        for (var row : repairs) {
            String pk = row.get("repair_id").toString(), source = "Inspection:" + row.get("source_id");
            String dispatch = "Dispatch:" + row.get("dispatch_id"), target = "Inspection:" + row.get("target_id");
            requireLink(row.get("valid_source") != null);
            if (row.get("dispatch_id") != null) {
                requireLink(row.get("valid_dispatch") != null && inspections.get(source).equals(dispatches.get(dispatch)));
                edges.add(edge(source, dispatch, "SENT_FOR_REPAIR", "quality_repair_link", pk));
            }
            if (row.get("target_id") != null) {
                requireLink(row.get("valid_target") != null && row.get("dispatch_id") != null
                        && inspections.get(source).equals(inspections.get(target)));
                edges.add(edge(dispatch, target, "REPAIR_RETEST", "quality_repair_link", pk));
            }
            if (row.get("before_round_id") != null && row.get("after_round_id") != null) {
                String before = "InspectionRound:" + row.get("before_round_id"), after = "InspectionRound:" + row.get("after_round_id");
                requireLink(source.equals(roundOwners.get(before)) && target.equals(roundOwners.get(after)));
                edges.add(edge(before, after, "RETEST_RESULT", "quality_repair_link", pk));
            }
        }
        var result = new GraphExport(base.schemaVersion(), base.exportId(), base.scope(), base.sourceObservedAt(),
                java.time.Instant.now().toString(), base.complete(), nodes, edges, base.missingLinks());
        GraphSourceVerifier.requireWithinLimit(result);
        return result;
    }

    private static Map<String,String> owners(GraphExport graph, String relation) {
        var parents = new LinkedHashMap<String,String>();
        for (var edge : graph.edges()) if (edge.type().equals(relation)) parents.put(edge.target(), edge.source());
        return parents;
    }

    private static GraphExport.Edge edge(String from, String to, String type, String table, String id) {
        return new GraphExport.Edge(type + ":" + table + ":" + id, from, to, type, table, id, "CONFIRMED");
    }

    private static void requireLink(boolean valid) {
        if (!valid) throw new BusinessException(409, "返修记录的来源单据不一致，请先核对 MySQL 记录");
    }
}
