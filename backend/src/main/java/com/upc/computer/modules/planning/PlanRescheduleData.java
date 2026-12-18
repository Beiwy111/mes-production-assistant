package com.upc.computer.modules.planning;

import com.upc.computer.common.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@Repository
public class PlanRescheduleData {
    record Line(long id, long orderId, String orderNo, String orderStatus, String status, long material,
                String product, BigDecimal quantity, LocalDate due) {
        boolean canInsert() {
            return Set.of("APPROVED","PLAN_PENDING","PLANNED").contains(orderStatus)
                    && !Set.of("CANCELLED","DELIVERED","PRODUCING").contains(status);
        }
    }
    record Item(long id, Long lineId, long material, BigDecimal quantity, BigDecimal completed,
                LocalDate start, LocalDate end, String status) {}
    record Slot(Long stepId, int stepNo, String name, Long machineId, String machine, String workshop,
                LocalDateTime start, LocalDateTime end, BigDecimal hours) {
        boolean usable() { return machine != null && !machine.isBlank() && start != null && end != null && end.isAfter(start); }
    }
    record Plan(long id, String no, String version, String status, LocalDate start, LocalDate end, boolean workIssued,
                List<Item> items, List<Slot> slots) {
        boolean active() { return !Set.of("COMPLETED","CANCELLED","CANCELED").contains(status); }
        boolean movable() {
            return !workIssued && Set.of("DRAFT","PUBLISHED","ADJUSTED").contains(status)
                    && items.stream().filter(i -> !"CANCELLED".equals(i.status)).allMatch(i -> "PENDING".equals(i.status) && i.completed.signum() == 0);
        }
        boolean dated() { return start != null && end != null && !end.isBefore(start); }
    }
    record Book(Map<Long, Plan> plans, Map<Long, Line> lines) {
        Plan anchor(String no) {
            Plan p=plans.values().stream().filter(plan -> plan.no.equals(no)).findFirst()
                    .orElseThrow(() -> new BusinessException(404,"计划不存在，请刷新列表"));
            if(!p.active()) throw new BusinessException(409,"该计划已结束，不能发起重排");
            return p;
        }
        Map<Long, BigDecimal> allocated() {
            Map<Long,BigDecimal> totals = new HashMap<>();
            for (var p : plans.values()) if (!Set.of("CANCELLED","CANCELED").contains(p.status))
                for (var i : p.items) if (i.lineId != null && !"CANCELLED".equals(i.status))
                    totals.merge(i.lineId, i.quantity, BigDecimal::add);
            return totals;
        }
    }
    record Material(long id,String code,String name,String unit,BigDecimal available) {}
    public record Usage(long parent,BigDecimal quantity,BigDecimal loss,LocalDate from,LocalDate until) {
        public boolean on(LocalDate day) { return (from==null || !day.isBefore(from)) && (until==null || !day.isAfter(until)); }
    }
    record Machine(long id,String code,String name,String type,String workshop,String status) {}
    record Step(long id,int number,String name,String type,BigDecimal hours) {}
    record Need(long id,String code,String unit,BigDecimal demand,BigDecimal available) {}

    private final JdbcTemplate db;
    PlanRescheduleData(JdbcTemplate db) { this.db=db; }
    private static LocalDate day(ResultSet r,String key) throws SQLException {return r.getObject(key,LocalDate.class);}
    private static LocalDateTime time(ResultSet r,String key) throws SQLException {return r.getObject(key,LocalDateTime.class);}

    Book readBook() {
        Map<Long,Plan> plans = new LinkedHashMap<>();
        db.query("""
            SELECT p.plan_id,p.plan_no,p.version_no,p.plan_status,p.planned_start_date,p.planned_end_date,
                   EXISTS(SELECT 1 FROM work_order w WHERE w.plan_id=p.plan_id AND w.status NOT IN ('CANCELLED','CANCELED')) issued
            FROM production_plan p ORDER BY p.plan_id
            """, (org.springframework.jdbc.core.RowCallbackHandler) r -> {
            long id=r.getLong("plan_id");
            plans.put(id,new Plan(id,r.getString("plan_no"),r.getString("version_no"),r.getString("plan_status"),
                    day(r,"planned_start_date"),day(r,"planned_end_date"),r.getBoolean("issued"),new ArrayList<>(),new ArrayList<>()));
        });
        db.query("""
            SELECT plan_item_id,plan_id,order_item_id,material_id,planned_quantity,COALESCE(completed_quantity,0) completed,
                   planned_start_date,planned_end_date,item_status FROM production_plan_item ORDER BY plan_id,plan_item_id
            """,(org.springframework.jdbc.core.RowCallbackHandler) r -> {
            Plan p=plans.get(r.getLong("plan_id"));
            if (p!=null) p.items.add(new Item(r.getLong("plan_item_id"),r.getObject("order_item_id",Long.class),r.getLong("material_id"),
                    r.getBigDecimal("planned_quantity"),r.getBigDecimal("completed"),day(r,"planned_start_date"),day(r,"planned_end_date"),r.getString("item_status")));
        });
        db.query("""
            SELECT s.plan_id,s.step_id,s.step_no,s.step_name,s.equipment_id,COALESCE(e.equipment_code,NULLIF(s.equipment_code,'')) machine,
                   s.workshop,s.planned_start,s.planned_end,s.standard_hours FROM production_plan_schedule s
            LEFT JOIN equipment e ON e.equipment_id=s.equipment_id ORDER BY s.plan_id,s.sort_no,s.schedule_id
            """,(org.springframework.jdbc.core.RowCallbackHandler) r -> {
            Plan p=plans.get(r.getLong("plan_id"));
            if(p!=null && p.active()) p.slots.add(new Slot(r.getObject("step_id",Long.class),r.getInt("step_no"),r.getString("step_name"),
                    r.getObject("equipment_id",Long.class),r.getString("machine"),r.getString("workshop"),
                    time(r,"planned_start"),time(r,"planned_end"),r.getBigDecimal("standard_hours")));
        });
        Map<Long,Line> lines=new LinkedHashMap<>();
        db.query("""
            SELECT i.order_item_id,i.order_id,o.order_no,o.audit_status,i.item_status,i.material_id,i.product_name,
                   i.quantity,COALESCE(i.delivery_date,o.required_delivery_date) due
            FROM customer_order_item i JOIN customer_order o ON o.order_id=i.order_id ORDER BY i.order_id,i.order_item_id
            """,(org.springframework.jdbc.core.RowCallbackHandler) r -> {
            var line=new Line(r.getLong("order_item_id"),r.getLong("order_id"),r.getString("order_no"),r.getString("audit_status"),
                    r.getString("item_status"),r.getLong("material_id"),r.getString("product_name"),r.getBigDecimal("quantity"),day(r,"due"));
            lines.put(line.id,line);
        });
        return new Book(plans,lines);
    }
    List<Material> materials() {
        return db.query("""
            SELECT m.material_id,m.material_code,m.material_name,m.unit,COALESCE(s.available,0) available FROM material m
            LEFT JOIN (SELECT material_id,SUM(quantity_available) available FROM inventory
                       WHERE inventory_status='NORMAL' GROUP BY material_id) s ON s.material_id=m.material_id
            WHERE EXISTS(SELECT 1 FROM bom b WHERE b.child_material_id=m.material_id AND b.status=1) ORDER BY m.material_code
            """,(r,n)->new Material(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),r.getBigDecimal(5)));
    }
    public List<Usage> usage(long material) {
        return db.query("""
            SELECT parent_material_id,quantity,COALESCE(loss_rate,0),effective_date,expire_date FROM bom
            WHERE child_material_id=? AND status=1 ORDER BY bom_id
            """,(r,n)->new Usage(r.getLong(1),r.getBigDecimal(2),r.getBigDecimal(3),r.getObject(4,LocalDate.class),r.getObject(5,LocalDate.class)),material);
    }
    List<Machine> machines() {
        return db.query("SELECT equipment_id,equipment_code,equipment_name,equipment_type,workshop,status FROM equipment ORDER BY equipment_code",
                (r,n)->new Machine(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
    }
    List<Step> route(long product) {
        return db.query("""
            SELECT step_id,step_no,step_name,standard_equipment_type,standard_work_hours FROM process_step
            WHERE status=1 AND route_id=(SELECT route_id FROM process_route WHERE material_id=? AND status=1 ORDER BY route_id DESC LIMIT 1)
            ORDER BY step_no,step_id
            """,(r,n)->new Step(r.getLong(1),r.getInt(2),r.getString(3),r.getString(4),r.getBigDecimal(5)),product);
    }
    List<Need> urgentMaterials(long product,LocalDate on,BigDecimal qty) {
        return db.query("""
            SELECT m.material_id,m.material_code,m.unit,CEIL(SUM(b.quantity*(1+COALESCE(b.loss_rate,0)))*?) demand,
                   COALESCE((SELECT SUM(i.quantity_available) FROM inventory i
                             WHERE i.material_id=m.material_id AND i.inventory_status='NORMAL'),0) available
            FROM bom b JOIN material m ON m.material_id=b.child_material_id
            WHERE b.parent_material_id=? AND b.status=1 AND (b.effective_date IS NULL OR b.effective_date<=?)
              AND (b.expire_date IS NULL OR b.expire_date>=?)
            GROUP BY m.material_id,m.material_code,m.unit ORDER BY m.material_code
            """,(r,n)->new Need(r.getLong(1),r.getString(2),r.getString(3),r.getBigDecimal(4),r.getBigDecimal(5)),qty,product,on,on);
    }
}
