package com.upc.computer.modules.planning;

import com.upc.computer.service.MesPlannerSchedulingService;
import com.upc.computer.service.MesSnapshotService;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.upc.computer.common.BusinessException;
import com.upc.computer.dto.LoginResponse;
import com.upc.computer.entity.ProductionPlanHistory;
import com.upc.computer.mapper.ProductionPlanHistoryMapper;
import com.upc.computer.modules.messaging.TrainingEvents;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.*;
import static com.upc.computer.modules.planning.PlanRescheduleData.*;

@Service
public class PlanRescheduleService {
    public record Scenario(String type,LocalDate effectiveDate,LocalDate recoveryDate,Long materialId,
                           BigDecimal availableLimit,String equipmentCode,Long urgentLineId) {}
    public record Confirmation(Scenario scenario,String reviewVersion,String reason) {}
    record ProposedPlan(String orderNo,long lineId,String product,BigDecimal quantity,LocalDate start,LocalDate end,List<Slot> slots) {}
    public record Preview(String reviewVersion,boolean canConfirm,List<PlanRescheduleEngine.Change> plans,
                          List<PlanRescheduleEngine.OrderImpact> orders,ProposedPlan insertion,Map<String,Object> evidence,List<String> blockers) {}

    private final PlanRescheduleData data;
    private final JdbcTemplate db;
    private final MesPlannerSchedulingService scheduling;
    private final ProductionPlanHistoryMapper history;
    private final ObjectMapper json;
    private final MesSnapshotService snapshots;
    private final ObjectProvider<TrainingEvents> events;
    @org.springframework.beans.factory.annotation.Autowired
    private OrderLineAllocationGuard allocationGuard;
    public PlanRescheduleService(PlanRescheduleData data,JdbcTemplate db,MesPlannerSchedulingService scheduling,ProductionPlanHistoryMapper history,
                                 ObjectMapper json,MesSnapshotService snapshots,ObjectProvider<TrainingEvents> events) {
        this.data=data;this.db=db;this.scheduling=scheduling;this.history=history;this.json=json;this.snapshots=snapshots;this.events=events;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> options(String anchor) {
        Book book=data.readBook(); Plan p=book.anchor(anchor);
        var allocated=book.allocated();
        var lines=book.lines().values().stream().filter(Line::canInsert).filter(l->l.quantity().compareTo(allocated.getOrDefault(l.id(),BigDecimal.ZERO))>0)
                .map(l->Map.of("id",l.id(),"orderNo",l.orderNo(),"product",l.product(),"remaining",l.quantity().subtract(allocated.getOrDefault(l.id(),BigDecimal.ZERO)))).toList();
        var preferred=db.queryForList("SELECT DISTINCT b.child_material_id FROM production_plan_item i JOIN bom b ON b.parent_material_id=i.material_id WHERE i.plan_id=? AND b.status=1 ORDER BY b.child_material_id",Long.class,p.id());
        return Map.of("materials",data.materials(),"planMaterials",preferred,"machines",data.machines(),"urgentLines",lines,
                "planMachines",p.slots().stream().map(Slot::machine).filter(Objects::nonNull).distinct().toList(),
                "today",LocalDate.now(ZoneId.of("Asia/Shanghai")));
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Preview preview(String anchor,Scenario scenario) {return calculate(anchor,scenario);}

    private Preview calculate(String anchor,Scenario s) {
        if(s==null || s.type()==null || s.effectiveDate()==null) throw new BusinessException(400,"请选择异常类型和生效日期");
        if(s.recoveryDate()!=null && !s.recoveryDate().isAfter(s.effectiveDate())) throw new BusinessException(400,"恢复日期须晚于生效日期");
        Book book=data.readBook(); book.anchor(anchor);
        var engine=new PlanRescheduleEngine(book,s);
        var machines=data.machines();
        Object inputs;
        switch(s.type()) {
            case "SHORTAGE" -> {
                if(s.materialId()==null || (s.availableLimit()!=null && s.availableLimit().signum()<0)) throw new BusinessException(400,"请选择物料，可用量须大于或等于零");
                Material m=data.materials().stream().filter(x->x.id()==s.materialId()).findFirst().orElseThrow(()->new BusinessException(409,"物料或有效 BOM 已变化"));
                var bom=data.usage(m.id());inputs=List.of(m,bom);engine.shortage(m,bom);
            }
            case "EQUIPMENT" -> {
                Machine m=machines.stream().filter(x->x.code().equals(s.equipmentCode())).findFirst().orElseThrow(()->new BusinessException(409,"设备已变化，请重新选择实际设备"));
                inputs=m;engine.outage(m);
            }
            case "URGENT" -> {
                Line l=book.lines().get(s.urgentLineId());
                if(l==null || !l.canInsert()) throw new BusinessException(409,"紧急订单行已变化或不可排产");
                var qty=l.quantity().subtract(book.allocated().getOrDefault(l.id(),BigDecimal.ZERO));
                if(qty.signum()<=0)throw new BusinessException(409,"该订单行已排足，请刷新，可避免重复插单");
                var route=data.route(l.material());var materials=data.urgentMaterials(l.material(),s.effectiveDate(),qty);
                inputs=List.of(l,qty,route,machines,materials);
                engine.insert(l,qty,route,machines,materials);
                for(var material:materials) engine.checkDisplacedStock(material,data.usage(material.id()));
            }
            default -> throw new BusinessException(400,"不支持的重排类型");
        }
        engine.schedule();
        var affectedMachines=engine.checkMachines(machines);
        var changes=List.copyOf(engine.changes.values());
        var orders=engine.orders();
        var r=engine.rush;
        var insert=r==null?null:new ProposedPlan(r.line().orderNo(),r.line().id(),r.line().product(),r.quantity(),r.start(),r.end(),r.slots());
        // Bind the displayed scenario, actual plan versions, equipment windows, orders and exact proposed result.
        var revision=signature(Arrays.asList(anchor,s,book.plans().values().stream().filter(Plan::active).toList(),
                inputs,affectedMachines,changes,orders,insert,engine.evidence,engine.blockers));
        return new Preview(revision,engine.blockers.isEmpty()&&(!changes.isEmpty()||insert!=null),changes,orders,insert,engine.evidence,engine.blockers);
    }
    private String signature(Object facts) {
        try {
            byte[] bytes=json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsBytes(facts);
            return "RP1-"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch(JsonProcessingException|NoSuchAlgorithmException ex){throw new IllegalStateException("无法生成重排预览版本",ex);}
    }

    // The primary's serializable transaction protects both the version check and the input ranges (including new bookings).
    @Transactional(isolation=Isolation.SERIALIZABLE,timeout=45)
    public Map<String,Object> confirm(String anchor,Confirmation input,LoginResponse actor) {
        if(input==null || input.reviewVersion()==null || !input.reviewVersion().matches("RP1-[a-f0-9]{64}"))
            throw new BusinessException(409,"请先生成重排预览");
        String reason=input.reason()==null?"":input.reason().strip();
        if(reason.isEmpty()||reason.length()>500)throw new BusinessException(400,"请填写 1 至 500 字的调整原因");
        if(input.scenario()!=null && "URGENT".equals(input.scenario().type()))
            allocationGuard.lockOrderLine(input.scenario().urgentLineId());
        if(db.queryForList("SELECT plan_id FROM production_plan WHERE plan_no=? FOR UPDATE",anchor).isEmpty())
            throw new BusinessException(409,"原计划已变化，请重新预览");
        Preview fresh=calculate(anchor,input.scenario());
        if(!fresh.reviewVersion().equals(input.reviewVersion()))
            throw new BusinessException(409,"计划版本、订单或资源条件已变化，请重新预览后确认");
        if(!fresh.canConfirm())throw new BusinessException(409,"当前方案没有可确认的调整或仍需补充条件");
        String inserted=null;
        if(fresh.insertion()!=null) inserted=insertRush(fresh.insertion(),reason,actor);
        var audit=new LinkedHashMap<String,Object>();
        audit.put("confirmedUserId",actor.getUserId());audit.put("confirmedBy",actor.getUsername());
        audit.put("scenario",input.scenario());audit.put("reviewVersion",fresh.reviewVersion());audit.put("evidence",fresh.evidence());
        audit.put("plans",fresh.plans());audit.put("orders",fresh.orders());audit.put("insertion",fresh.insertion());audit.put("insertedPlanNo",inserted);
        String snapshot;
        try {snapshot=json.writeValueAsString(audit);}catch(JsonProcessingException ex){throw new IllegalStateException("无法保存重排依据",ex);}
        for(var change:fresh.plans()) {
            String version=MesPlannerSchedulingService.nextVersion(change.version());
            int rows=db.update("""
                UPDATE production_plan SET planned_start_date=?,planned_end_date=?,version_no=?,adjust_reason=?,updated_at=CURRENT_TIMESTAMP
                WHERE plan_id=? AND version_no <=> ?
                """,change.newStart(),change.newEnd(),version,reason,change.planId(),change.version());
            if(rows!=1)throw new BusinessException(409,"计划版本已变化，请重新预览");
            db.update("""
                UPDATE production_plan_item SET planned_start_date=DATE_ADD(planned_start_date,INTERVAL ? DAY),
                planned_end_date=DATE_ADD(planned_end_date,INTERVAL ? DAY) WHERE plan_id=? AND item_status <> 'CANCELLED'
                """,change.shiftDays(),change.shiftDays(),change.planId());
            db.update("""
                UPDATE production_plan_schedule SET planned_start=DATE_ADD(planned_start,INTERVAL ? DAY),
                planned_end=DATE_ADD(planned_end,INTERVAL ? DAY) WHERE plan_id=?
                """,change.shiftDays(),change.shiftDays(),change.planId());
            record(change.planId(),change.planNo(),version,reason,actor.getUsername(),snapshot);
        }
        if(inserted!=null) {
            Long id=db.queryForObject("SELECT plan_id FROM production_plan WHERE plan_no=?",Long.class,inserted);
            record(id,inserted,"V1",reason,actor.getUsername(),snapshot);
        }
        var bus=events.getIfAvailable();
        if(bus!=null) bus.notice("production.plan.rescheduled",anchor,"PLANNER","","生产计划重排已确认",
                "已保存重排日期与版本记录。","/production/plan?tab=plans","plan",Map.of("planNo",anchor));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit(){snapshots.invalidateSnapshotCache();}
        });
        return Map.of("updatedPlans",fresh.plans().size(),"insertedPlanNo",Objects.toString(inserted,""),"confirmedBy",actor.getUsername());
    }

    private String insertRush(ProposedPlan p,String reason,LoginResponse actor) {
        allocationGuard.requireCapacity(p.lineId(),p.quantity());
        String no=scheduling.nextPlanNo();
        String prefix=no.substring(0,8);
        int suffix=Integer.parseInt(no.substring(8));
        while(Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM production_plan_history WHERE plan_no=?)
                    OR EXISTS(SELECT 1 FROM production_plan WHERE plan_no=? OR parent_plan_no=?)
                """,Boolean.class,no,no,no))) no=prefix+String.format("%03d",++suffix);
        // Older imports can contain schedules/history for a deleted header. Do not attach them to a new batch.
        Long reservedId=db.queryForObject("""
            SELECT CASE WHEN refs.highest > live.highest THEN refs.highest + 1 ELSE NULL END
            FROM (SELECT COALESCE(MAX(plan_id),0) highest FROM production_plan) live
            CROSS JOIN (SELECT GREATEST(COALESCE((SELECT MAX(plan_id) FROM production_plan_schedule),0),
                    COALESCE((SELECT MAX(plan_id) FROM production_plan_history),0),
                    COALESCE((SELECT MAX(plan_id) FROM production_plan_item),0),
                    COALESCE((SELECT MAX(plan_id) FROM work_order),0)) highest) refs
            """,Long.class);
        db.update("""
            INSERT INTO production_plan(plan_id,plan_no,plan_name,source_order_id,planned_start_date,planned_end_date,priority,plan_status,planner_id,version_no,adjust_reason,scheduling_mode)
            SELECT ?,?,?,order_id,?,?,'URGENT','DRAFT',?,'V1',?,'URGENT' FROM customer_order_item WHERE order_item_id=?
            """,reservedId,no,"紧急插单 "+p.orderNo(),p.start(),p.end(),actor.getUserId(),reason,p.lineId());
        Long id=db.queryForObject("SELECT plan_id FROM production_plan WHERE plan_no=?",Long.class,no);
        db.update("""
            INSERT INTO production_plan_item(plan_id,order_item_id,material_id,planned_quantity,completed_quantity,planned_start_date,planned_end_date,item_status)
            SELECT ?,order_item_id,material_id,?,0,?,?,'PENDING' FROM customer_order_item WHERE order_item_id=?
            """,id,p.quantity(),p.start(),p.end(),p.lineId());
        int sort=0;
        for(Slot row:p.slots()) db.update("""
            INSERT INTO production_plan_schedule(plan_id,step_id,step_no,step_name,workshop,equipment_id,equipment_code,planned_quantity,planned_start,planned_end,standard_hours,sort_no)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
            """,id,row.stepId(),row.stepNo(),row.name(),row.workshop(),row.machineId(),row.machine(),p.quantity(),row.start(),row.end(),row.hours(),++sort);
        return no;
    }

    private void record(long id,String no,String version,String reason,String username,String snapshot) {
        var h=new ProductionPlanHistory();h.setPlanId(id);h.setPlanNo(no);h.setVersionNo(version);h.setActionType("RESCHEDULE");
        h.setReason(reason);h.setOperatorName(username);h.setCreatedAt(LocalDateTime.now());h.setSnapshotJson(snapshot);history.insertHistory(h);
    }
}
