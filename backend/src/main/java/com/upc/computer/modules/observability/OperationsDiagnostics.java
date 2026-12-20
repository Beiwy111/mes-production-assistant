package com.upc.computer.modules.observability;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.upc.computer.common.BusinessException;
import com.upc.computer.common.Result;
import com.upc.computer.modules.cache.ReferenceCacheBackend;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

/** Short-lived probes. No caller-supplied destinations, cache keys or message bodies. */
@RestController
@RequestMapping("/training/operations")
@ConditionalOnProperty(name = "mes.training.metrics.enabled", havingValue = "true")
public class OperationsDiagnostics {
    private final TrainingOperations access;
    private final ObjectProvider<RabbitTemplate> broker;
    private final ObjectProvider<ReferenceCacheBackend> cache;
    private final JdbcTemplate db;

    public OperationsDiagnostics(TrainingOperations access,
            @Qualifier("trainingRabbitTemplate") ObjectProvider<RabbitTemplate> broker,
            ObjectProvider<ReferenceCacheBackend> cache, JdbcTemplate db) {
        this.access = access;
        this.broker = broker;
        this.cache = cache;
        this.db = db;
    }

    public record QueueResult(String messageId, long before, long queued, long remaining) {}

    @PostMapping("/queue-probe")
    public Result<QueueResult> queueProbe() {
        access.requireAdmin();
        var rabbit = broker.getIfAvailable();
        if (rabbit == null) throw new BusinessException(503, "未启用消息服务");
        try {
            return Result.success(rabbit.invoke(ops -> ops.execute(OperationsDiagnostics::roundTrip)));
        } catch (AmqpException failed) {
            throw new BusinessException(503, "未完成消息收发核对，请检查 RabbitMQ");
        }
    }

    static QueueResult roundTrip(Channel channel) throws IOException {
        String id = UUID.randomUUID().toString();
        byte[] payload = id.getBytes(StandardCharsets.US_ASCII);
        // Only this connection can access the random queue. Expire it even if cleanup is interrupted.
        String queue = channel.queueDeclare("", false, true, true,
                java.util.Map.of("x-expires", 30000, "x-message-ttl", 10000)).getQueue();
        try {
            long before = channel.messageCount(queue);
            var properties = new AMQP.BasicProperties.Builder().messageId(id).build();
            channel.basicPublish("", queue, properties, payload);
            // The publish is asynchronous. Count only after the broker confirms it on this channel.
            try {
                if (!channel.waitForConfirms(2500)) throw new IOException("Probe publish rejected");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Probe interrupted", interrupted);
            } catch (TimeoutException timeout) {
                throw new IOException("Probe publish timed out", timeout);
            }
            long queued = channel.messageCount(queue);
            var delivery = channel.basicGet(queue, false);
            if (delivery == null || !id.equals(delivery.getProps().getMessageId())
                    || !Arrays.equals(payload, delivery.getBody())) {
                throw new IOException("Probe delivery not verified");
            }
            channel.basicAck(delivery.getEnvelope().getDeliveryTag(), false);
            var result = new QueueResult(id, before, queued, channel.messageCount(queue));
            TeachingLog.LOG.info("[MES][RabbitMQ] 独立队列探测 消息={} 发送前={} 入队后={} 消费后={}",
                    id, before, queued, result.remaining());
            return result;
        } finally {
            channel.queueDelete(queue);
        }
    }

    public record CacheRead(boolean hit, long routes) {}
    public record CacheResult(CacheRead first, CacheRead second) {}

    @PostMapping("/cache-probe")
    public Result<CacheResult> cacheProbe() {
        access.requireAdmin();
        var backend = cache.getIfAvailable();
        if (backend == null) throw new BusinessException(503, "未启用缓存服务");
        String key = "mes:monitor:routes:" + UUID.randomUUID();
        try {
            try {
                var first = timedRead(backend, key, 1);
                return Result.success(new CacheResult(first, timedRead(backend, key, 2)));
            } finally {
                backend.delete(key);
            }
        } catch (IOException | NumberFormatException failed) {
            throw new BusinessException(503, "未完成缓存读写核对，请检查 Memcached");
        }
    }

    private CacheRead timedRead(ReferenceCacheBackend backend, String key, int index) throws IOException {
        long start = System.nanoTime();
        var read = readRoutes(backend, key);
        TeachingLog.LOG.info("[MES][Memcached] 路线数量探测 第{}次 状态={} 路线数={} 查询耗时={} ms",
                index, read.hit() ? "HIT" : "MISS", read.routes(), TeachingLog.ms(start));
        return read;
    }

    private CacheRead readRoutes(ReferenceCacheBackend backend, String key) throws IOException {
        byte[] stored = backend.get(key);
        if (stored != null) return new CacheRead(true, Long.parseLong(new String(stored, StandardCharsets.US_ASCII)));
        long count = db.queryForObject("SELECT COUNT(*) FROM process_route", Long.class);
        backend.set(key, Long.toString(count).getBytes(StandardCharsets.US_ASCII), 30);
        return new CacheRead(false, count);
    }
}
