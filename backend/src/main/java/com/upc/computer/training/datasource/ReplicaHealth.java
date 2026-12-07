package com.upc.computer.training.datasource;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.function.BooleanSupplier;
/** A zero-wait GTID fence rejects even a healthy but lagging replica. */
public class ReplicaHealth implements BooleanSupplier {
    private final JdbcTemplate primary,replica;private volatile boolean healthy;private volatile long checked;
    public ReplicaHealth(DataSource primary,DataSource replica){this.primary=new JdbcTemplate(primary);this.replica=new JdbcTemplate(replica);this.primary.setQueryTimeout(1);this.replica.setQueryTimeout(1);}
    public boolean getAsBoolean(){
        var attributes=org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if(attributes instanceof org.springframework.web.context.request.ServletRequestAttributes request&&"true".equals(request.getRequest().getHeader("X-MES-Primary")))return false;
        return inspect().caughtUp();
    }
    public record Observation(String state,long checkedAt) {
        public boolean caughtUp(){return "HEALTHY".equals(state);}
    }

    /** The monitor and the router use the same non-waiting GTID fence. */
    public Observation inspect(){
        String required;
        try { required=primary.queryForObject("SELECT @@GLOBAL.gtid_executed",String.class); }
        catch (org.springframework.dao.DataAccessException unavailable) { return observed("SOURCE_UNKNOWN"); }
        if(required==null || required.isBlank())return observed("GTID_UNKNOWN");
        try {
            Integer covered=replica.queryForObject("SELECT GTID_SUBSET(?, @@GLOBAL.gtid_executed)",Integer.class,required);
            return observed(Integer.valueOf(1).equals(covered)?"HEALTHY":Integer.valueOf(0).equals(covered)?"LAGGING":"GTID_UNKNOWN");
        }
        catch (org.springframework.dao.DataAccessResourceFailureException unreachable) { return observed("UNREACHABLE"); }
        catch (org.springframework.dao.DataAccessException failure) { return observed("PROBE_ERROR"); }
    }
    private Observation observed(String state){
        var observation=new Observation(state,System.currentTimeMillis());
        healthy=observation.caughtUp();checked=observation.checkedAt();return observation;
    }
    public boolean lastHealthy(){return healthy;}public long checkedAt(){return checked;}
}
