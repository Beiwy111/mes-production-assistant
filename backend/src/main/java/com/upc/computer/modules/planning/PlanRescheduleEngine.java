package com.upc.computer.modules.planning;

import com.upc.computer.service.MesPlannerSchedulingService;

import com.upc.computer.common.BusinessException;
import static com.upc.computer.modules.planning.PlanRescheduleData.*;

import java.math.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Plans move in whole calendar days; an existing batch keeps its internal operation windows. */
final class PlanRescheduleEngine {
    record Change(long planId,String planNo,String version,LocalDate oldStart,LocalDate oldEnd,LocalDate newStart,
                  LocalDate newEnd,Long shiftDays,String cause) {}
    record Rush(Line line, BigDecimal quantity, List<Slot> slots) {
        LocalDate start(){return slots.isEmpty()?null:slots.get(0).start().toLocalDate();}
        LocalDate end(){return slots.isEmpty()?null:slots.get(slots.size()-1).end().toLocalDate();}
    }
    record LineImpact(long lineId,String product,LocalDate due,LocalDate oldReady,LocalDate newReady,
                      BigDecimal uncovered,Long lateDays,boolean affected) {}
    record OrderImpact(String orderNo,LocalDate oldReady,LocalDate newReady,List<LineImpact> lines) {}
    private record Use(String machine,LocalDateTime start,LocalDateTime end,String owner,boolean changed) {}
    private record Trigger(Long days,String reason) {}
    private final Book book;
    private final PlanRescheduleService.Scenario scenario;
    final Map<String,Object> evidence = new LinkedHashMap<>();
    final List<String> blockers = new ArrayList<>();
    final Map<Long,Change> changes = new LinkedHashMap<>();
    private final Map<Long,Trigger> direct = new HashMap<>();
    private final Map<String,List<Use>> calendar = new HashMap<>();
    private final List<Plan> active;
    Rush rush;

    PlanRescheduleEngine(Book book,PlanRescheduleService.Scenario scenario) {
        this.book=book; this.scenario=scenario;
        active=book.plans().values().stream().filter(Plan::active)
                .sorted(Comparator.comparing(Plan::start, Comparator.nullsLast(Comparator.naturalOrder())).thenComparingLong(Plan::id)).toList();
        for (Plan p : active) if (!p.movable()) reserve(p.slots(),0,p.no(),false);
    }

    void shortage(Material m,List<Usage> bom) {
        var limit=scenario.availableLimit();
        if(limit!=null && limit.compareTo(m.available().max(BigDecimal.ZERO))>0) throw new BusinessException(400,"情景可用量不能大于主库可用量");
        BigDecimal pool=limit==null?m.available().max(BigDecimal.ZERO):limit;
        evidence.put("material",m); evidence.put("allocationPool",pool);
        var gaps=new ArrayList<Map<String,Object>>(); evidence.put("gaps",gaps);
        for(Plan p : active) {
            if(!p.movable() || (p.end()!=null && p.end().isBefore(scenario.effectiveDate()))) continue;
            LocalDate needOn=p.start()==null || p.start().isBefore(scenario.effectiveDate())?scenario.effectiveDate():p.start();
            if(scenario.recoveryDate()!=null && !needOn.isBefore(scenario.recoveryDate())) continue;
            BigDecimal need=demand(p,bom,needOn);
            BigDecimal gap=need.subtract(pool).max(BigDecimal.ZERO);
            pool=pool.subtract(need).max(BigDecimal.ZERO);
            if(gap.signum()==0) continue;
            gaps.add(Map.of("planNo",p.no(),"demand",need,"gap",gap));
            Long days=scenario.recoveryDate()==null || p.start()==null?null:ChronoUnit.DAYS.between(p.start(),scenario.recoveryDate());
            direct.put(p.id(),new Trigger(days,m.code()+" 缺 "+gap.stripTrailingZeros().toPlainString()+m.unit()));
        }
        if(!gaps.isEmpty() && scenario.recoveryDate()==null) blockers.add("尚无足量到料日期，受影响订单的可交日期待定");
    }

    private static BigDecimal demand(Plan p,List<Usage> bom,LocalDate needOn) {
        BigDecimal need=BigDecimal.ZERO;
        for(Item i:p.items()) if(!"CANCELLED".equals(i.status()))
            for(Usage b:bom) if(b.parent()==i.material() && b.on(needOn))
                need=need.add(i.quantity().subtract(i.completed()).max(BigDecimal.ZERO).multiply(b.quantity())
                        .multiply(BigDecimal.ONE.add(b.loss())).setScale(0,RoundingMode.CEILING));
        return need;
    }

    void checkDisplacedStock(Need material,List<Usage> bom) {
        if(rush==null || rush.slots().isEmpty())return;
        BigDecimal before=material.available(),after=before.subtract(material.demand());
        for(Plan p:active) {
            if(!p.movable() || (p.end()!=null && p.end().isBefore(scenario.effectiveDate())))continue;
            LocalDate day=p.start()==null || p.start().isBefore(scenario.effectiveDate())?scenario.effectiveDate():p.start();
            BigDecimal need=demand(p,bom,day);
            if(before.min(need).compareTo(after.min(need))>0) {
                String reason="紧急插单占用 "+material.code()+"，补料日期待定";
                direct.put(p.id(),new Trigger(null,reason));
                blockers.add(p.no()+"："+reason);
            }
            before=before.subtract(need).max(BigDecimal.ZERO);
            after=after.subtract(need).max(BigDecimal.ZERO);
        }
    }

    void outage(Machine machine) {
        evidence.put("equipment",machine);
        var start=scenario.effectiveDate().atStartOfDay();
        var end=scenario.recoveryDate()==null?null:scenario.recoveryDate().atStartOfDay();
        for(Plan p:active) {
            boolean hit=p.slots().stream().anyMatch(s->machine.code().equals(s.machine()) &&
                    (s.end()==null || s.end().isAfter(start)) && (end==null || s.start()==null || s.start().isBefore(end)));
            if(hit) direct.put(p.id(),new Trigger(end==null?null:0L,machine.code()+" 停用"));
        }
        if(end!=null) add(new Use(machine.code(),start,end,machine.code()+" 停用",true));
        else if(!direct.isEmpty()) blockers.add("尚无设备恢复日期，受影响订单的可交日期待定");
    }

    void insert(Line line,BigDecimal quantity,List<Step> steps,List<Machine> machines,List<Need> materials) {
        rush=new Rush(line,quantity,new ArrayList<>());
        evidence.put("urgentOrder",line.orderNo()); evidence.put("urgentLine",line.id()); evidence.put("quantity",quantity);
        evidence.put("materialChecks",materials);
        if(materials.isEmpty()) blockers.add("紧急订单行没有有效 BOM，齐套日期待定");
        for(Need m:materials) if(m.available().compareTo(m.demand())<0)
            blockers.add(m.code()+" 可用 "+m.available().stripTrailingZeros().toPlainString()+m.unit()+"，紧急订单需要 "+m.demand().stripTrailingZeros().toPlainString()+m.unit()+"，齐套日期待定");
        if(!blockers.isEmpty())return;
        if(steps.isEmpty()){blockers.add("紧急订单行没有有效工艺路线");return;}
        LocalDate cursor=scenario.effectiveDate();
        List<Slot> proposed=new ArrayList<>();
        for(Step step:steps) {
            if(step.hours()==null || step.hours().signum()<=0){blockers.add(step.name()+" 缺少标准工时");return;}
            long days=step.hours().multiply(quantity).divide(BigDecimal.valueOf(MesPlannerSchedulingService.SHIFT_HOURS),0,RoundingMode.CEILING).longValueExact();
            if(days<1 || days>36525){blockers.add(step.name()+" 的工期超出可排范围，请检查工时及数量");return;}
            Slot best=null;long leastConflicts=Long.MAX_VALUE;
            for(Machine m:machines) {
                if(!Objects.equals(m.type(),step.type()) || !"IDLE".equals(m.status())) continue;
                var candidate=new Slot(step.id(),step.number(),step.name(),m.id(),m.code(),m.workshop(),
                        cursor.atTime(8,0),cursor.plusDays(days-1).atTime(18,0),step.hours());
                long shift=fit(List.of(candidate),0);
                candidate=new Slot(step.id(),step.number(),step.name(),m.id(),m.code(),m.workshop(),
                        candidate.start().plusDays(shift),candidate.end().plusDays(shift),step.hours());
                long conflicts=0;
                for(Plan p:active) if(p.movable()) for(Slot booked:p.slots())
                    if(booked.usable() && booked.machine().equals(m.code()) && candidate.start().isBefore(booked.end()) &&
                       candidate.end().isAfter(booked.start())) conflicts++;
                if(best==null || candidate.start().isBefore(best.start()) || (candidate.start().equals(best.start()) && conflicts<leastConflicts)) {
                    best=candidate;leastConflicts=conflicts;
                }
            }
            if(best==null){blockers.add(step.name()+" 缺少可使用的 "+step.type()+" 设备");return;}
            proposed.add(best);cursor=best.end().toLocalDate().plusDays(1);
        }
        rush=new Rush(line,quantity,List.copyOf(proposed));
        reserve(proposed,0,"紧急订单 "+line.orderNo()+" 行 "+line.id(),true);
    }

    void schedule() {
        for(Plan p:active) {
            var trigger=direct.get(p.id());
            if(!p.movable() && trigger==null) continue;
            String owner=trigger==null?changedOverlap(p.slots()):trigger.reason();
            if(owner==null){reserve(p.slots(),0,p.no(),false);continue;}
            String cause=trigger==null?"与 "+owner+" 的设备时段冲突":owner;
            boolean missing=p.slots().isEmpty() || p.slots().stream().anyMatch(s->!s.usable()) ||
                    !p.dated() || p.items().isEmpty() || p.items().stream().anyMatch(i->i.lineId()==null || !book.lines().containsKey(i.lineId()));
            if(!p.movable() || missing || (trigger!=null && trigger.days()==null)) {
                String why=!p.movable()?"已进入执行或已下发工单，须人工协调":missing?"缺少完整的订单行、日期或设备工序排程":"恢复日期待定";
                blockers.add(p.no()+"："+why); change(p,null,cause+"，"+why);continue;
            }
            long shift=fit(p.slots(),trigger==null?0:trigger.days());
            if(shift>0) change(p,shift,cause);
            reserve(p.slots(),shift,p.no(),shift>0);
        }
        // A missing booking is not proof of free capacity. Surface an overlapping legacy plan for manual review.
        for(Plan p:active) if(!changes.containsKey(p.id()) && (p.slots().isEmpty() || p.slots().stream().anyMatch(s -> !s.usable()))) {
            boolean overlapsChange=calendar.values().stream().flatMap(Collection::stream).anyMatch(u ->
                    u.changed() && (p.start()==null || !u.end().toLocalDate().isBefore(p.start())) &&
                    (p.end()==null || !u.start().toLocalDate().isAfter(p.end())));
            if(overlapsChange) {
                String reason="缺少完整设备时段，重叠期间的产能须先核实";
                blockers.add(p.no()+" "+reason);
                change(p,null,reason);
            }
        }
    }

    private void change(Plan p,Long days,String cause) {
        LocalDate finish=p.end();
        for(Item item:p.items()) if(!"CANCELLED".equals(item.status())) finish=max(finish,item.end());
        for(Slot slot:p.slots()) if(slot.usable()) finish=max(finish,slot.end().toLocalDate());
        changes.put(p.id(),new Change(p.id(),p.no(),p.version(),p.start(),p.end(),days==null?null:p.start().plusDays(days),
                days==null?null:finish.plusDays(days),days,cause));
    }
    List<Machine> checkMachines(List<Machine> machines) {
        Map<String,Machine> byCode=new TreeMap<>();
        for(Machine m:machines) byCode.put(m.code(),m);
        Set<String> used=new TreeSet<>();
        for(var c:List.copyOf(changes.values())) {
            Plan p=book.plans().get(c.planId());
            for(Slot slot:p.slots()) {
                if(!slot.usable())continue;
                used.add(slot.machine());
                if(c.shiftDays()==null)continue;
                Machine m=byCode.get(slot.machine());
                boolean modeledRepair=m!=null && "EQUIPMENT".equals(scenario.type()) && m.code().equals(scenario.equipmentCode())
                        && scenario.recoveryDate()!=null && !"SCRAPPED".equals(m.status());
                if(!modeledRepair && (m==null || !Set.of("IDLE","RUNNING").contains(m.status()))) {
                    String why=slot.machine()+" 的可用时段尚未确认";
                    blockers.add(p.no()+"："+why);change(p,null,c.cause()+"，"+why);break;
                }
            }
        }
        return used.stream().map(byCode::get).filter(Objects::nonNull).toList();
    }
    private void add(Use use){calendar.computeIfAbsent(use.machine(),k->new ArrayList<>()).add(use);}
    private void reserve(List<Slot> slots,long days,String owner,boolean changed) {
        for(Slot s:slots) if(s.usable()) add(new Use(s.machine(),s.start().plusDays(days),s.end().plusDays(days),owner,changed));
    }
    private static boolean overlaps(LocalDateTime start,LocalDateTime end,Use u) {
        return start.isBefore(u.end()) && end.isAfter(u.start());
    }
    private String changedOverlap(List<Slot> slots) {
        for(Slot s:slots) if(s.usable())
            for(Use u:calendar.getOrDefault(s.machine(),List.of())) if(u.changed() && overlaps(s.start(),s.end(),u)) return u.owner();
        return null;
    }
    private long fit(List<Slot> slots,long days) {
        long previous;
        do {
            previous=days;
            for(Slot s:slots) {
                var start=s.start().plusDays(previous); var end=s.end().plusDays(previous);
                for(Use u:calendar.getOrDefault(s.machine(),List.of())) if(overlaps(start,end,u)) {
                    long n=ChronoUnit.DAYS.between(s.start().toLocalDate(),u.end().toLocalDate());
                    if(s.start().plusDays(n).isBefore(u.end())) n++;
                    days=Math.max(days,n);
                }
            }
        } while(days>previous);
        return days;
    }

    /** Aggregate all batches, including unaffected siblings; partial or unresolved coverage has no whole-order date. */
    List<OrderImpact> orders() {
        Map<Long,List<Batch>> batches=new HashMap<>();
        Set<Long> touched=new HashSet<>(),orders=new HashSet<>();
        for(Plan p:book.plans().values()) {
            if(Set.of("CANCELLED","CANCELED").contains(p.status())) continue;
            Change c=changes.get(p.id());
            LocalDate lastStep=p.slots().stream().filter(Slot::usable).map(s->s.end().toLocalDate()).max(LocalDate::compareTo).orElse(null);
            for(Item i:p.items()) {
                if(i.lineId()==null || "CANCELLED".equals(i.status())) continue;
                LocalDate old=max(i.end()==null?p.end():i.end(),lastStep);
                LocalDate next=c==null?old:(c.shiftDays()==null || old==null?null:old.plusDays(c.shiftDays()));
                batches.computeIfAbsent(i.lineId(),k->new ArrayList<>()).add(new Batch(i.quantity(),old,next,false));
                if(c!=null) touched.add(i.lineId());
            }
        }
        if(rush!=null) {
            touched.add(rush.line().id());
            batches.computeIfAbsent(rush.line().id(),k->new ArrayList<>()).add(new Batch(rush.quantity(),null,rush.end(),true));
        }
        for(Long id:touched) if(book.lines().containsKey(id)) orders.add(book.lines().get(id).orderId());
        Map<String,List<LineImpact>> grouped=new LinkedHashMap<>();
        for(Line l:book.lines().values()) {
            if(!orders.contains(l.orderId()) || Set.of("CANCELLED","DELIVERED").contains(l.status())) continue;
            List<Batch> pieces=batches.getOrDefault(l.id(),List.of());
            LocalDate old=ready(pieces,l.quantity(),false),next=ready(pieces,l.quantity(),true);
            BigDecimal rest=l.quantity().subtract(pieces.stream().map(Batch::qty).reduce(BigDecimal.ZERO,BigDecimal::add)).max(BigDecimal.ZERO);
            grouped.computeIfAbsent(l.orderNo(),k->new ArrayList<>()).add(new LineImpact(l.id(),l.product(),l.due(),old,next,rest,
                    next==null || l.due()==null?null:Math.max(0,ChronoUnit.DAYS.between(l.due(),next)),touched.contains(l.id())));
        }
        return grouped.entrySet().stream().map(e->new OrderImpact(e.getKey(),whole(e.getValue(),false),whole(e.getValue(),true),e.getValue())).toList();
    }
    private record Batch(BigDecimal qty,LocalDate old,LocalDate next,boolean inserted){}
    private static LocalDate max(LocalDate a,LocalDate b){return a==null?b:b==null||a.isAfter(b)?a:b;}
    private static LocalDate ready(List<Batch> pieces,BigDecimal required,boolean after){
        BigDecimal qty=BigDecimal.ZERO; LocalDate end=null;
        for(Batch b:pieces) {
            if(!after && b.inserted()) continue;
            LocalDate day=after?b.next():b.old();if(day==null)return null;
            qty=qty.add(b.qty());end=max(end,day);
        }
        return qty.compareTo(required)<0?null:end;
    }
    private static LocalDate whole(List<LineImpact> lines,boolean after){
        LocalDate end=null;
        for(var l:lines){LocalDate d=after?l.newReady():l.oldReady();if(d==null)return null;end=max(end,d);}
        return end;
    }
}
