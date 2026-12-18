package com.upc.computer.modules.warehouse;

import com.upc.computer.modules.planning.PlanRescheduleData;
import com.upc.computer.service.MesRuntimeStore;

import com.upc.computer.common.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.math.*;
import java.time.LocalDate;
import java.util.*;
import static com.upc.computer.modules.planning.PlanRescheduleData.Usage;

@Service
public class WarehouseMaterialImpact {
    private final JdbcTemplate db;
    private final PlanRescheduleData plans;
    private final MesRuntimeStore runtime;
    public WarehouseMaterialImpact(JdbcTemplate db,PlanRescheduleData plans,MesRuntimeStore runtime){
        this.db=db;this.plans=plans;this.runtime=runtime;
    }
    record Line(long id,long plan,long product,String planNo,LocalDate needOn,BigDecimal quantity,BigDecimal done,String status,String planStatus) {}
    record Job(long id,String no,Long plan,Long line,long product,String planNo,LocalDate needOn,
               BigDecimal quantity,BigDecimal done,String status,BigDecimal posted) {}
    record Demand(String planNo,String workOrder,Long lineId,LocalDate needOn,BigDecimal need,String basis,boolean issued,boolean tentative) {}
    record Allocation(Demand source,BigDecimal availableBefore,BigDecimal covered,BigDecimal shortage) {}
    private record Group(long plan,long product) {}
    private record TaskQty(BigDecimal required,BigDecimal issued) {
        TaskQty plus(TaskQty t){return new TaskQty(required.add(t.required),issued.add(t.issued));}
    }
    static BigDecimal bomDemand(List<Usage> usages,long parent,LocalDate date,BigDecimal quantity){
        BigDecimal total=BigDecimal.ZERO;
        for(Usage b:usages)if(b.parent()==parent && b.on(date))
            total=total.add(quantity.max(BigDecimal.ZERO).multiply(b.quantity()).multiply(BigDecimal.ONE.add(b.loss())).setScale(0,RoundingMode.CEILING));
        return total;
    }
    static List<Allocation> allocate(BigDecimal onHand,List<Demand> needs){
        BigDecimal left=onHand.max(BigDecimal.ZERO);
        var ordered=needs.stream().filter(n->n.need().signum()>0).sorted(Comparator.comparing(Demand::issued).reversed()
                .thenComparing(Demand::tentative)
                .thenComparing(Demand::needOn,Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Demand::planNo,Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Demand::workOrder,Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Demand::lineId,Comparator.nullsLast(Comparator.naturalOrder()))).toList();
        List<Allocation> rows=new ArrayList<>();
        for(Demand d:ordered){BigDecimal covered=left.min(d.need());rows.add(new Allocation(d,left,covered,d.need().subtract(covered)));left=left.subtract(covered);}
        return rows;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> inspect(long material) {
        var mats=db.queryForList("SELECT material_code code,material_name name,unit FROM material WHERE material_id=?",material);
        if(mats.isEmpty())throw new BusinessException(404,"物料不存在");
        var mat=mats.get(0);String code=mat.get("code").toString();
        BigDecimal pool=db.queryForObject("SELECT COALESCE(SUM(quantity_available),0) FROM inventory WHERE material_id=? AND inventory_status='NORMAL'",BigDecimal.class,material);
        var bom=plans.usage(material); LocalDate today=LocalDate.now();
        List<Line> lines=db.query("""
            SELECT l.plan_item_id,p.plan_id,l.material_id,p.plan_no,COALESCE(l.planned_start_date,p.planned_start_date),
                l.planned_quantity,COALESCE(l.completed_quantity,0),l.item_status,p.plan_status
            FROM production_plan_item l JOIN production_plan p ON p.plan_id=l.plan_id
            WHERE p.plan_status NOT IN ('COMPLETED','CLOSED','CANCELLED','CANCELED') AND l.item_status NOT IN ('CANCELLED','CANCELED')
            """,(r,n)->new Line(r.getLong(1),r.getLong(2),r.getLong(3),r.getString(4),r.getObject(5,LocalDate.class),
                    r.getBigDecimal(6),r.getBigDecimal(7),r.getString(8),r.getString(9)));
        List<Job> jobs=db.query("""
            SELECT w.work_order_id,w.work_order_no,w.plan_id,w.plan_item_id,w.material_id,p.plan_no,
               COALESCE(DATE(w.planned_start_time),p.planned_start_date),w.planned_quantity,COALESCE(w.completed_quantity,0),w.status,
               COALESCE(issued.qty,0) FROM work_order w LEFT JOIN production_plan p ON p.plan_id=w.plan_id
               LEFT JOIN (SELECT related_work_order_id,SUM(quantity) qty FROM inventory_transaction
                       WHERE material_id=? AND transaction_type='MATERIAL_OUT' GROUP BY related_work_order_id) issued ON issued.related_work_order_id=w.work_order_id
            WHERE w.status NOT IN ('CANCELLED','CANCELED') AND (p.plan_id IS NULL OR p.plan_status NOT IN ('COMPLETED','CLOSED','CANCELLED','CANCELED'))
            """,(r,n)->new Job(r.getLong(1),r.getString(2),r.getObject(3,Long.class),r.getObject(4,Long.class),r.getLong(5),
                    r.getString(6),r.getObject(7,LocalDate.class),r.getBigDecimal(8),r.getBigDecimal(9),r.getString(10),r.getBigDecimal(11)),material);
        var notes=new LinkedHashSet<String>();var tasks=new HashMap<String,TaskQty>();var seen=new HashSet<String>();
        for(var t:runtime.loadReadOnly().getIssueTasks()){
            if(!code.equals(t.get("materialCode")) || "已取消".equals(t.get("status")))continue;
            String no=Objects.toString(t.get("workOrderId"),"").strip(), id=Objects.toString(t.get("id"),"").strip();
            if(id.isEmpty() || no.isEmpty()){notes.add("有领料任务缺少工单或任务编号，无法归属");continue;}
            if(!seen.add(id)){notes.add("领料任务 "+id+" 重复，已按任务号去重");continue;}
            try {
                var qty=new TaskQty(new BigDecimal(Objects.toString(t.get("requiredQty"),"")),new BigDecimal(Objects.toString(t.get("issuedQty"),"0")));
                if(qty.required.signum()<0 || qty.issued.signum()<0)throw new NumberFormatException();
                tasks.merge(no,qty,TaskQty::plus);
            }catch(NumberFormatException ex){notes.add(no+" 的领料数量待核对");}
        }
        var groups=new HashMap<Group,List<Line>>();
        for(Line l:lines)groups.computeIfAbsent(new Group(l.plan,l.product),unused->new ArrayList<>()).add(l);
        var allocated=new HashMap<Long,BigDecimal>();var ambiguous=new HashSet<Group>();var needs=new ArrayList<Demand>();
        for(Job w:jobs){
            if(w.plan!=null){
                Group g=new Group(w.plan,w.product);List<Line> candidates=groups.getOrDefault(g,List.of());
                Line matched=w.line==null?(candidates.size()==1?candidates.get(0):null):candidates.stream().filter(l->l.id==w.line).findFirst().orElse(null);
                if(matched!=null)allocated.merge(matched.id,w.quantity,BigDecimal::add);
                else if(!candidates.isEmpty())ambiguous.add(g);
            }
            if(Set.of("COMPLETED","CLOSED","QC_PENDING").contains(w.status))continue;
            var t=tasks.get(w.no);BigDecimal need;String basis;
            if(t!=null){
                need=t.required.subtract(t.issued.min(w.posted)).max(BigDecimal.ZERO);basis="工单领料需求扣除已领";
                if(t.issued.compareTo(w.posted)!=0)notes.add(w.no+" 的领料登记与出库流水不一致，暂按两者均能佐证的已领量估算，请复核");
            }else{
                LocalDate date=w.needOn==null?today:w.needOn;
                BigDecimal outstanding=bomDemand(bom,w.product,date,w.quantity).subtract(w.posted).max(BigDecimal.ZERO);
                need=outstanding.min(bomDemand(bom,w.product,date,w.quantity.subtract(w.done)));basis="工单未完工量与有效 BOM 估算，已核对领料流水";
            }
            if(need.signum()>0)needs.add(new Demand(w.planNo,w.no,w.line,w.needOn,need,basis,true,false));
        }
        for(Line l:lines){
            if(Set.of("COMPLETED","CLOSED").contains(l.status))continue;
            LocalDate date=l.needOn==null || l.needOn.isBefore(today)?today:l.needOn;
            BigDecimal unissued=l.quantity.subtract(l.done.max(allocated.getOrDefault(l.id,BigDecimal.ZERO))).max(BigDecimal.ZERO);
            BigDecimal need=bomDemand(bom,l.product,date,unissued);
            if(need.signum()<=0)continue;
            if(ambiguous.contains(new Group(l.plan,l.product))){notes.add(l.planNo+" 有工单无法唯一对应计划行，未下达部分需核对");continue;}
            boolean tentative=Set.of("DRAFT","SUBMITTED").contains(l.planStatus);
            String basis=tentative?"草案或待审计划，按有效 BOM 预估":"未下达计划余量 × 有效 BOM（含损耗）";
            needs.add(new Demand(l.planNo,null,l.id,l.needOn,need,basis,false,tentative));
        }
        var allocations=allocate(pool,needs);
        long affected=allocations.stream().filter(r->r.shortage.signum()>0 && r.source.planNo!=null).map(r->r.source.planNo).distinct().count();
        return Map.of("material",mat,"available",pool,"rows",allocations,"affectedPlans",affected,"notes",notes,"asOf",today);
    }
}
