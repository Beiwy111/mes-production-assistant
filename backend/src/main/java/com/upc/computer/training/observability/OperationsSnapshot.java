package com.upc.computer.training.observability;

import com.upc.computer.training.cache.ProductionReferenceCache;
import com.upc.computer.training.datasource.ReplicaHealth;
import com.upc.computer.training.realtime.RealtimeHub;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.Map;

/** One source of measurements for both the administrator and the unattended collector. */
@Service
@ConditionalOnProperty(name="mes.training.metrics.enabled", havingValue="true")
public class OperationsSnapshot {
    private final String instance;
    private final RequestMetrics requests;
    private final JdbcTemplate db;
    private final ObjectProvider<HikariDataSource> primary, replica;
    private final ObjectProvider<ReplicaHealth> health;
    private final ObjectProvider<ProductionReferenceCache> cache;
    private final ObjectProvider<RabbitTemplate> rabbit;
    private final ObjectProvider<RealtimeHub> realtime;
    private final ObjectProvider<GraphOperationsProbe> graph;

    public OperationsSnapshot(RequestMetrics requests, JdbcTemplate db, @Value("${mes.instance-id:mes-local}") String instance,
            @Qualifier("trainingPrimary") ObjectProvider<HikariDataSource> primary,
            @Qualifier("trainingReplica") ObjectProvider<HikariDataSource> replica, ObjectProvider<ReplicaHealth> health,
            ObjectProvider<ProductionReferenceCache> cache, ObjectProvider<RabbitTemplate> rabbit,
            ObjectProvider<RealtimeHub> realtime, ObjectProvider<GraphOperationsProbe> graph) {
        this.requests=requests; this.db=db; this.instance=instance;
        this.primary=primary; this.replica=replica; this.health=health;
        this.cache=cache; this.rabbit=rabbit; this.realtime=realtime; this.graph=graph;
    }

    public Map<String,Object> collect() {
        var result=new LinkedHashMap<String,Object>();
        result.put("instanceId",instance);
        result.put("requests",requests.snapshot());
        var memory=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        var threads=ManagementFactory.getThreadMXBean();
        result.put("jvm",Map.of("uptimeMs",ManagementFactory.getRuntimeMXBean().getUptime(),"heapUsedBytes",memory.getUsed(),
                "heapMaxBytes",memory.getMax(),"threads",threads.getThreadCount(),"peakThreads",threads.getPeakThreadCount()));
        result.put("primaryPool",pool(primary.getIfAvailable()));
        result.put("replicaPool",pool(replica.getIfAvailable()));
        var replicaHealth=health.getIfAvailable();
        if(replicaHealth==null) {
            result.put("replica",Map.of("enabled",false,"state","DISABLED"));
        } else {
            var reading=replicaHealth.inspect();
            result.put("replica",Map.of("enabled",true,"state",reading.state(),"caughtUpToPrimaryGTID",reading.caughtUp(),
                    "checkedAt",reading.checkedAt()));
            result.put("primaryServerId",db.queryForObject("SELECT @@server_id",Long.class));
        }
        result.put("outbox",db.queryForList("SELECT status,COUNT(*) AS records FROM mes_event_outbox GROUP BY status"));
        var reference=cache.getIfAvailable();
        result.put("cache",reference==null?Map.of("enabled",false):reference.stats());
        result.put("broker",notificationQueue(rabbit.getIfAvailable()));
        var hub=realtime.getIfAvailable();
        result.put("authenticatedWebsockets",hub==null?0:hub.authenticatedConnections());
        var probe=graph.getIfAvailable();
        if(probe!=null) result.put("graph",probe.collect());
        return result;
    }

    private Map<String,Object> notificationQueue(RabbitTemplate broker) {
        if(broker==null) return Map.of("enabled",false);
        try {
            return broker.execute(channel->Map.of("reachable",true,
                    "notificationReady",channel.messageCount("mes.training.notifications"),
                    "deadLetters",channel.messageCount("mes.training.notifications.dead")));
        } catch(RuntimeException unavailable) {
            return Map.of("reachable",false);
        }
    }

    private Map<String,Object> pool(HikariDataSource source) {
        if(source==null || source.getHikariPoolMXBean()==null) return Map.of("initialized",false);
        var bean=source.getHikariPoolMXBean();
        return Map.of("initialized",true,"active",bean.getActiveConnections(),"idle",bean.getIdleConnections(),
                "total",bean.getTotalConnections(),"waiting",bean.getThreadsAwaitingConnection(),"maximum",source.getMaximumPoolSize());
    }
}
