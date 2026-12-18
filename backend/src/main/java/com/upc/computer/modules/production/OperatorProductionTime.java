package com.upc.computer.modules.production;

import com.upc.computer.common.BusinessException;
import com.upc.computer.entity.DispatchTask;
import com.upc.computer.entity.WorkOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Consumer;

/** All mutations run in the original MES transaction, with its operator and dispatch row locks held. */
@Service
public class OperatorProductionTime {
    static final Set<String> CAUSES = Set.of("EQUIPMENT","MATERIAL","QUALITY","PROCESS","SAFETY");
    private final JdbcTemplate db;
    @org.springframework.beans.factory.annotation.Value("${mes.training.cluster.enabled:false}")
    private boolean sharedSnapshots;
    private volatile boolean installed;

    public OperatorProductionTime(JdbcTemplate db) { this.db = db; }

    public boolean installed() {
        if (!installed) installed = Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM information_schema.tables
                WHERE table_schema=DATABASE() AND table_name='mes_dispatch_work_event')
            """,Boolean.class));
        return installed;
    }

    public record Event(long id,String kind,LocalDateTime at,String actor,Long equipmentId,String equipment,
                        String category,String reason,String alarm,String alarmStatus,Long stopId,String requestKey) {}
    public record Span(LocalDateTime start,LocalDateTime end) {}
    public Set<String> pausedDispatchNumbers() {
        if (!installed()) return Set.of();
        return new HashSet<>(db.queryForList("""
            SELECT d.dispatch_no FROM mes_dispatch_work_event s JOIN dispatch_task d
                ON s.dispatch_id=d.dispatch_id AND s.dispatch_no=d.dispatch_no
            WHERE s.kind='STOP' AND d.status IN ('ASSIGNED','ACCEPTED','PRODUCING','RUNNING')
                AND NOT EXISTS(SELECT 1 FROM mes_dispatch_work_event r WHERE r.stop_id=s.event_id)
            """,String.class));
    }
    public record Report(String no,String actor,LocalDateTime start,LocalDateTime end,BigDecimal quantity,
                         String status,BigDecimal hours,Long productiveSeconds) {
        boolean valid() { return "SUBMITTED".equals(status) || "CONFIRMED".equals(status); }
    }
    public record Timing(LocalDateTime start,LocalDateTime end,long seconds) {
        public BigDecimal hours() { return BigDecimal.valueOf(seconds).divide(BigDecimal.valueOf(3600),2,RoundingMode.HALF_UP); }
    }
    public static LocalDateTime inputTime(Object value) {
        if (value==null || value.toString().isBlank()) return null;
        try { return LocalDateTime.parse(value.toString().trim().replace(' ','T')).truncatedTo(ChronoUnit.SECONDS); }
        catch (java.time.DateTimeException e) { throw new BusinessException(400,"请填写有效的报工日期和时间"); }
    }

    private List<Event> events(DispatchTask d) {
        return db.query("""
            SELECT v.event_id,v.kind,v.occurred_at,v.actor,v.equipment_id,e.equipment_code,v.category,v.reason,
                   v.alarm_no,a.alarm_status,v.stop_id,v.request_key
            FROM mes_dispatch_work_event v
            LEFT JOIN equipment e ON e.equipment_id=v.equipment_id
            LEFT JOIN andon_alarm a ON a.alarm_no=v.alarm_no
            WHERE v.dispatch_id=? AND v.dispatch_no=? ORDER BY v.event_id
            """,(r,n)->new Event(r.getLong(1),r.getString(2),r.getObject(3,LocalDateTime.class),r.getString(4),
                r.getObject(5,Long.class),r.getString(6),r.getString(7),r.getString(8),r.getString(9),r.getString(10),
                r.getObject(11,Long.class),r.getString(12)),d.getDispatchId(),d.getDispatchNo());
    }

    private List<Report> reports(DispatchTask d) {
        return db.query("""
            SELECT r.report_no,u.username,r.start_time,r.end_time,r.completed_quantity,r.report_status,r.work_hours,v.productive_seconds
            FROM work_report r LEFT JOIN `user` u ON u.user_id=r.operator_id
            LEFT JOIN mes_dispatch_work_event v ON v.report_no=r.report_no AND v.dispatch_id=r.dispatch_id AND v.dispatch_no=?
            WHERE r.dispatch_id=? ORDER BY r.report_id
            """,(r,n)->new Report(r.getString(1),r.getString(2),r.getObject(3,LocalDateTime.class),
                r.getObject(4,LocalDateTime.class),r.getBigDecimal(5),r.getString(6),r.getBigDecimal(7),
                r.getObject(8,Long.class)),d.getDispatchNo(),d.getDispatchId());
    }

    private record Timeline(List<Event> history,List<Span> closedStops,Event open,Event lastStart,long version) {}
    private static Timeline timeline(List<Event> events) {
        List<Span> stops=new ArrayList<>();
        List<Event> history=new ArrayList<>();
        Event open=null, lastStart=null;
        for (Event e : events) {
            if (!"REPORT".equals(e.kind())) history.add(e);
            switch (e.kind()) {
                case "START" -> lastStart=e;
                case "STOP" -> open=e;
                case "RESUME" -> {
                    if (open==null || !Objects.equals(e.stopId(),open.id())) throw new BusinessException(409,"停复工记录不连续，请主管核对");
                    stops.add(new Span(open.at(),e.at())); open=null;
                }
                default -> { }
            }
        }
        return new Timeline(history,stops,open,lastStart,events.isEmpty()?0:events.get(events.size()-1).id());
    }

    private static LocalDateTime later(LocalDateTime a,LocalDateTime b) {
        return a==null || (b!=null && b.isAfter(a)) ? b : a;
    }
    private static LocalDateTime runStart(Timeline t,DispatchTask d,String operator) {
        Event s=t.lastStart();
        return s!=null && s.actor().equals(operator) && Objects.equals(s.equipmentId(),d.getEquipmentId()) ? s.at() : null;
    }
    private static LocalDateTime lastReportEnd(List<Report> reports) {
        return reports.stream().filter(Report::valid).map(Report::end).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
    }
    private static BigDecimal reported(List<Report> reports) {
        return reports.stream().filter(Report::valid).map(Report::quantity).reduce(BigDecimal.ZERO,BigDecimal::add);
    }
    private static boolean reconciled(DispatchTask d,BigDecimal registered) {
        return d.getCompletedQuantity().compareTo(registered)==0 && registered.signum()>=0 && d.getAssignedQuantity().compareTo(registered)>=0;
    }

    /** Subtract the union of blocked half-open intervals. Same-second actions never invent work time. */
    static long netSeconds(LocalDateTime start,LocalDateTime end,List<Span> excluded) {
        if (!start.isBefore(end)) return 0;
        LocalDateTime cursor=start;
        long work=0;
        for (Span span : excluded.stream().filter(s->s.start()!=null && s.end()!=null && s.start().isBefore(s.end()))
                .sorted(Comparator.comparing(Span::start)).toList()) {
            if (!span.start().isBefore(end)) break;
            if (!span.end().isAfter(cursor)) continue;
            if (span.start().isAfter(cursor)) work+=Duration.between(cursor,span.start()).getSeconds();
            cursor=span.end();
            if (!cursor.isBefore(end)) return work;
        }
        return work+Duration.between(cursor,end).getSeconds();
    }

    public void started(DispatchTask d,String actor,LocalDateTime now) {
        if (installed()) db.update("""
            INSERT INTO mes_dispatch_work_event(dispatch_id,dispatch_no,kind,occurred_at,actor,equipment_id)
            VALUES(?,?,'START',?,?,?)
            """,d.getDispatchId(),d.getDispatchNo(),now.truncatedTo(ChronoUnit.SECONDS),actor,d.getEquipmentId());
    }

    public Timing timeReport(DispatchTask d,String actor,LocalDateTime givenStart,LocalDateTime givenEnd,LocalDateTime now) {
        Timeline t=timeline(events(d));
        if (t.open()!=null) throw new BusinessException(409,"该派工仍在停工，请登记复工后报工");
        List<Report> prior=reports(d);
        if (!reconciled(d,reported(prior))) throw new BusinessException(409,"派工累计与有效报工数量不一致，请主管核对后继续报工");
        LocalDateTime anchor=runStart(t,d,actor);
        LocalDateTime end=givenEnd==null?now.truncatedTo(ChronoUnit.SECONDS):givenEnd;
        if (end.isAfter(now)) throw new BusinessException(400,"报工结束时间不能晚于当前时间");
        LocalDateTime start=givenStart!=null?givenStart:later(anchor,lastReportEnd(prior));
        if (start==null) {
            throw new BusinessException(400,"这张历史派工没有开工时间，请填写实际报工开始时间");
        }
        if (end.isBefore(start) || (givenStart!=null && givenEnd!=null && !start.isBefore(end)))
            throw new BusinessException(400,"结束时间须晚于开始时间");
        List<Span> excluded=new ArrayList<>(t.closedStops());
        for (Report r : prior) if (r.valid()) excluded.add(new Span(r.start(),r.end()));
        long seconds=netSeconds(later(start,anchor),end,excluded);
        if (seconds==0 && start.isBefore(end)) throw new BusinessException(409,"该时段没有可计工时间，请核对开工、停工及已报时段");
        return new Timing(start,end,seconds);
    }

    public void recordReport(DispatchTask d,String actor,String report,Timing time,LocalDateTime now) {
        db.update("""
            INSERT INTO mes_dispatch_work_event(dispatch_id,dispatch_no,kind,occurred_at,actor,equipment_id,report_no,productive_seconds)
            VALUES(?,?,'REPORT',?,?,?,?,?)
            """,d.getDispatchId(),d.getDispatchNo(),now.truncatedTo(ChronoUnit.SECONDS),actor,d.getEquipmentId(),report,time.seconds());
    }

    private static boolean running(DispatchTask d,WorkOrder wo) {
        return wo!=null && !Set.of("CANCELLED","COMPLETED","CLOSED").contains(Objects.toString(wo.getStatus(),""))
                && Set.of("PRODUCING","RUNNING").contains(d.getStatus())
                && d.getAssignedQuantity().compareTo(d.getCompletedQuantity())>0;
    }
    private boolean machineBlocked(DispatchTask d) {
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM equipment WHERE equipment_id=? AND status IN ('FAULT','MAINTAINING','MAINTENANCE','SCRAPPED'))
                OR EXISTS(SELECT 1 FROM andon_alarm WHERE alarm_type='EQUIPMENT' AND alarm_status IN ('OPEN','RECEIVED','PROCESSING')
                      AND (equipment_id=? OR (equipment_id IS NULL AND dispatch_id=?)))
            """,Boolean.class,d.getEquipmentId(),d.getEquipmentId(),d.getDispatchId()));
    }

    public Map<String,Object> detail(DispatchTask d,WorkOrder wo,String owner,boolean canOperate) {
        if (!installed()) return Map.of("available",false);
        List<Report> reports=reports(d);
        Timeline t=timeline(events(d));
        var now=LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        long stopped=t.closedStops().stream().mapToLong(s->Duration.between(s.start(),s.end()).getSeconds()).sum();
        if (t.open()!=null) stopped+=Math.max(0,Duration.between(t.open().at(),now).getSeconds());
        var data=new LinkedHashMap<String,Object>();
        data.put("available",true); data.put("dispatchNo",d.getDispatchNo()); data.put("workOrderNo",wo==null?null:wo.getWorkOrderNo());
        BigDecimal registered=reported(reports);
        data.put("stageReported",registered); data.put("stageRecorded",d.getCompletedQuantity());
        data.put("quantitiesMatch",reconciled(d,registered)); data.put("assigned",d.getAssignedQuantity());
        data.put("finishedGoods",wo==null?null:wo.getCompletedQuantity()); data.put("asOf",now);
        data.put("paused",t.open()!=null); data.put("openStop",t.open()); data.put("version",t.version());
        data.put("canOperate",canOperate && running(d,wo)); data.put("blockedByEquipment",t.open()!=null && machineBlocked(d));
        data.put("suggestedStart",later(runStart(t,d,owner),lastReportEnd(reports))); data.put("stoppedSeconds",stopped);
        long net=0; int legacy=0;
        for (Report r : reports) if (r.valid()) {
            if (r.productiveSeconds()!=null) net+=r.productiveSeconds();
            else { legacy++; if(r.hours()!=null) net+=r.hours().multiply(BigDecimal.valueOf(3600)).longValue(); }
        }
        data.put("productiveSeconds",net); data.put("legacyReports",legacy); data.put("history",t.history()); data.put("reports",reports);
        return data;
    }

    public Map<String,Object> change(DispatchTask d,WorkOrder wo,String actor,boolean stop,Map<String,Object> input,Consumer<String> createAlarm) {
        if (!installed()) throw new BusinessException(503,"请在当前 MES 数据库应用 operator_production_time.sql 迁移");
        String key=Objects.toString(input.get("requestId"),"");
        String reason=Objects.toString(input.get("reason"),"").strip();
        String category=stop?Objects.toString(input.get("category"),""):null;
        if (!key.matches("[a-zA-Z0-9_-]{8,100}") || reason.isEmpty() || reason.length()>500 || (stop && !CAUSES.contains(category)))
            throw new BusinessException(400,"请核对请求标识、原因类型，并填写 1 至 500 字说明");
        String kind=stop?"STOP":"RESUME";
        List<Event> events=events(d);
        for (Event event : events) if (key.equals(event.requestKey())) {
            if (!kind.equals(event.kind()) || !actor.equals(event.actor()) || !reason.equals(event.reason()) || !Objects.equals(category,event.category()))
                throw new BusinessException(409,"相同请求标识已用于不同内容，请刷新核对");
            return Map.of("id",event.id(),"replayed",true);
        }
        Timeline t=timeline(events);
        if (!(input.get("version") instanceof Number v) || !String.valueOf(t.version()).equals(v.toString()))
            throw new BusinessException(409,"生产记录已变化，请刷新后重新确认");
        if (!running(d,wo)) throw new BusinessException(409,"仅有剩余数量的生产中派工可登记停复工");
        if (stop==(t.open()!=null)) throw new BusinessException(409,stop?"已有未恢复的停工":"当前派工没有待恢复的停工");
        if (!stop && machineBlocked(d)) throw new BusinessException(409,"请先核对设备状态并处理未关闭的设备报警，再登记复工");
        String alarm=stop?"ALS-"+UUID.randomUUID():null;
        db.update("""
            INSERT INTO mes_dispatch_work_event(dispatch_id,dispatch_no,kind,occurred_at,actor,equipment_id,category,reason,alarm_no,stop_id,request_key)
            VALUES(?,?,?,?,?,?,?,?,?,?,?)
            """,d.getDispatchId(),d.getDispatchNo(),kind,LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS),actor,
            d.getEquipmentId(),category,reason,alarm,stop?null:t.open().id(),key);
        if (stop) createAlarm.accept(alarm);
        if (sharedSnapshots && db.update("UPDATE mes_core_runtime_state SET state_version=state_version+1,updated_at=CURRENT_TIMESTAMP WHERE state_key='core'")!=1)
            throw new BusinessException(503,"缺少集群业务快照版本，请核对运行库");
        Long id=db.queryForObject("SELECT event_id FROM mes_dispatch_work_event WHERE dispatch_id=? AND dispatch_no=? AND request_key=?",
                Long.class,d.getDispatchId(),d.getDispatchNo(),key);
        return Map.of("id",Objects.requireNonNull(id),"replayed",false);
    }
}
