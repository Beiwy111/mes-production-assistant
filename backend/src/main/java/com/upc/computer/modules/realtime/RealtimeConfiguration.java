package com.upc.computer.modules.realtime;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.upc.computer.common.JwtUtil;
import com.upc.computer.service.AuthService;
import com.upc.computer.modules.messaging.*;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor;
import java.util.Map;
@Configuration(proxyBeanMethods=false) @EnableWebSocket
@ConditionalOnProperty(name="mes.training.realtime.enabled",havingValue="true")
public class RealtimeConfiguration implements WebSocketConfigurer {
    private final RealtimeHub hub;private final String origin;
    public RealtimeConfiguration(JwtUtil jwt,AuthService auth,ObjectMapper json,@Value("${mes.instance-id:training}")String instance,@Value("${mes.training.realtime.allowed-origin:http://127.0.0.1:28090}")String origin){this.hub=new RealtimeHub(jwt,auth,json,instance);this.origin=origin;}
    @Bean(destroyMethod="close") RealtimeHub realtimeHub(){return hub;}
    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry){
        registry.addHandler(hub,"/training/events").setAllowedOrigins(origin.split(",\\s*")).addInterceptors(new HttpSessionHandshakeInterceptor(){
            @Override public boolean beforeHandshake(org.springframework.http.server.ServerHttpRequest request,org.springframework.http.server.ServerHttpResponse response,org.springframework.web.socket.WebSocketHandler handler,Map<String,Object> attributes){return request.getURI().getRawQuery()==null;}
        });
    }
    @Configuration(proxyBeanMethods=false)
    @ConditionalOnProperty(name={"mes.training.events.enabled", "mes.training.realtime.enabled"},havingValue="true")
    static class Broker {
        private final RealtimeHub hub;
        Broker(RealtimeHub hub, org.springframework.jdbc.core.JdbcTemplate db) {
            this.hub=hub;
            hub.latest = () -> db.queryForList("""
                SELECT event_id AS eventId,event_type AS eventType,aggregate_id AS aggregateId,
                       trace_id AS traceId,UNIX_TIMESTAMP(created_at)*1000 AS created
                FROM mes_event_outbox WHERE status='PUBLISHED'
                    AND event_type IN ('production.reported','production.dispatch.created',
                      'quality.inspection.passed','warehouse.inbound.confirmed')
                ORDER BY created_at DESC,event_id LIMIT 1""");
        }
        @Bean Queue realtimeQueue(){return new AnonymousQueue();}
        @Bean Declarables dashboardBindings(Queue realtimeQueue) {
            var exchange = new DirectExchange(TrainingEventConfiguration.DASHBOARD_EXCHANGE);
            return new Declarables(exchange, BindingBuilder.bind(realtimeQueue).to(exchange).with(BusinessEvent.ORDER_CHANGED));
        }
        @Bean Binding realtimeBinding(Queue realtimeQueue){return BindingBuilder.bind(realtimeQueue).to(new TopicExchange(TrainingEventConfiguration.EXCHANGE,true,false)).with("#");}
        @Bean SimpleMessageListenerContainer realtimeListener(ConnectionFactory factory,Queue realtimeQueue,ObjectMapper json,com.upc.computer.service.MesSnapshotService snapshots){
            var listener=new SimpleMessageListenerContainer(factory);listener.setQueues(realtimeQueue);listener.setDefaultRequeueRejected(false);
            listener.setMessageListener((MessageListener)message->{try{var event=json.readValue(message.getBody(),BusinessEvent.class);snapshots.invalidateSnapshotCache();hub.broadcast(event);}catch(Exception invalid){org.slf4j.LoggerFactory.getLogger(RealtimeConfiguration.class).warn("Discarded invalid realtime envelope");}});return listener;
        }
    }
}
