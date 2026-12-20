package com.upc.training.notification;

import org.springframework.stereotype.Component;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.core.*;
import com.rabbitmq.client.Channel;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** DB commit precedes ACK. Poison data goes to DLQ; transient failures retry finitely. */
@Component
public class NotificationConsumer {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(NotificationConsumer.class);

    private static String safeId(Object id) {
        return id instanceof String value && value.matches("[a-f0-9-]{32,36}") ? value : "-";
    }
    private final InboxRepository inbox;private final RabbitTemplate rabbit;
    public NotificationConsumer(InboxRepository inbox,RabbitTemplate rabbit){this.inbox=inbox;this.rabbit=rabbit;}
    @RabbitListener(queues="mes.training.notifications",ackMode="MANUAL")
    public void receive(Message message,Channel channel)throws Exception {
        long tag=message.getMessageProperties().getDeliveryTag();
        long start=System.nanoTime();
        String id=safeId(message.getMessageProperties().getMessageId());
        String trace=safeId(message.getMessageProperties().getHeaders().get("traceId"));
        try{
            inbox.accept(new String(message.getBody(),StandardCharsets.UTF_8));
            channel.basicAck(tag,false);
            LOG.info("[MES][RabbitMQ] 通知幂等处理完成 ACK 事件={} trace={} 消费耗时={} ms",
                    id,trace,Math.round((System.nanoTime()-start)/1000.0)/1000.0);
        }
        catch(IllegalArgumentException invalid){
            channel.basicNack(tag,false,false);
            LOG.warn("[MES][RabbitMQ] 消息校验失败 已拒绝进入死信 事件={} trace={}",id,trace);
        }
        catch(Exception unavailable){
            Number count=message.getMessageProperties().getHeader("mes-retry");int attempt=count==null?0:count.intValue();
            if(attempt>=3){
                channel.basicNack(tag,false,false);
                LOG.warn("[MES][RabbitMQ] 重试耗尽 已拒绝进入死信 事件={} trace={} 原因={}",id,trace,unavailable.getClass().getSimpleName());
                return;
            }
            try{
                var retry=MessageBuilder.fromClonedMessage(message).setHeader("mes-retry",attempt+1).setDeliveryMode(MessageDeliveryMode.PERSISTENT).build();
                var confirmation=new CorrelationData(UUID.randomUUID().toString());rabbit.setMandatory(true);
                rabbit.send("mes.training.retry",message.getMessageProperties().getReceivedRoutingKey(),retry,confirmation);
                if(!confirmation.getFuture().get(3,TimeUnit.SECONDS).isAck()||confirmation.getReturned()!=null)throw new IllegalStateException("Retry not confirmed");
                channel.basicAck(tag,false);
                LOG.warn("[MES][RabbitMQ] 已提交重试 事件={} trace={} 重试次数={} 原因={}",id,trace,attempt+1,unavailable.getClass().getSimpleName());
            }catch(Exception retryUnavailable){channel.basicNack(tag,false,true);throw retryUnavailable;}
        }
    }
}
