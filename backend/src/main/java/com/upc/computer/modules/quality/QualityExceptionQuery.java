package com.upc.computer.modules.quality;

import com.upc.computer.service.MesRuntimeStore;
import com.upc.computer.service.MesWorkflowService;
import com.upc.computer.service.QualityTraceEvidence;

import com.upc.computer.common.BusinessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class QualityExceptionQuery {
    private final NamedParameterJdbcTemplate db;
    private final MesWorkflowService workflow;
    private final QualityTraceEvidence evidence;
    private final MesRuntimeStore runtime;
    public QualityExceptionQuery(NamedParameterJdbcTemplate db,MesWorkflowService workflow,QualityTraceEvidence evidence,MesRuntimeStore runtime) {
        this.db=db; this.workflow=workflow; this.evidence=evidence; this.runtime=runtime;
    }
    public record Filter(String category,Long materialId,Long equipmentId,String batchNo,LocalDate from,LocalDate to,Integer page) {}
    private static final int PAGE_SIZE=25;
    // One row per defect registration. Only the explicitly referenced work report can attribute a machine.
    private static final String FROM="""
        FROM nonconforming_product n JOIN quality_inspection q ON q.inspection_id=n.inspection_id
        LEFT JOIN material m ON m.material_id=COALESCE(n.material_id,q.material_id)
        LEFT JOIN work_report wr ON wr.report_id=COALESCE(n.work_report_id,q.work_report_id)
          AND (q.work_order_id IS NULL OR q.work_order_id=wr.work_order_id)
          AND (n.work_order_id IS NULL OR n.work_order_id=wr.work_order_id)
          AND (n.material_id IS NULL OR q.material_id=n.material_id)
          AND (NULLIF(n.batch_no,'') IS NULL OR NULLIF(q.batch_no,'') IS NULL OR q.batch_no=n.batch_no)
        LEFT JOIN equipment e ON e.equipment_id=wr.equipment_id
        """;
    private static final String BATCH="COALESCE(NULLIF(n.batch_no,''),q.batch_no)";
    public Map<String,Object> options() {
        return Map.of("materials",db.queryForList("SELECT material_id AS id,material_code AS code,material_name AS name FROM material ORDER BY material_code",Map.of()),
                "equipment",db.queryForList("SELECT equipment_id AS id,equipment_code AS code,equipment_name AS name FROM equipment ORDER BY equipment_code",Map.of()));
    }
    public Map<String,Object> trend(Filter f) {
        if(f==null || f.category()==null || !Set.of("FINISHED_PRODUCT","SEMI_FINISHED","RAW_MATERIAL").contains(f.category()))
            throw new BusinessException(400,"请选择有效的检验类别");
        if ((f.from()==null)!=(f.to()==null)) throw new BusinessException(400,"请选择完整日期范围");
        if(f.batchNo()!=null && f.batchNo().length()>100)throw new BusinessException(400,"批次号过长");
        var args=new MapSqlParameterSource("cat",f.category());
        var query=new StringBuilder(FROM).append(" WHERE q.inspection_category=:cat AND n.registered_at IS NOT NULL ");
        if(f.materialId()!=null){query.append(" AND m.material_id=:mat");args.addValue("mat",f.materialId());}
        if(f.equipmentId()!=null){
            if(f.equipmentId()==0) query.append(" AND e.equipment_id IS NULL");
            else {query.append(" AND e.equipment_id=:eq");args.addValue("eq",f.equipmentId());}
        }
        if(f.batchNo()!=null && !f.batchNo().isBlank()){query.append(" AND ").append(BATCH).append("=:batch");args.addValue("batch",f.batchNo().strip());}
        LocalDate to=f.to();
        if(to==null){
            java.sql.Date last=db.queryForObject("SELECT DATE(MAX(n.registered_at)) "+query,args,java.sql.Date.class);
            to=last==null?LocalDate.now():last.toLocalDate();
        }
        LocalDate from=f.from()==null?to.minusDays(29):f.from();
        long days=ChronoUnit.DAYS.between(from,to)+1;
        if(days<1 || days>366)throw new BusinessException(400,"单次可查询 1 至 366 天");
        query.append(" AND n.registered_at>=:start AND n.registered_at<:end");
        args.addValue("start",java.sql.Date.valueOf(from)).addValue("end",java.sql.Date.valueOf(to.plusDays(1)));
        var daily=new TreeMap<String,Long>();
        for(LocalDate d=from;!d.isAfter(to);d=d.plusDays(1))daily.put(d.toString(),0L);
        List<Map<String,Object>> types=db.queryForList("""
            SELECT DATE_FORMAT(n.registered_at,'%Y-%m-%d') AS day,COALESCE(NULLIF(n.defect_type,''),'未分类') AS defectType,COUNT(*) AS total
            """+query+" GROUP BY day,defectType ORDER BY day,defectType",args);
        long total=0;
        for(var t:types){long count=((Number)t.get("total")).longValue(); daily.merge(t.get("day").toString(),count,Long::sum);total+=count;}
        int requested=f.page()==null?1:f.page();
        int page=(int)Math.max(1,Math.min(requested,(total+PAGE_SIZE-1)/PAGE_SIZE));
        args.addValue("offset",(page-1)*PAGE_SIZE);
        var records=db.queryForList("""
            SELECT q.inspection_id AS inspectionId,q.inspection_no AS inspectionNo,n.nonconforming_no AS defectNo,
              n.defect_type AS defectType,n.quantity,m.unit,m.material_name AS materialName,m.material_code AS materialCode,
              e.equipment_code AS equipmentCode,wr.report_no AS reportNo,DATE_FORMAT(n.registered_at,'%Y-%m-%d %H:%i:%s') AS registeredAt,
            """+BATCH+" AS batchNo "+query+" ORDER BY n.registered_at DESC,n.nonconforming_id DESC LIMIT 25 OFFSET :offset",args);
        return Map.of("from",from,"to",to,"daily",daily,"types",types,"rows",records,"total",total,"page",page,"pageSize",PAGE_SIZE);
    }

    public List<Map<String,Object>> find(String number) {
        if(number==null || number.isBlank() || number.length()>50)throw new BusinessException(400,"请填写完整检验单号");
        return db.queryForList("""
            SELECT matched.id,matched.inspectionNo,MAX(matched.live) AS live FROM
              (SELECT q.inspection_id AS id,q.inspection_no AS inspectionNo,1 AS live FROM quality_inspection q WHERE q.inspection_no=:no
               UNION ALL SELECT r.inspection_id,r.inspection_no,0 FROM quality_inspection_round r WHERE r.inspection_no=:no) matched
            GROUP BY matched.id,matched.inspectionNo ORDER BY live DESC,matched.id DESC
            """,Map.of("no",number.strip()));
    }
    public Map<String,Object> detail(long id) {
        var args=new MapSqlParameterSource("id",id);
        var heads=db.queryForList("""
                SELECT q.inspection_no AS inspectionNo,q.inspection_category AS category,q.inspection_type AS inspectionType,q.batch_no AS batchNo,
                       m.material_name AS materialName,m.material_code AS materialCode,m.unit,
                       w.work_order_no AS workOrderNo,wr.report_no AS reportNo,e.equipment_code AS equipmentCode,
                       q.sample_quantity AS sampleQuantity,q.qualified_quantity AS qualified,q.unqualified_quantity AS unqualified,
                       q.inspection_status AS status,q.inspection_result AS result
                FROM quality_inspection q LEFT JOIN material m ON m.material_id=q.material_id
                LEFT JOIN work_order w ON w.work_order_id=q.work_order_id
                LEFT JOIN work_report wr ON wr.report_id=q.work_report_id AND (q.work_order_id IS NULL OR wr.work_order_id=q.work_order_id)
                LEFT JOIN equipment e ON e.equipment_id=wr.equipment_id WHERE q.inspection_id=:id
                """,args);
        boolean archived=heads.isEmpty();
        if(archived)heads=db.queryForList("""
            SELECT inspection_no AS inspectionNo,inspection_type AS inspectionType,sample_quantity AS sampleQuantity,
              qualified_quantity AS qualified,unqualified_quantity AS unqualified,inspection_status AS status,inspection_result AS result
            FROM quality_inspection_round WHERE inspection_id=:id ORDER BY round_id DESC LIMIT 1
            """,args);
        if(heads.isEmpty())throw new BusinessException(404,"检验单及历史快照均不存在");
        var header=heads.get(0);String no=header.get("inspectionNo").toString();args.addValue("no",no);
        header.put("archived",archived);
        int lot=0;
        if(!archived)lot=workflow.inspectionSubmitQty(no);
        else if(evidence.installed()){
            var original=db.queryForObject("SELECT MAX(lot_quantity) FROM quality_inspection_lot WHERE inspection_id=:id AND inspection_no=:no",args,java.math.BigDecimal.class);
            if(original!=null)lot=original.intValueExact();
        }
        header.put("lotQuantity",lot>0?lot:null);
        boolean finished=!archived && MesWorkflowService.finishedInspection((String)header.get("category"),(String)header.get("inspectionType"),header.get("workOrderNo")!=null);
        header.put("finishedInspection",finished);
        int allowed=finished?MesWorkflowService.authorizedUnits((String)header.get("status"),(String)header.get("result"),lot,
                ((Number)header.get("sampleQuantity")).intValue(),((Number)header.get("qualified")).intValue(),((Number)header.get("unqualified")).intValue()):0;
        header.put("releaseQuantity",allowed);
        var receipts=db.queryForList("""
                SELECT t.transaction_no AS receiptNo,t.quantity FROM inventory_transaction t JOIN quality_inspection q
                  ON t.transaction_no=CONCAT('ITQI',q.inspection_id) AND t.material_id=q.material_id AND t.batch_no=q.batch_no
                  AND t.related_work_order_id=q.work_order_id WHERE q.inspection_id=:id AND t.transaction_type='PRODUCT_IN'
                """,args);
        var rounds=db.queryForList("""
                SELECT r.round_id AS id,r.event_type AS event,DATE_FORMAT(r.recorded_at,'%Y-%m-%d %H:%i:%s') AS recordedAt,r.operator_name AS actor,
                       r.inspection_result AS result,r.inspection_status AS status,r.sample_quantity AS sampleQuantity,
                       r.qualified_quantity AS qualified,r.unqualified_quantity AS unqualified,r.remark
                FROM quality_inspection_round r WHERE r.inspection_id=:id AND r.inspection_no=:no ORDER BY r.round_id
                """,args);
        var items=db.queryForList("""
                SELECT i.round_id AS roundId,i.item_name AS name,i.standard_value AS standardValue,i.measured_value AS measuredValue,i.result
                FROM quality_inspection_round r JOIN quality_inspection_round_item i ON i.round_id=r.round_id
                WHERE r.inspection_id=:id AND r.inspection_no=:no ORDER BY i.round_id,i.sort_order,i.round_item_id
                """,args);
        var byRound=new HashMap<Long,List<Map<String,Object>>>();
        for(var i:items)byRound.computeIfAbsent(((Number)i.get("roundId")).longValue(),k->new ArrayList<>()).add(i);
        for(var r:rounds)r.put("items",byRound.getOrDefault(((Number)r.get("id")).longValue(),List.of()));
        var defects=db.queryForList("""
                SELECT nonconforming_no AS defectNo,defect_type AS defectType,quantity,handle_method AS method,
                       handle_status AS status,handled_at AS handledAt,remark FROM nonconforming_product
                WHERE inspection_id=:id ORDER BY nonconforming_id
                """,args);
        List<Map<String,Object>> repairs=new ArrayList<>();
        if(evidence.installed())repairs.addAll(db.queryForList("""
                SELECT l.defect_no AS defectNo,l.source_no AS sourceNo,l.source_id AS sourceId,l.target_no AS targetNo,
                    l.target_id AS targetId,l.dispatch_no AS dispatchNo,l.operator_name AS actor,l.repair_note AS note,DATE_FORMAT(l.created_at,'%Y-%m-%d %H:%i:%s') AS recordedAt,
                    b.round_id AS beforeId,b.inspection_result AS beforeResult,b.sample_quantity AS beforeSample,b.unqualified_quantity AS beforeBad,
                    a.round_id AS afterId,a.inspection_result AS afterResult,a.sample_quantity AS afterSample,a.unqualified_quantity AS afterBad
                FROM quality_repair_link l
                LEFT JOIN quality_inspection_round b ON b.round_id=l.before_round_id AND b.inspection_id=l.source_id AND b.inspection_no=l.source_no
                LEFT JOIN quality_inspection_round a ON a.round_id=l.after_round_id AND a.inspection_id=l.target_id AND a.inspection_no=l.target_no
                WHERE (l.source_id=:id AND l.source_no=:no) OR (l.target_id=:id AND l.target_no=:no)
                ORDER BY l.repair_id
                """,args));
        if(!archived && (!defects.isEmpty() || "RECHECK".equals(header.get("inspectionType"))))
            appendLegacyRepairs(repairs,header.get("inspectionNo").toString(),defects);
        return Map.of("header",header,"rounds",rounds,"defects",defects,"repairs",repairs,"receipts",receipts,"traceInstalled",evidence.installed());
    }

    /** An older rework receipt must name the defect and agree with the child sheet's actual dispatch/report. */
    private void appendLegacyRepairs(List<Map<String,Object>> pairs,String selected,List<Map<String,Object>> defects) {
        Set<String> localDefects=new HashSet<>();
        for(var n:defects)localDefects.add(n.get("defectNo").toString());
        Set<String> known=new HashSet<>();
        for(var pair:pairs)if(pair.get("dispatchNo")!=null)known.add(pair.get("dispatchNo").toString());
        var extras=runtime.loadReadOnly().getExtras();
        for(var entry:extras.entrySet()) {
            if(!entry.getKey().startsWith("inspection:"))continue;
            String child=entry.getKey().substring("inspection:".length());
            String dispatch=Objects.toString(entry.getValue().get("dispatchId"),"");
            if(dispatch.isBlank() || known.contains(dispatch))continue;
            String defect=Objects.toString(entry.getValue().get("defectId"),"");
            String dispatchDefect=Objects.toString(extras.getOrDefault("dispatch:"+dispatch,Map.of()).get("defectId"),"");
            if(defect.isBlank())defect=dispatchDefect;
            if(defect.isBlank() || (!dispatchDefect.isBlank() && !dispatchDefect.equals(defect))
                    || (!child.equals(selected) && !localDefects.contains(defect))) continue;
            var found=db.queryForList("""
                SELECT n.nonconforming_no AS defectNo,s.inspection_no AS sourceNo,s.inspection_id AS sourceId,c.inspection_no AS targetNo,
                    c.inspection_id AS targetId,d.dispatch_no AS dispatchNo,u.username AS actor,'历史返修派工与复检报工关联' AS note,
                    DATE_FORMAT(d.assigned_at,'%Y-%m-%d %H:%i:%s') AS recordedAt,
                    b.round_id AS beforeId,b.inspection_result AS beforeResult,b.sample_quantity AS beforeSample,b.unqualified_quantity AS beforeBad,
                    a.round_id AS afterId,a.inspection_result AS afterResult,a.sample_quantity AS afterSample,a.unqualified_quantity AS afterBad
                FROM quality_inspection c JOIN work_report w ON w.report_id=c.work_report_id AND c.work_order_id=w.work_order_id
                JOIN dispatch_task d ON d.dispatch_id=w.dispatch_id AND d.work_order_id=w.work_order_id AND d.dispatch_no=:dispatch
                JOIN nonconforming_product n ON n.nonconforming_no=:defect AND n.work_order_id=c.work_order_id AND n.material_id=c.material_id
                JOIN quality_inspection s ON s.inspection_id=n.inspection_id AND s.work_order_id=c.work_order_id AND s.material_id=c.material_id
                LEFT JOIN `user` u ON u.user_id=d.assigned_by
                LEFT JOIN quality_inspection_round b ON b.round_id=(SELECT MAX(x.round_id) FROM quality_inspection_round x
                   WHERE x.inspection_id=s.inspection_id AND x.inspection_no=s.inspection_no AND x.recorded_at<=d.assigned_at
                     AND x.event_type IN ('INITIAL_DECISION','DECISION_SAVED','RECHECK_FAILED','RECHECK_PASSED','PRIOR_STATE')
                     AND x.inspection_status IN ('FAILED','PASSED'))
                LEFT JOIN quality_inspection_round a ON a.round_id=(SELECT MIN(x.round_id) FROM quality_inspection_round x
                   WHERE x.inspection_id=c.inspection_id AND x.inspection_no=c.inspection_no
                     AND x.event_type IN ('INITIAL_DECISION','DECISION_SAVED','RECHECK_FAILED','RECHECK_PASSED') AND x.inspection_status IN ('FAILED','PASSED'))
                WHERE c.inspection_no=:child AND c.inspection_id<>s.inspection_id
                """,Map.of("dispatch",dispatch,"defect",defect,"child",child));
            pairs.addAll(found);
        }
    }
}
