package com.upc.computer.modules.planning;

import com.upc.computer.common.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import com.upc.computer.entity.ProductionPlan;
import com.upc.computer.entity.ProductionPlanItem;

import java.math.BigDecimal;
import java.util.*;

/** Shared demand invariant. Call inside the same transaction as the plan/item write. */
@Service
public class OrderLineAllocationGuard {
    private final JdbcTemplate db;
    public OrderLineAllocationGuard(JdbcTemplate db) { this.db=db; }

    public void lockOrders(List<String> orderNos) {
        var identities=new TreeMap<Long,String>();
        for(String no:orderNos.stream().filter(Objects::nonNull).distinct().toList()) {
            var ids=db.queryForList("SELECT order_id FROM customer_order WHERE order_no=?",Long.class,no);
            if(ids.size()!=1) throw changed();
            identities.put(ids.get(0),no);
        }
        for(var entry:identities.entrySet()) {
            var current=db.queryForList("SELECT order_no FROM customer_order WHERE order_id=? FOR UPDATE",String.class,entry.getKey());
            if(current.size()!=1 || !Objects.equals(current.get(0),entry.getValue())) throw changed();
        }
    }

    public void lockOrderLine(Long lineId) {
        if(lineId==null) throw changed();
        var owners=db.queryForList("SELECT order_id FROM customer_order_item WHERE order_item_id=?",Long.class,lineId);
        if(owners.size()!=1 || owners.get(0)==null) throw changed();
        Long owner=owners.get(0);
        if(db.queryForList("SELECT order_id FROM customer_order WHERE order_id=? FOR UPDATE",owner).isEmpty()) throw changed();
        var current=db.queryForList("SELECT order_id FROM customer_order_item WHERE order_item_id=? FOR UPDATE",Long.class,lineId);
        if(current.size()!=1 || !Objects.equals(owner,current.get(0))) throw changed();
    }

    public void requireCapacity(Long lineId,BigDecimal requested) {
        check(lineId,null,requested);
    }

    public void requireReplacementCapacity(Long lineId,Long planItemId,BigDecimal requested) {
        if(planItemId==null) throw new BusinessException(409,"计划明细已变化，请刷新");
        check(lineId,planItemId,requested);
    }

    /** Raw CRUD and assistant CRUD share this boundary; a missing line is resolved before persistence. */
    public void preparePlanItemWrite(ProductionPlanItem proposed,boolean update) {
        ItemState before=update ? item(proposed.getPlanItemId(),false) : null;
        var planIds=new TreeSet<Long>();
        if(proposed.getPlanId()==null) throw changed();
        planIds.add(proposed.getPlanId());
        if(before!=null) planIds.add(before.plan());
        var lineIds=new HashSet<Long>();
        if(proposed.getOrderItemId()!=null) lineIds.add(proposed.getOrderItemId());
        if(before!=null && before.line()!=null) lineIds.add(before.line());
        var headers=lockCrudOrders(planIds,lineIds,List.of());
        if(before!=null && !before.equals(item(before.id(),true))) throw changed();
        HeaderState target=headers.get(proposed.getPlanId());
        Long line=resolveLine(target.order(),proposed.getMaterialId(),proposed.getOrderItemId());
        proposed.setOrderItemId(line);
        if(!cancelled(target.status()) && !cancelled(proposed.getItemStatus())) {
            if(before!=null && Objects.equals(before.line(),line))
                requireReplacementCapacity(line,before.id(),proposed.getPlannedQuantity());
            else requireCapacity(line,proposed.getPlannedQuantity());
        }
    }

    /** Restoring a cancelled header restores all its effective items at once. */
    public void validatePlanUpdate(ProductionPlan proposed) {
        if(proposed.getPlanId()==null) throw changed();
        var extra=new ArrayList<Long>();
        if(proposed.getSourceOrderId()!=null) extra.add(proposed.getSourceOrderId());
        lockCrudOrders(Set.of(proposed.getPlanId()),Set.of(),extra);
        var items=db.query("SELECT plan_item_id,plan_id,order_item_id,material_id,planned_quantity,item_status FROM production_plan_item WHERE plan_id=? ORDER BY plan_item_id FOR UPDATE",
                (rs,n)->new ItemState(rs.getLong(1),rs.getLong(2),rs.getObject(3,Long.class),rs.getObject(4,Long.class),rs.getBigDecimal(5),rs.getString(6)),proposed.getPlanId());
        if(cancelled(proposed.getPlanStatus())) return;
        var requested=new TreeMap<Long,BigDecimal>();
        for(var row:items) {
            if(cancelled(row.status())) continue;
            // Historical orphan items require review rather than silently changing their source identity.
            if(row.line()==null || row.quantity()==null || row.quantity().signum()<=0) throw changed();
            Long line=resolveLine(proposed.getSourceOrderId(),row.material(),row.line());
            requested.merge(line,row.quantity(),BigDecimal::add);
        }
        for(var request:requested.entrySet()) {
            Long line=request.getKey();lockOrderLine(line);
            rejectUnlinkedAllocations(line,proposed.getPlanId());
            var demands=db.query("SELECT quantity,item_status FROM customer_order_item WHERE order_item_id=? FOR UPDATE",
                    (rs,n)->new Demand(rs.getBigDecimal(1),rs.getString(2)),line);
            if(demands.isEmpty() || demands.get(0).quantity()==null || cancelled(demands.get(0).status())) throw changed();
            var others=db.query("""
                SELECT i.planned_quantity,i.item_status,p.plan_status FROM production_plan_item i
                LEFT JOIN production_plan p ON p.plan_id=i.plan_id
                WHERE i.order_item_id=? AND i.plan_id<>? ORDER BY i.plan_item_id FOR UPDATE
                """,(rs,n)->new Allocation(null,rs.getBigDecimal(1),rs.getString(2),rs.getString(3)),line,proposed.getPlanId());
            BigDecimal total=request.getValue();
            for(var row:others) if(!cancelled(row.itemStatus()) && !cancelled(row.planStatus())) {
                if(row.quantity()==null) throw changed();
                total=total.add(row.quantity().max(BigDecimal.ZERO));
            }
            if(total.compareTo(demands.get(0).quantity())>0)
                throw new BusinessException(409,"计划数量超过订单行剩余需求，请刷新后重新预览");
        }
    }

    private Long resolveLine(Long order,Long material,Long explicit) {
        if(order==null || material==null) throw changed();
        var matches=db.query("SELECT order_item_id FROM customer_order_item WHERE order_id=? AND material_id=? ORDER BY order_item_id FOR UPDATE",
                (rs,n)->rs.getLong(1),order,material);
        if(explicit!=null) {
            if(!matches.contains(explicit)) throw changed();
            return explicit;
        }
        if(matches.size()!=1) throw new BusinessException(409,"无法唯一确定计划来源订单行，请核对后重试");
        return matches.get(0);
    }

    private Map<Long,HeaderState> lockCrudOrders(Set<Long> plans,Set<Long> lines,List<Long> extraOrders) {
        var snapshots=new TreeMap<Long,HeaderState>();var orders=new TreeSet<Long>(extraOrders);
        for(Long id:plans) {
            HeaderState header=header(id,false);snapshots.put(id,header);
            if(header.order()!=null) orders.add(header.order());
        }
        for(Long line:lines) {
            var owners=db.queryForList("SELECT order_id FROM customer_order_item WHERE order_item_id=?",Long.class,line);
            if(owners.size()!=1 || owners.get(0)==null) throw changed();
            orders.add(owners.get(0));
        }
        // Old and new owners are locked in a stable order before any item/header row lock.
        for(Long order:orders) if(db.queryForList("SELECT order_id FROM customer_order WHERE order_id=? FOR UPDATE",order).isEmpty()) throw changed();
        var locked=new TreeMap<Long,HeaderState>();
        for(var entry:snapshots.entrySet()) {
            HeaderState current=header(entry.getKey(),true);
            if(!Objects.equals(entry.getValue().order(),current.order())) throw changed();
            locked.put(entry.getKey(),current);
        }
        return locked;
    }

    private HeaderState header(Long id,boolean lock) {
        var rows=db.query("SELECT source_order_id,plan_status FROM production_plan WHERE plan_id=?"+(lock?" FOR UPDATE":""),
                (rs,n)->new HeaderState(rs.getObject(1,Long.class),rs.getString(2)),id);
        if(rows.size()!=1) throw changed();return rows.get(0);
    }
    private ItemState item(Long id,boolean lock) {
        var rows=db.query("SELECT plan_item_id,plan_id,order_item_id,material_id,planned_quantity,item_status FROM production_plan_item WHERE plan_item_id=?"+(lock?" FOR UPDATE":""),
                (rs,n)->new ItemState(rs.getLong(1),rs.getLong(2),rs.getObject(3,Long.class),rs.getObject(4,Long.class),rs.getBigDecimal(5),rs.getString(6)),id);
        if(rows.size()!=1) throw changed();return rows.get(0);
    }
    private static BusinessException changed() {return new BusinessException(409,"计划或来源订单行已变化，请核对后重试");}
    private record HeaderState(Long order,String status) {}
    private record ItemState(Long id,Long plan,Long line,Long material,BigDecimal quantity,String status) {}

    private void check(Long lineId,Long replacedItem,BigDecimal requested) {
        if(requested==null || requested.signum()<=0) throw new BusinessException(400,"计划数量必须大于0");
        // The order row serializes every allocation writer, including urgent insertion and legacy APIs.
        lockOrderLine(lineId);
        rejectUnlinkedAllocations(lineId,null);
        var lines=db.query("SELECT quantity,item_status FROM customer_order_item WHERE order_item_id=? FOR UPDATE",
                (rs,n)->new Demand(rs.getBigDecimal(1),rs.getString(2)),lineId);
        if(lines.isEmpty() || lines.get(0).quantity()==null || cancelled(lines.get(0).status()))
            throw new BusinessException(409,"订单行已变化或不可排产，请重新预览");
        // Locking row reads are current reads on MySQL even if a repeatable-read snapshot already exists.
        // Do not use SUM ... FOR UPDATE: retain each row's identity and cancellation evidence.
        var allocations=db.query("""
            SELECT i.plan_item_id,i.planned_quantity,i.item_status,p.plan_status
            FROM production_plan_item i LEFT JOIN production_plan p ON p.plan_id=i.plan_id
            WHERE i.order_item_id=? ORDER BY i.plan_item_id FOR UPDATE
            """,(rs,n)->new Allocation(rs.getLong(1),rs.getBigDecimal(2),rs.getString(3),rs.getString(4)),lineId);
        BigDecimal allocated=BigDecimal.ZERO;
        boolean replacementFound=replacedItem==null;
        for(var row:allocations) {
            if(Objects.equals(replacedItem,row.id())) { replacementFound=true; continue; }
            if(cancelled(row.itemStatus()) || cancelled(row.planStatus())) continue;
            if(row.quantity()==null) throw new BusinessException(409,"历史计划数量缺失，请核对后重新预览");
            allocated=allocated.add(row.quantity().max(BigDecimal.ZERO));
        }
        if(!replacementFound) throw new BusinessException(409,"计划明细与订单行不一致，请刷新");
        if(allocated.add(requested).compareTo(lines.get(0).quantity())>0)
            throw new BusinessException(409,"计划数量超过订单行剩余需求，请刷新后重新预览");
    }

    private static boolean cancelled(String status) {
        return status!=null && Set.of("CANCELLED","CANCELED").contains(status.trim().toUpperCase(Locale.ROOT));
    }
    private void rejectUnlinkedAllocations(Long lineId,Long excludedPlan) {
        var rows=db.query("""
            SELECT i.plan_id,i.item_status,p.plan_status FROM production_plan_item i
            JOIN production_plan p ON p.plan_id=i.plan_id
            JOIN customer_order_item l ON l.order_id=p.source_order_id
                AND (l.material_id=i.material_id OR i.material_id IS NULL)
            WHERE l.order_item_id=? AND i.order_item_id IS NULL ORDER BY i.plan_item_id FOR UPDATE
            """,(rs,n)->new Allocation(rs.getObject(1,Long.class),null,rs.getString(2),rs.getString(3)),lineId);
        for(var row:rows) if(!Objects.equals(excludedPlan,row.id()) && !cancelled(row.itemStatus()) && !cancelled(row.planStatus()))
            throw new BusinessException(409,"历史计划缺少来源订单行，请核对后重新预览");
    }
    private record Demand(BigDecimal quantity,String status) {}
    private record Allocation(Long id,BigDecimal quantity,String itemStatus,String planStatus) {}
}
