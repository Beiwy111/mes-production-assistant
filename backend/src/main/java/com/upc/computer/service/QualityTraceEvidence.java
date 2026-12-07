package com.upc.computer.service;

import com.upc.computer.entity.DispatchTask;
import com.upc.computer.entity.NonconformingProduct;
import com.upc.computer.entity.QualityInspection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.*;

/** Typed batch receipts and explicit repair-to-inspection links use the caller's transaction. */
@Repository
public class QualityTraceEvidence {
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;
    private volatile boolean installed;
    public QualityTraceEvidence(JdbcTemplate db) { this.db=db; this.named=new NamedParameterJdbcTemplate(db); }

    public boolean installed() {
        if (!installed) installed=Objects.equals(2,db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
                AND table_name IN ('quality_inspection_lot','quality_repair_link')
                """,Integer.class));
        return installed;
    }
    public void recordLot(QualityInspection q,int quantity,String source) {
        if (installed()) db.update("INSERT INTO quality_inspection_lot(inspection_id,inspection_no,lot_quantity,source_type) VALUES(?,?,?,?)",
                q.getInspectionId(),q.getInspectionNo(),quantity,source);
    }
    public Map<String,Integer> lots(Collection<String> nos) {
        if (nos.isEmpty() || !installed()) return Map.of();
        return named.query("""
                SELECT q.inspection_no,l.lot_quantity,r.remark FROM quality_inspection q LEFT JOIN quality_inspection_lot l
                ON l.inspection_id=q.inspection_id AND l.inspection_no=q.inspection_no
                LEFT JOIN quality_inspection_round r ON l.inspection_id IS NULL AND q.inspection_category='RAW_MATERIAL'
                  AND r.round_id=(SELECT MIN(a.round_id) FROM quality_inspection_round a WHERE a.inspection_id=q.inspection_id
                      AND a.inspection_no=q.inspection_no AND a.event_type='OPENED' AND a.inspection_type='INCOMING')
                WHERE q.inspection_no IN (:nos)
                """,Map.of("nos",nos),r->{Map<String,Integer> found=new HashMap<>();
                    while(r.next()) {
                        int qty=r.getInt(2);
                        if(qty<=0 && r.getString(3)!=null) {
                            var match=INCOMING_NOTE.matcher(r.getString(3));
                            if(match.matches()) qty=Integer.parseInt(match.group(1));
                        }
                        if(qty>0)found.put(r.getString(1),qty);
                    }
                    return found;});
    }
    private static final java.util.regex.Pattern INCOMING_NOTE=java.util.regex.Pattern.compile("来料批次 ([1-9][0-9]{0,8}) 件，抽检 [0-9]+ 件");
    public void recordRepair(NonconformingProduct n,QualityInspection q,DispatchTask dispatch,boolean sameSheet,String actor,String note) {
        if (q==null || !installed()) return;
        db.update("""
            INSERT INTO quality_repair_link(defect_id,defect_no,source_id,source_no,before_round_id,dispatch_id,dispatch_no,
                                           target_id,target_no,operator_name,repair_note)
            VALUES(?,?,?,?,(SELECT MAX(round_id) FROM quality_inspection_round WHERE inspection_id=? AND inspection_no=?
                  AND event_type IN ('INITIAL_DECISION','DECISION_SAVED','RECHECK_FAILED','RECHECK_PASSED','PRIOR_STATE')
                  AND inspection_status IN ('FAILED','PASSED')),?,?,?,?,?,?)
            """,n.getNonconformingId(),n.getNonconformingNo(),q.getInspectionId(),q.getInspectionNo(),q.getInspectionId(),q.getInspectionNo(),
                dispatch==null?null:dispatch.getDispatchId(),dispatch==null?null:dispatch.getDispatchNo(),
                sameSheet?q.getInspectionId():null,sameSheet?q.getInspectionNo():null,actor,note);
    }
    public void bindInspection(DispatchTask d,QualityInspection q) {
        if (installed()) db.update("""
            UPDATE quality_repair_link SET target_id=?,target_no=?
            WHERE dispatch_id=? AND dispatch_no=? AND target_id IS NULL
            """,q.getInspectionId(),q.getInspectionNo(),d.getDispatchId(),d.getDispatchNo());
    }

    /** Match the inspected report to its own repair dispatch, including explicit pre-migration receipts. */
    boolean finishReportedRepair(QualityInspection inspection, Map<String, Map<String, Object>> extras) {
        var receipt = extras.getOrDefault("inspection:" + inspection.getInspectionNo(), Map.of());
        String dispatch = Objects.toString(receipt.get("dispatchId"), "");
        String taskDefect = Objects.toString(extras.getOrDefault("dispatch:" + dispatch, Map.of()).get("defectId"), "");
        String defect = Objects.toString(receipt.get("defectId"), taskDefect);
        String legacy = "d.dispatch_no=:dispatch AND n.nonconforming_no=:defect";
        String proof = legacy;
        if (installed()) {
            proof = """
                    EXISTS (SELECT 1 FROM quality_repair_link l WHERE l.dispatch_id=d.dispatch_id
                            AND l.dispatch_no=d.dispatch_no AND l.target_id=:inspection AND l.target_no=:number
                            AND l.source_id=n.inspection_id AND l.source_no=origin.inspection_no
                            AND l.defect_id=n.nonconforming_id AND l.defect_no=n.nonconforming_no)
                    OR (NOT EXISTS (SELECT 1 FROM quality_repair_link l WHERE l.dispatch_id=d.dispatch_id)
                        AND %s)
                    """.formatted(legacy);
        }
        var args = new MapSqlParameterSource("inspection", inspection.getInspectionId())
                .addValue("number", inspection.getInspectionNo()).addValue("report", inspection.getWorkReportId())
                .addValue("work", inspection.getWorkOrderId()).addValue("material", inspection.getMaterialId())
                .addValue("dispatch", dispatch)
                .addValue("defect", taskDefect.isEmpty() || taskDefect.equals(defect) ? defect : null);
        var linked = named.queryForList("""
                SELECT d.dispatch_id FROM work_report r
                JOIN dispatch_task d ON d.dispatch_id=r.dispatch_id AND d.work_order_id=r.work_order_id
                JOIN nonconforming_product n ON n.work_order_id=d.work_order_id AND n.material_id=:material
                JOIN quality_inspection origin ON origin.inspection_id=n.inspection_id
                    AND origin.work_order_id=d.work_order_id AND origin.material_id=n.material_id
                WHERE r.report_id=:report AND r.report_status IN ('SUBMITTED','CONFIRMED')
                  AND d.work_order_id=:work
                  AND n.inspection_id<>:inspection AND n.handle_method='REWORK' AND (%s)
                FOR UPDATE
                """.formatted(proof), args, Long.class);
        if (linked.isEmpty()) return false;
        db.update("""
                UPDATE dispatch_task SET status='COMPLETED', updated_at=CURRENT_TIMESTAMP
                WHERE dispatch_id=? AND status='QC_PENDING'
                """, linked.get(0));
        return true;
    }
    public void captureDecision(long inspection,long round,InspectionRoundHistory.Event event) {
        if (!Set.of(InspectionRoundHistory.Event.INITIAL_DECISION,InspectionRoundHistory.Event.DECISION_SAVED,
                InspectionRoundHistory.Event.RECHECK_PASSED,InspectionRoundHistory.Event.RECHECK_FAILED).contains(event) || !installed()) return;
        db.update("""
            UPDATE quality_repair_link l JOIN quality_inspection_round r ON r.round_id=? AND r.inspection_id=l.target_id
                AND r.inspection_no=l.target_no SET l.after_round_id=r.round_id
            WHERE l.target_id=? AND l.after_round_id IS NULL AND r.inspection_status IN ('PASSED','FAILED')
            """,round,inspection);
        db.update("""
            UPDATE nonconforming_product n JOIN quality_repair_link l ON n.nonconforming_id=l.defect_id AND n.nonconforming_no=l.defect_no
            JOIN quality_inspection_round r ON r.round_id=? AND r.inspection_id=l.target_id AND r.inspection_no=l.target_no
            SET n.handle_status='COMPLETED',n.handled_at=CURRENT_TIMESTAMP,n.updated_at=CURRENT_TIMESTAMP
            WHERE l.dispatch_id IS NOT NULL AND r.inspection_status='PASSED' AND n.handle_method='REWORK'
              AND n.handle_status='PROCESSING'
            """,round);
    }
}
