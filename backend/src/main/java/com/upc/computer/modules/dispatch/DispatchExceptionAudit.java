package com.upc.computer.modules.dispatch;

import com.upc.computer.common.BusinessException;
import com.upc.computer.dto.LoginResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.*;

@Repository
public class DispatchExceptionAudit {
    static final String ADJUST="DISPATCH_ADJUST", REMIND="DISPATCH_REMIND";
    public record Facts(String reason,String actor,long targetId,String fromOperator,String toOperator,String fromEquipment,
                        String toEquipment,String fromStatus,String toStatus,BigDecimal assigned,BigDecimal reported) {}
    public record Entry(long id,String action,LocalDateTime at,Facts facts) {}
    public record Owner(String username,String name) {}
    private final JdbcTemplate db;
    private volatile boolean installed;
    public DispatchExceptionAudit(JdbcTemplate db){this.db=db;}

    boolean installed() {
        if(!installed)installed=Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE()
                              AND table_name='mes_dispatch_supervisor_action')
                """,Boolean.class));
        return installed;
    }
    void requireTable(){
        if(!installed())throw new BusinessException(503,"请先在当前 MES 数据库应用主管派工异常处置迁移 dispatch_supervisor_action.sql");
    }
    Entry record(long id,String no,String action,LoginResponse actor,Facts f,LocalDateTime time) {
        var keys=new GeneratedKeyHolder();
        db.update(connection->{
            var ps=connection.prepareStatement("""
                INSERT INTO mes_dispatch_supervisor_action(dispatch_id,dispatch_no,action_type,actor_id,actor_username,reason,
                  target_user_id,from_operator,to_operator,from_equipment,to_equipment,from_status,to_status,
                  assigned_quantity,reported_quantity,operated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,Statement.RETURN_GENERATED_KEYS);
            Object[] fields={id,no,action,actor.getUserId(),actor.getUsername(),f.reason(),f.targetId(),f.fromOperator(),
                    f.toOperator(),f.fromEquipment(),f.toEquipment(),f.fromStatus(),f.toStatus(),f.assigned(),f.reported(),time};
            for(int i=0;i<fields.length;i++)ps.setObject(i+1,fields[i]);
            return ps;
        },keys);
        return new Entry(Objects.requireNonNull(keys.getKey()).longValue(),action,time,f);
    }
    private static Facts facts(ResultSet r)throws SQLException {
        return new Facts(r.getString("reason"),r.getString("actor_username"),r.getLong("target_user_id"),r.getString("from_operator"),
                r.getString("to_operator"),r.getString("from_equipment"),r.getString("to_equipment"),r.getString("from_status"),
                r.getString("to_status"),r.getBigDecimal("assigned_quantity"),r.getBigDecimal("reported_quantity"));
    }
    List<Entry> history(long id,String no) {
        return db.query("SELECT * FROM mes_dispatch_supervisor_action WHERE dispatch_id=? AND dispatch_no=? ORDER BY action_id DESC",
            (r,n)->new Entry(r.getLong("action_id"),r.getString("action_type"),r.getObject("operated_at",LocalDateTime.class),facts(r)),id,no);
    }
    static String title(String action,String no){return (ADJUST.equals(action)?"派工调整 ":"派工催办 ")+no;}
    static String message(String action,Facts f){
        return (ADJUST.equals(action)?"剩余数量 "+f.assigned().subtract(f.reported()).stripTrailingZeros().toPlainString()+"，请核对新安排。":"请跟进当前派工。")+f.reason();
    }

    // The committed receipt also supplies a targeted inbox when the separate notification service is disabled.
    public List<Map<String,Object>> inbox(long userId,String username) {
        if(!installed())return List.of();
        return db.query("""
            SELECT a.*,w.work_order_no FROM mes_dispatch_supervisor_action a JOIN dispatch_task d
              ON d.dispatch_id=a.dispatch_id AND d.dispatch_no=a.dispatch_no JOIN work_order w ON w.work_order_id=d.work_order_id
            WHERE a.target_user_id=? AND d.operator_id=? ORDER BY a.action_id DESC LIMIT 100
            """,(r,n)->{
                String no=r.getString("dispatch_no"), action=r.getString("action_type");
                var f=facts(r);var notice=new LinkedHashMap<String,Object>();
                notice.put("id","DS-"+r.getLong("action_id"));notice.put("kind","dispatch");notice.put("targetUsername",username);
                notice.put("title",title(action,no));notice.put("content",message(action,f));notice.put("from",f.actor());
                notice.put("link","/production/my-dispatch");notice.put("dispatchNo",no);notice.put("workOrderNo",r.getString("work_order_no"));
                notice.put("createdAt",r.getObject("operated_at",LocalDateTime.class).toString());notice.put("source","dispatch_exception");
                return notice;
            },userId,userId);
    }
    public Set<String> adjustedNumbers() {
        if(!installed())return Set.of();
        return new HashSet<>(db.queryForList("""
            SELECT DISTINCT d.dispatch_no FROM mes_dispatch_supervisor_action a JOIN dispatch_task d
              ON d.dispatch_id=a.dispatch_id AND d.dispatch_no=a.dispatch_no WHERE a.action_type='DISPATCH_ADJUST'
            """,String.class));
    }
    public boolean wasAdjusted(long id,String no) {
        return installed() && Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM mes_dispatch_supervisor_action
                          WHERE dispatch_id=? AND dispatch_no=? AND action_type='DISPATCH_ADJUST')
            """,Boolean.class,id,no));
    }
    public Owner reassignedOperator(String no) {
        if(!installed())return null;
        return db.query("""
            SELECT u.username,COALESCE(u.real_name,u.username) FROM dispatch_task d JOIN `user` u ON u.user_id=d.operator_id
            WHERE d.dispatch_no=? AND EXISTS(SELECT 1 FROM mes_dispatch_supervisor_action a WHERE a.dispatch_id=d.dispatch_id
                  AND a.dispatch_no=d.dispatch_no AND a.action_type='DISPATCH_ADJUST')
            """,(r,n)->new Owner(r.getString(1),r.getString(2)),no).stream().findFirst().orElse(null);
    }
}
