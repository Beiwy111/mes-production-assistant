package com.upc.computer.modules.warehouse;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.upc.computer.common.BusinessException;
import com.upc.computer.dto.LoginResponse;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class WarehouseReconciliation {
    public record Scope(Long materialId,String warehouseCode,String locationCode,String batchNo) {}
    public record Filter(Long materialId,String warehouseCode,String locationCode,String batchNo,boolean exceptionsOnly,Integer page) {}
    public record Inspect(Scope scope,Integer page) {}
    public record Count(Scope scope,String version,String requestId,BigDecimal quantity,String reason,String note,String transactionNo) {}
    private final NamedParameterJdbcTemplate db;
    private final ObjectMapper json;
    private volatile boolean ready;
    private static final int SIZE=25;
    private static final Set<String> REASONS=Set.of("MATCH","VERIFY","UNPOSTED_IN","UNPOSTED_OUT","LOCATION","DAMAGE","OTHER");

    public WarehouseReconciliation(NamedParameterJdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;}
    private void requireSchema() {
        if(!ready)ready=Objects.equals(4,db.queryForObject("""
            SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
              AND table_name IN ('mes_wh_reconciliation_start','mes_wh_opening','mes_wh_physical_count','mes_wh_ledger')
            """,Map.of(),Integer.class)) && Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_wh_reconciliation_start WHERE id=1)",Map.of(),Boolean.class));
        if(!ready)throw new BusinessException(503,"请在当前 MES 数据库应用 warehouse_inventory_reconciliation.sql");
    }
    private static String clean(String value,int max) {
        String s=Objects.toString(value,"").strip();
        if(s.length()>max)throw new BusinessException(400,"查询字段过长");
        return s;
    }
    private static Scope key(Scope input) {
        if(input==null || input.materialId()==null || input.materialId()<=0 || clean(input.warehouseCode(),50).isEmpty())
            throw new BusinessException(400,"请选择物料与仓库");
        return new Scope(input.materialId(),clean(input.warehouseCode(),50),clean(input.locationCode(),50),clean(input.batchNo(),80));
    }
    private static MapSqlParameterSource args(Scope k) {
        return new MapSqlParameterSource("mat",k.materialId()).addValue("wh",k.warehouseCode()).addValue("loc",k.locationCode()).addValue("lot",k.batchNo());
    }
    private static final String EXACT=" material_id=:mat AND warehouse_code=:wh AND location_code=:loc AND batch_no=:lot ";
    private static final String INV=" material_id=:mat AND warehouse_code=:wh AND COALESCE(location_code,'')=:loc AND COALESCE(batch_no,'')=:lot ";
    private static final String GROUP="material_id,warehouse_code,location_code,batch_no";
    private static final String CTE="""
        WITH book AS (
          SELECT material_id,warehouse_code,COALESCE(location_code,'') AS location_code,COALESCE(batch_no,'') AS batch_no,
                 SUM(quantity_on_hand) book,SUM(quantity_reserved) reserved,SUM(quantity_available) available,COUNT(*) n
          FROM inventory GROUP BY material_id,warehouse_code,COALESCE(location_code,''),COALESCE(batch_no,'')
        ), flow AS (
          SELECT material_id,warehouse_code,location_code,batch_no,
             SUM(CASE WHEN basis IN ('INVENTORY','DIMENSIONS') AND direction=1 THEN quantity ELSE 0 END) inc,
             SUM(CASE WHEN basis IN ('INVENTORY','DIMENSIONS') AND direction=-1 THEN quantity ELSE 0 END) outs,
             COUNT(*) n,MAX(transaction_id) tail,SUM(basis IN ('INCOMPLETE','CONFLICT') OR direction=0) unresolved
          FROM mes_wh_ledger GROUP BY material_id,warehouse_code,location_code,batch_no
        ), linked_conflict AS (
          SELECT i.material_id,i.warehouse_code,COALESCE(i.location_code,'') location_code,COALESCE(i.batch_no,'') batch_no,COUNT(*) n
          FROM mes_wh_ledger t JOIN inventory i ON i.inventory_id=t.inventory_id WHERE t.basis='CONFLICT'
          GROUP BY i.material_id,i.warehouse_code,COALESCE(i.location_code,''),COALESCE(i.batch_no,'')
        ), last_count AS (
          SELECT material_id,warehouse_code,location_code,batch_no,MAX(count_id) id FROM mes_wh_physical_count
          GROUP BY material_id,warehouse_code,location_code,batch_no
        ), scopes AS (
        """;
    private static String accounts(boolean includeKey) {
        String union="SELECT "+GROUP+" FROM book UNION SELECT "+GROUP+" FROM flow UNION SELECT "+GROUP+" FROM mes_wh_opening UNION SELECT "+GROUP+" FROM last_count";
        return CTE+union+(includeKey?" UNION SELECT :mat,:wh,:loc,:lot":"")+"""
            ), account AS (
              SELECT k.material_id materialId,k.warehouse_code warehouseCode,k.location_code locationCode,k.batch_no batchNo,
                m.material_code materialCode,m.material_name materialName,m.unit,COALESCE(b.book,0) bookQuantity,
                COALESCE(b.reserved,0) reserved,COALESCE(b.available,0) available,COALESCE(b.n,0) bookRows,
                IF(a.existing_at_start=1,a.opening_book,0) openingBook,COALESCE(a.existing_at_start,0) existingAtStart,
                COALESCE(a.opening_in,0) openingIn,COALESCE(a.opening_out,0) openingOut,COALESCE(f.inc,0) incoming,COALESCE(f.outs,0) outgoing,
                COALESCE(f.n,0) ledgerRows,COALESCE(f.tail,0) ledgerTail,COALESCE(f.unresolved,0)+COALESCE(x.n,0) unresolved,
                c.count_id countId,c.physical_quantity physical,c.book_quantity countedBook,
                c.physical_quantity-c.book_quantity countDifference,c.incoming countedIn,c.outgoing countedOut,c.ledger_tail countedTail,
                DATE_FORMAT(c.counted_at,'%Y-%m-%d %H:%i:%s') countedAt,c.actor_name countedBy,
                IF(a.existing_at_start=1,a.opening_book,0)+COALESCE(f.inc,0)-COALESCE(a.opening_in,0)-COALESCE(f.outs,0)+COALESCE(a.opening_out,0) expected
              FROM scopes k
              LEFT JOIN book b USING(material_id,warehouse_code,location_code,batch_no)
              LEFT JOIN flow f USING(material_id,warehouse_code,location_code,batch_no)
              LEFT JOIN linked_conflict x USING(material_id,warehouse_code,location_code,batch_no)
              LEFT JOIN mes_wh_opening a USING(material_id,warehouse_code,location_code,batch_no)
              LEFT JOIN last_count h USING(material_id,warehouse_code,location_code,batch_no)
              LEFT JOIN mes_wh_physical_count c ON c.count_id=h.id
              JOIN material m ON m.material_id=k.material_id
            )
            """;
    }

    public Map<String,Object> options() {
        requireSchema();
        var materials=db.queryForList("SELECT material_id id,material_code code,material_name name,unit FROM material ORDER BY material_code",Map.of());
        var slots=db.queryForList("""
            SELECT warehouse_code AS warehouseCode,location_code AS locationCode FROM (
              SELECT z.warehouse_code,s.slot_code AS location_code FROM warehouse_location_slot s JOIN warehouse_location l ON l.location_id=s.location_id
                JOIN warehouse_zone z ON z.zone_id=l.zone_id WHERE l.status=1 AND z.status=1
              UNION SELECT warehouse_code,COALESCE(location_code,'') FROM inventory
              UNION SELECT warehouse_code,location_code FROM mes_wh_opening) v ORDER BY warehouse_code,location_code
            """,Map.of());
        return Map.of("materials",materials,"slots",slots,"startedAt",db.queryForObject("SELECT DATE_FORMAT(started_at,'%Y-%m-%d %H:%i:%s') FROM mes_wh_reconciliation_start WHERE id=1",Map.of(),String.class));
    }
    public Map<String,Object> list(Filter f) {
        requireSchema();
        var p=new MapSqlParameterSource();StringBuilder where=new StringBuilder(" FROM account WHERE 1=1");
        if(f.materialId()!=null){where.append(" AND materialId=:mat");p.addValue("mat",f.materialId());}
        String wh=clean(f.warehouseCode(),50),loc=clean(f.locationCode(),50),lot=clean(f.batchNo(),80);
        if(!wh.isEmpty()){where.append(" AND warehouseCode=:wh");p.addValue("wh",wh);}
        if(!loc.isEmpty()){where.append(" AND locationCode=:loc");p.addValue("loc",loc);}
        if(!lot.isEmpty()){where.append(" AND batchNo=:lot");p.addValue("lot",lot);}
        if(f.exceptionsOnly())where.append(" AND (unresolved>0 OR expected IS NULL OR expected<>bookQuantity OR countDifference<>0)");
        long total=Objects.requireNonNull(db.queryForObject(accounts(false)+"SELECT COUNT(*)"+where,p,Long.class));
        int page=page(f.page(),total);p.addValue("offset",(long)(page-1)*SIZE);
        var rows=db.queryForList(accounts(false)+"SELECT *"+where+" ORDER BY materialCode,warehouseCode,locationCode,batchNo LIMIT 25 OFFSET :offset",p);
        return Map.of("rows",rows,"page",page,"size",SIZE,"total",total);
    }
    private static int page(Integer requested,long total){return (int)Math.max(1,Math.min(requested==null?1:requested,(total+SIZE-1)/SIZE));}
    private Map<String,Object> account(Scope k) {
        var lookup=args(k);
        var found=db.queryForList(accounts(true)+"SELECT * FROM account WHERE materialId=:mat AND warehouseCode=:wh AND locationCode=:loc AND batchNo=:lot",lookup);
        if(found.isEmpty())throw new BusinessException(404,"物料不存在");
        var r=found.get(0);
        if(((Number)r.get("bookRows")).longValue()==0 && ((Number)r.get("ledgerRows")).longValue()==0 && r.get("countId")==null
                && ((Number)r.get("existingAtStart")).intValue()==0) {
            boolean valid=!k.batchNo().isEmpty() && !k.locationCode().isEmpty() && Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM warehouse_location_slot s JOIN warehouse_location l ON l.location_id=s.location_id
                    JOIN warehouse_zone z ON z.zone_id=l.zone_id WHERE z.warehouse_code=:wh AND s.slot_code=:loc AND z.status=1 AND l.status=1)
                    OR EXISTS(SELECT 1 FROM inventory WHERE warehouse_code=:wh AND location_code=:loc)
                """,lookup,Boolean.class));
            if(!valid)throw new BusinessException(400,"登记账外实物时，请提供实际批次并选择已登记的仓库与库位");
        }
        return r;
    }
    private String version(Map<String,Object> r) {
        // Stable across queries and independent of formatting, timestamps, pagination and the current clock.
        List<Object> values=new ArrayList<>();
        for(String field:List.of("materialId","warehouseCode","locationCode","batchNo","bookQuantity","reserved","available",
                "bookRows","incoming","outgoing","ledgerRows","ledgerTail","unresolved","countId","expected")){
            var value=r.get(field);values.add(value instanceof Number?new BigDecimal(value.toString()).stripTrailingZeros().toPlainString():value);
        }
        return fingerprint(values);
    }
    private String fingerprint(List<?> values) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(values)));}
        catch(JsonProcessingException|NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public String releaseVersion(Map<String,Object> task,com.upc.computer.entity.QualityInspection q,int lot,int released) {
        var revision=db.queryForObject("SELECT COALESCE(MAX(round_id),0) FROM quality_inspection_round WHERE inspection_id=:id AND inspection_no=:no",
                Map.of("id",q.getInspectionId(),"no",q.getInspectionNo()),Long.class);
        return fingerprint(Arrays.asList(task.get("id"),task.get("quantity"),task.get("batchNo"),task.get("workOrderId"),
                q.getInspectionId(),q.getInspectionNo(),q.getMaterialId(),q.getWorkOrderId(),q.getBatchNo(),q.getInspectionStatus(),
                q.getInspectionResult(),q.getSampleQuantity(),q.getQualifiedQuantity(),q.getUnqualifiedQuantity(),lot,released,revision));
    }
    private static final String FLOWS="""
        FROM mes_wh_ledger t LEFT JOIN inventory linked ON linked.inventory_id=t.inventory_id
        LEFT JOIN work_order w ON w.work_order_id=t.related_work_order_id
        LEFT JOIN purchase_order p ON p.purchase_order_id=t.related_purchase_order_id
        LEFT JOIN quality_inspection q ON t.transaction_type='PRODUCT_IN' AND t.transaction_no=CONCAT('ITQI',q.inspection_id)
            AND t.material_id=q.material_id AND t.related_work_order_id=q.work_order_id AND t.batch_no=q.batch_no
        LEFT JOIN `user` u ON u.user_id=t.handled_by
        WHERE (t.material_id=:mat AND t.warehouse_code=:wh AND t.location_code=:loc AND t.batch_no=:lot)
          OR (t.basis='CONFLICT' AND linked.material_id=:mat AND linked.warehouse_code=:wh AND COALESCE(linked.location_code,'')=:loc AND COALESCE(linked.batch_no,'')=:lot)
        """;
    public Map<String,Object> detail(Inspect input) {
        requireSchema();Scope k=key(input.scope());var p=args(k);var row=account(k);
        long total=Objects.requireNonNull(db.queryForObject("SELECT COUNT(*) "+FLOWS,p,Long.class));
        int page=page(input.page(),total);p.addValue("offset",(long)(page-1)*SIZE);
        var flows=db.queryForList("""
            SELECT t.transaction_no transactionNo,t.transaction_type type,t.direction,t.quantity,t.basis,
              t.warehouse_code warehouseCode,t.location_code locationCode,t.batch_no batchNo,t.inventory_id inventoryId,
              w.work_order_no workOrderNo,p.purchase_order_no purchaseOrderNo,q.inspection_no inspectionNo,u.username actor,
              DATE_FORMAT(t.handled_at,'%Y-%m-%d %H:%i:%s') handledAt,t.remark
            """+FLOWS+" ORDER BY t.handled_at DESC,t.transaction_id DESC LIMIT 25 OFFSET :offset",p);
        var history=db.queryForList("""
            SELECT count_id id,book_quantity book,physical_quantity physical,ledger_expected expected,reason_code reason,note,
                   related_transaction transactionNo,actor_name actor,DATE_FORMAT(counted_at,'%Y-%m-%d %H:%i:%s') countedAt
            FROM mes_wh_physical_count WHERE
            """+EXACT+" ORDER BY count_id DESC LIMIT 20",p);
        return Map.of("row",row,"version",version(row),"flows",flows,"total",total,"page",page,"size",SIZE,"counts",history);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> count(Count input,LoginResponse actor) {
        requireSchema();Scope k=key(input.scope());var p=args(k);
        BigDecimal quantity=input.quantity();
        if(quantity==null || quantity.signum()<0 || quantity.stripTrailingZeros().scale()>4 || quantity.compareTo(BigDecimal.TEN.pow(14))>=0)
            throw new BusinessException(400,"实盘数量须为非负数，最多四位小数");
        if(input.requestId()==null || !input.requestId().matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
            throw new BusinessException(400,"缺少有效盘点请求标识");
        String note=clean(input.note(),500), ref=clean(input.transactionNo(),50);
        if(input.version()==null || !input.version().matches("[0-9a-f]{64}"))throw new BusinessException(409,"请先刷新库存联查明细");
        if(input.reason()==null || !REASONS.contains(input.reason()))throw new BusinessException(400,"请选择差异说明类型");
        if(db.queryForList("SELECT material_id FROM material WHERE material_id=:mat",p).isEmpty()) throw new BusinessException(404,"物料不存在");
        // This per-scope row serializes observations even for an empty bin. New scopes started at zero.
        db.update("INSERT INTO mes_wh_opening(material_id,warehouse_code,location_code,batch_no,opening_book,opening_in,opening_out,existing_at_start) VALUES(:mat,:wh,:loc,:lot,0,0,0,0) ON DUPLICATE KEY UPDATE material_id=mes_wh_opening.material_id",p);
        db.queryForList("SELECT inventory_id FROM inventory WHERE "+INV+" ORDER BY inventory_id FOR UPDATE",p);
        db.queryForList("SELECT material_id FROM material WHERE material_id=:mat FOR UPDATE",p);
        p.addValue("request",input.requestId()).addValue("qty",quantity).addValue("reason",input.reason()).addValue("note",note)
                .addValue("ref",ref.isEmpty()?null:ref).addValue("actor",actor.getUserId()).addValue("username",actor.getUsername()).addValue("version",input.version());
        var prior=db.queryForList("SELECT count_id id,("+EXACT+" AND actor_id=:actor AND physical_quantity=:qty AND reason_code=:reason AND BINARY note=BINARY :note AND related_transaction <=> :ref AND view_version=:version) sameRequest FROM mes_wh_physical_count WHERE request_id=:request",p);
        if(!prior.isEmpty()){
            if(((Number)prior.get(0).get("sameRequest")).intValue()!=1)throw new BusinessException(409,"该请求标识已用于其他盘点");
            return Map.of("countId",prior.get(0).get("id"),"replayed",true);
        }
        var r=account(k);
        if(!version(r).equals(input.version()))throw new BusinessException(409,"库存、流水或盘点记录已变化，请刷新后重新核对");
        BigDecimal difference=quantity.subtract((BigDecimal)r.get("bookQuantity"));
        if(difference.signum()!=0 && ("MATCH".equals(input.reason()) || note.isBlank()))
            throw new BusinessException(400,"账实不同，请选择原因并填写现场说明；尚未确定时可选待核查");
        if(!ref.isEmpty() && !Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_wh_ledger WHERE "+EXACT+" AND transaction_no=:ref AND direction<>0 AND basis IN ('INVENTORY','DIMENSIONS'))",p,Boolean.class)))
            throw new BusinessException(400,"关联流水不属于本物料、仓库、批次和库位");
        p.addValue("book",r.get("bookQuantity")).addValue("expected",((Number)r.get("unresolved")).longValue()==0?r.get("expected"):null)
                .addValue("inc",r.get("incoming")).addValue("outs",r.get("outgoing")).addValue("tail",r.get("ledgerTail"));
        db.update("""
            INSERT INTO mes_wh_physical_count(request_id,material_id,warehouse_code,location_code,batch_no,book_quantity,physical_quantity,
              ledger_expected,incoming,outgoing,ledger_tail,view_version,reason_code,note,related_transaction,actor_id,actor_name)
            VALUES(:request,:mat,:wh,:loc,:lot,:book,:qty,:expected,:inc,:outs,:tail,:version,:reason,:note,:ref,:actor,:username)
            """,p);
        return Map.of("countId",Objects.requireNonNull(db.queryForObject("SELECT count_id FROM mes_wh_physical_count WHERE request_id=:request",p,Long.class)),
                "difference",difference,"replayed",false);
    }
}
