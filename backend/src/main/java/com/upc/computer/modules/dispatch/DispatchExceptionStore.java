package com.upc.computer.modules.dispatch;

import com.upc.computer.common.BusinessException;
import com.upc.computer.entity.Equipment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.beans.factory.annotation.Value;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

@Repository
public class DispatchExceptionStore {
    private final JdbcTemplate db;
    private final boolean clusterSnapshots;
    public DispatchExceptionStore(JdbcTemplate db, @Value("${mes.training.cluster.enabled:false}") boolean clusterSnapshots) {
        this.db = db;
        this.clusterSnapshots = clusterSnapshots;
    }

    public record Task(long id, String dispatchNo, Long workOrderId, String workOrderNo, String workStatus, String planNo,
                       Long stepId, String step, String equipmentType, Long operatorId, String username, String operatorName,
                       Long equipmentId, String equipmentCode, String equipmentName, String equipmentStatus,
                       BigDecimal assigned, BigDecimal recorded, BigDecimal reported, long reportCount, String status,
                       LocalDateTime assignedAt, LocalDateTime acceptedAt, LocalDateTime updatedAt, long lastAction) {
        public BigDecimal remaining() { return assigned.subtract(reported).max(BigDecimal.ZERO); }
        public boolean reconciled() {
            return assigned.signum()>0 && reported.signum()>=0 && assigned.compareTo(reported)>=0 && recorded.compareTo(reported)==0;
        }
        public boolean open() {
            return Set.of("ASSIGNED","ACCEPTED","PRODUCING","RUNNING").contains(status)
                    && Set.of("RELEASED","DISPATCHED","PRODUCING","RUNNING").contains(Objects.toString(workStatus,""));
        }
    }
    public record Alarm(String no, Long dispatchId, Long equipmentId, String status, String description) {
        boolean appliesTo(Task task) {
            return equipmentId != null ? equipmentId.equals(task.equipmentId()) : Objects.equals(dispatchId,task.id());
        }
    }
    public record Worker(long id,String username,String name) {}
    public record Report(String no,String operator,String equipment,BigDecimal quantity,String status,LocalDateTime time) {}

    private static final String SELECT_TASK = """
        SELECT d.dispatch_id,d.dispatch_no,d.work_order_id,w.work_order_no,w.status work_status,p.plan_no,
               d.step_id,s.step_name,s.standard_equipment_type,d.operator_id,u.username,u.real_name,d.equipment_id,
               e.equipment_code,e.equipment_name,e.status equipment_status,d.assigned_quantity,d.completed_quantity,
               COALESCE((SELECT SUM(r.completed_quantity) FROM work_report r WHERE r.dispatch_id=d.dispatch_id
                         AND r.report_status IN ('SUBMITTED','CONFIRMED')),0) reported,
               (SELECT COUNT(*) FROM work_report r WHERE r.dispatch_id=d.dispatch_id) report_count,
               d.status,d.assigned_at,d.accepted_at,d.updated_at,
               COALESCE((SELECT MAX(a.action_id) FROM mes_dispatch_supervisor_action a
                         WHERE a.dispatch_id=d.dispatch_id AND a.dispatch_no=d.dispatch_no),0) last_action
        FROM dispatch_task d LEFT JOIN work_order w ON w.work_order_id=d.work_order_id
        LEFT JOIN production_plan p ON p.plan_id=w.plan_id LEFT JOIN process_step s ON s.step_id=d.step_id
        LEFT JOIN equipment e ON e.equipment_id=d.equipment_id LEFT JOIN `user` u ON u.user_id=d.operator_id
        """;
    private static final RowMapper<Task> TASK = (r,n) -> new Task(r.getLong("dispatch_id"),r.getString("dispatch_no"),
            r.getObject("work_order_id",Long.class),r.getString("work_order_no"),r.getString("work_status"),r.getString("plan_no"),
            r.getObject("step_id",Long.class),r.getString("step_name"),r.getString("standard_equipment_type"),r.getObject("operator_id",Long.class),
            r.getString("username"),r.getString("real_name"),r.getObject("equipment_id",Long.class),r.getString("equipment_code"),
            r.getString("equipment_name"),r.getString("equipment_status"),Objects.requireNonNullElse(r.getBigDecimal("assigned_quantity"),BigDecimal.ZERO),
            Objects.requireNonNullElse(r.getBigDecimal("completed_quantity"),BigDecimal.ZERO),r.getBigDecimal("reported"),r.getLong("report_count"),
            r.getString("status"),r.getObject("assigned_at",LocalDateTime.class),r.getObject("accepted_at",LocalDateTime.class),
            r.getObject("updated_at",LocalDateTime.class),r.getLong("last_action"));

    List<Task> openTasks() {
        return db.query(SELECT_TASK+"""
            WHERE d.status IN ('ASSIGNED','ACCEPTED','PRODUCING','RUNNING') AND w.status NOT IN ('COMPLETED','CANCELLED','CLOSED')
            ORDER BY d.assigned_at,d.dispatch_id
            """,TASK);
    }
    Task task(String no) {
        return db.query(SELECT_TASK+" WHERE d.dispatch_no=?",TASK,no).stream().findFirst()
                .orElseThrow(()->new BusinessException(404,"派工单不存在"));
    }
    List<Alarm> openAlarms() {
        return db.query("""
                SELECT alarm_no,dispatch_id,equipment_id,alarm_status,alarm_description FROM andon_alarm
                WHERE alarm_type='EQUIPMENT' AND alarm_status IN ('OPEN','RECEIVED','PROCESSING') ORDER BY alarm_id
                """,(r,n)->new Alarm(r.getString(1),r.getObject(2,Long.class),r.getObject(3,Long.class),r.getString(4),r.getString(5)));
    }
    List<Worker> workers() {
        return db.query("""
            SELECT u.user_id,u.username,u.real_name FROM `user` u JOIN role r ON r.role_id=u.role_id
            WHERE u.status=1 AND r.status=1 AND UPPER(r.role_code)='OPERATOR' ORDER BY u.username
            """,(r,n)->new Worker(r.getLong(1),r.getString(2),r.getString(3)));
    }
    List<Report> reports(long id) {
        return db.query("""
            SELECT r.report_no,u.username,e.equipment_code,r.completed_quantity,r.report_status,r.created_at
            FROM work_report r LEFT JOIN `user` u ON u.user_id=r.operator_id LEFT JOIN equipment e ON e.equipment_id=r.equipment_id
            WHERE r.dispatch_id=? ORDER BY r.report_id DESC
            """,(r,n)->new Report(r.getString(1),r.getString(2),r.getString(3),r.getBigDecimal(4),r.getString(5),r.getObject(6,LocalDateTime.class)),id);
    }
    // Shared lock order with receipt, start and reporting: people, dispatch, machines, then the parent work order.
    void lock(Task seen,Long targetUser,Long targetMachine) {
        for (long id : sorted(seen.operatorId(),targetUser))
            db.queryForList("SELECT user_id FROM `user` WHERE user_id=? FOR UPDATE",Long.class,id);
        if(db.queryForList("SELECT dispatch_id FROM dispatch_task WHERE dispatch_no=? FOR UPDATE",Long.class,seen.dispatchNo()).isEmpty())
            throw new BusinessException(409,"派工单已变化，请刷新");
        for (long id : sorted(seen.equipmentId(),targetMachine))
            db.queryForList("SELECT equipment_id FROM equipment WHERE equipment_id=? FOR UPDATE",Long.class,id);
        db.queryForList("SELECT work_order_id FROM work_order WHERE work_order_id=? FOR UPDATE",Long.class,seen.workOrderId());
        db.queryForList("SELECT report_id FROM work_report WHERE dispatch_id=? ORDER BY report_id FOR UPDATE",Long.class,seen.id());
        if(seen.stepId()!=null)db.queryForList("SELECT step_id FROM process_step WHERE step_id=? FOR SHARE",Long.class,seen.stepId());
        db.queryForList("""
            SELECT alarm_id FROM andon_alarm WHERE alarm_type='EQUIPMENT' AND
            (equipment_id IN (?,?) OR (equipment_id IS NULL AND dispatch_id=?)) ORDER BY alarm_id FOR UPDATE
            """,Long.class,seen.equipmentId(),targetMachine,seen.id());
    }
    private static Set<Long> sorted(Long first,Long second) {
        var ids=new TreeSet<Long>();
        if(first!=null)ids.add(first);
        if(second!=null)ids.add(second);
        return ids;
    }
    void lockOperatorRole(long user) {
        var roles=db.queryForList("""
            SELECT r.role_code FROM role r JOIN `user` u ON u.role_id=r.role_id
            WHERE u.user_id=? AND u.status=1 AND r.status=1 FOR UPDATE
            """,String.class,user);
        if(roles.size()!=1 || !"OPERATOR".equalsIgnoreCase(roles.get(0))) throw new BusinessException(409,"目标操作员已停用或角色已变化");
    }
    void changeAssignment(Task task,Worker worker,Equipment equipment,String status,boolean newOwner,LocalDateTime now) {
        // Quantities and historical work reports are deliberately outside this update.
        int count=db.update("""
            UPDATE dispatch_task SET operator_id=?,equipment_id=?,status=?,updated_at=?,
                  assigned_at=CASE WHEN ? THEN ? ELSE assigned_at END,
                  accepted_at=CASE WHEN ? THEN NULL ELSE accepted_at END,
                  accepted_quantity=CASE WHEN ? THEN 0 ELSE accepted_quantity END
            WHERE dispatch_id=?
            """,worker.id(),equipment.getEquipmentId(),status,now,newOwner,now,newOwner,newOwner,task.id());
        if(count!=1)throw new BusinessException(409,"派工单已变化，请刷新后重新核对");
        // Other application nodes fence their cached dispatch lists by this durable revision.
        if (clusterSnapshots && db.update("UPDATE mes_core_runtime_state SET state_version=state_version+1,updated_at=CURRENT_TIMESTAMP WHERE state_key='core'")!=1)
            throw new BusinessException(503,"缺少集群业务快照版本，请核对运行库");
    }
}
