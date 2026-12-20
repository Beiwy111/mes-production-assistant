package com.upc.computer.modules.realtime;

import com.upc.computer.mapper.CustomerOrderItemMapper;
import com.upc.computer.mapper.CustomerOrderMapper;
import com.upc.computer.mapper.DeliveryOrderMapper;
import com.upc.computer.modules.messaging.BusinessEvent;
import com.upc.computer.modules.messaging.OutboxStore;
import com.upc.computer.service.MesSnapshotService;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Set;

/** Cover portal, workflow, planning and legacy CRUD writes at their shared persistence boundary. */
@Component
@ConditionalOnProperty(name = "mes.training.realtime.enabled", havingValue = "true")
@Intercepts(@Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class}))
public class OrderChangeInterceptor implements Interceptor {
    private static final Logger LOG = LoggerFactory.getLogger(OrderChangeInterceptor.class);
    private static final Set<String> MAPPERS = Set.of(CustomerOrderMapper.class.getName(),
            CustomerOrderItemMapper.class.getName(), DeliveryOrderMapper.class.getName());

    // The hub and snapshots themselves depend on MyBatis mappers.
    private final ObjectProvider<RealtimeHub> hub;
    private final ObjectProvider<MesSnapshotService> snapshots;
    private final ObjectProvider<OutboxStore> outbox;

    public OrderChangeInterceptor(ObjectProvider<RealtimeHub> hub, ObjectProvider<MesSnapshotService> snapshots,
                                  ObjectProvider<OutboxStore> outbox) {
        this.hub = hub;
        this.snapshots = snapshots;
        this.outbox = outbox;
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        Object result = invocation.proceed();
        String id = ((MappedStatement) invocation.getArgs()[0]).getId();
        int separator = id.lastIndexOf('.');
        if (result instanceof Integer rows && rows > 0 && separator > 0 && MAPPERS.contains(id.substring(0, separator))) {
            changed();
        }
        return result;
    }

    private void changed() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            // A direct, auto-committed mapper call outside a service transaction.
            publishLocal(BusinessEvent.orderChanged());
            return;
        }
        // One refresh per commit, including header + items and shipment + order status.
        for (var hook : TransactionSynchronizationManager.getSynchronizations()) {
            if (hook instanceof PendingRefresh) return;
        }
        TransactionSynchronizationManager.registerSynchronization(new PendingRefresh());
    }

    private final class PendingRefresh implements TransactionSynchronization {
        private final BusinessEvent event = BusinessEvent.orderChanged();
        private final OutboxStore store = outbox.getIfAvailable();

        @Override public void beforeCommit(boolean readOnly) {
            if (store != null) store.append(event);
        }

        @Override public void afterCommit() {
            if (store == null) publishLocal(event);
        }
    }

    private void publishLocal(BusinessEvent event) {
        try {
            snapshots.getObject().invalidateSnapshotCache();
            hub.getObject().broadcast(event);
        } catch (RuntimeException failure) {
            // The business write already committed. A failed refresh must not invite a duplicate submission.
            LOG.warn("Order refresh failed after commit, event={}", event.eventId(), failure);
        }
    }
}
