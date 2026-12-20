package com.upc.computer.modules.realtime;
import com.upc.computer.modules.observability.TeachingLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.upc.computer.common.JwtUtil;
import com.upc.computer.dto.LoginResponse;
import com.upc.computer.service.AuthService;
import com.upc.computer.modules.messaging.BusinessEvent;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.*;
import java.util.*;
import java.util.concurrent.*;
/** No subscription or business payload until an active Redis-backed session is verified. */
public class RealtimeHub extends TextWebSocketHandler implements AutoCloseable {
    private final JwtUtil jwt;private final AuthService auth;private final ObjectMapper json;private final String instance;
    private final ConcurrentMap<String,Client> clients=new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"mes-realtime-auth");t.setDaemon(true);return t;});
    java.util.function.Supplier<List<Map<String,Object>>> latest = List::of;
    private static class Client {
        long lastReplay;
        final WebSocketSession session;final long opened=System.currentTimeMillis();String token;LoginResponse actor;
        final Set<String> seen=new LinkedHashSet<>();Client(WebSocketSession session){this.session=session;}
    }
    public RealtimeHub(JwtUtil jwt,AuthService auth,ObjectMapper json,String instance){this.jwt=jwt;this.auth=auth;this.json=json;this.instance=instance;timer.scheduleWithFixedDelay(this::tick,2,2,TimeUnit.SECONDS);}
    @Override public void afterConnectionEstablished(WebSocketSession session)throws Exception{
        if(clients.size()>=128){session.close(CloseStatus.POLICY_VIOLATION);return;}
        session.setTextMessageSizeLimit(8192);clients.put(session.getId(),new Client(new ConcurrentWebSocketSessionDecorator(session,1500,65536)));
    }
    @Override public void handleTextMessage(WebSocketSession session,TextMessage message)throws Exception{
        Client client=clients.get(session.getId());if(client==null)return;
        try{
            var input=json.readTree(message.getPayload());String type=input.path("type").asText();
            synchronized(client){
                if(client.actor==null){
                    if(!type.equals("authenticate")||input.size()!=2)throw new IllegalArgumentException();String token=input.path("token").asText();
                    if(token.isBlank()||token.length()>4096||!jwt.validateToken(token))throw new IllegalArgumentException();var actor=auth.getLoginSession(token);
                    if(actor==null||actor.getUserId()==null||actor.getRoleCode()==null||actor.getUsername()==null)throw new IllegalArgumentException();client.actor=actor;client.token=token;send(client,Map.of("type","ready","instanceId",instance));
                    TeachingLog.LOG.info("[MES][WebSocket] 已认证 节点={} 在线={}",instance,authenticatedConnections());
                }else if(type.equals("replay") && input.size()==1 &&
                        "ADMIN".equalsIgnoreCase(client.actor.getRoleCode()) && active(client)){
                    long now=System.currentTimeMillis();
                    if(now-client.lastReplay>=1500){
                        client.lastReplay=now;
                        var rows=latest.get();
                        send(client,Map.of("type","history.replay","rows",rows));
                        TeachingLog.LOG.info("[MES][WebSocket] 历史回放已发送 节点={} 条数={}",instance,rows.size());
                    }
                }else if(!type.equals("pong")||input.size()!=1)throw new IllegalArgumentException();
            }
        }catch(Exception rejected){disconnect(client);}
    }
    private boolean active(Client client){
        try{var now=jwt.validateToken(client.token)?auth.getLoginSession(client.token):null;return now!=null&&Objects.equals(now.getUserId(),client.actor.getUserId())&&Objects.equals(now.getRoleCode(),client.actor.getRoleCode())&&Objects.equals(now.getUsername(),client.actor.getUsername());}
        catch(Exception unavailable){return false;}
    }
    private boolean visible(BusinessEvent event,LoginResponse actor){
        String role=actor.getRoleCode().toUpperCase(Locale.ROOT);
        var production=Set.of("production.plan.submitted","production.plan.rescheduled","production.dispatch.created","production.dispatch.reminded","production.dispatch.reassigned","production.reported","quality.inspection.submitted","quality.inspection.passed","quality.inspection.changed","warehouse.inbound.confirmed");
        if(production.contains(event.eventType())&&Set.of("ADMIN","MANAGER").contains(role))return true;
        if(role.equals("PLANNER")&&Set.of("production.plan.submitted","production.plan.rescheduled","production.dispatch.reassigned","production.reported","warehouse.inbound.confirmed").contains(event.eventType()))return true;
        // The replaced owner needs a refresh hint, not the new owner's inbox notification or business payload.
        if(role.equals("OPERATOR")&&"production.dispatch.reassigned".equals(event.eventType())&&event.data()!=null
                &&actor.getUsername()!=null&&!actor.getUsername().isBlank()
                &&actor.getUsername().equals(event.data().get("previousOperator")))return true;
        return event.recipients()!=null&&event.recipients().stream().anyMatch(t->(t.role().equalsIgnoreCase(role)||t.role().equals("ALL"))&&(t.username()==null||t.username().isBlank()||t.username().equals(actor.getUsername())));
    }
    public void broadcast(BusinessEvent event){
        if(event==null||event.eventId()==null||!event.eventId().matches("[a-f0-9-]{36}")||event.aggregateId()==null||event.aggregateId().length()>160||event.eventType()==null||!event.eventType().matches("[a-z.]{1,80}"))return;
        int delivered=0;
        for(Client client:clients.values())synchronized(client){
            if(client.actor==null)continue;if(!active(client)){disconnect(client);continue;}
            if(!visible(event,client.actor)||!client.seen.add(event.eventId()))continue;
            if(client.seen.size()>1024){var first=client.seen.iterator();first.next();first.remove();}
            try{send(client,Map.of("type","business.changed","eventId",event.eventId(),"eventType",event.eventType(),"aggregateId",event.aggregateId(),"occurredAt",event.occurredAt(),"traceId",event.traceId()));delivered++;}catch(Exception failed){disconnect(client);}
        }
        TeachingLog.LOG.info("[MES][WebSocket] 节点={} 事件={} 类型={} 发送成功连接数={}",instance,event.eventId(),event.eventType(),delivered);
    }
    private void tick(){
        for(Client client:clients.values())synchronized(client){
            if(client.actor==null){if(System.currentTimeMillis()-client.opened>5000)disconnect(client);continue;}
            if(!active(client)){disconnect(client);continue;}
            try{send(client,Map.of("type","ping"));}catch(Exception failed){disconnect(client);}
        }
    }
    private void send(Client client,Map<String,?> body)throws Exception{client.session.sendMessage(new TextMessage(json.writeValueAsString(body)));}
    private void disconnect(Client client){clients.remove(client.session.getId());try{client.session.close(CloseStatus.POLICY_VIOLATION);}catch(Exception ignored){}}
    @Override public void afterConnectionClosed(WebSocketSession session,CloseStatus status){clients.remove(session.getId());}
    public int authenticatedConnections(){return (int)clients.values().stream().filter(c->c.actor!=null).count();}
    @Override public void close(){timer.shutdownNow();clients.values().forEach(this::disconnect);}
}
