package com.upc.computer.modules.messaging;
import com.upc.computer.modules.observability.TeachingLog;
public class OutboxRelay {
    @FunctionalInterface public interface Transport{void send(String body)throws Exception;}
    private final OutboxStore store;private final Transport transport;private final String worker=java.util.UUID.randomUUID().toString();
    public OutboxRelay(OutboxStore store,Transport transport){this.store=store;this.transport=transport;}
    public int drain(){
        int sent=0;
        for(var row:store.claim(worker)){
            String id=(String)row.get("eventId");
            try{
                long start=System.nanoTime();
                transport.send((String)row.get("payload"));
                store.published(id,worker);
                TeachingLog.LOG.info("[MES][RabbitMQ] 已收到发布确认 事件={} 耗时={} ms", TeachingLog.id(id), TeachingLog.ms(start));
                sent++;
            }
            catch(Exception failure){store.retry(id,worker);org.slf4j.LoggerFactory.getLogger(OutboxRelay.class).warn("event_delivery_pending eventId={} failureType={}",id,failure.getClass().getSimpleName());}
        }
        return sent;
    }
}
