package com.upc.computer.modules.realtime;

import com.upc.computer.entity.CustomerOrder;
import com.upc.computer.entity.CustomerOrderItem;
import com.upc.computer.entity.DeliveryOrder;
import com.upc.computer.mapper.CustomerOrderItemMapper;
import com.upc.computer.mapper.CustomerOrderMapper;
import com.upc.computer.mapper.DeliveryOrderMapper;
import com.upc.computer.modules.messaging.BusinessEvent;
import com.upc.computer.modules.messaging.OutboxStore;
import com.upc.computer.service.MesSnapshotService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderChangeInterceptorTest {
    private final RealtimeHub hub = mock(RealtimeHub.class);
    private final MesSnapshotService snapshots = mock(MesSnapshotService.class);
    private final ObjectProvider<OutboxStore> stores = mock(ObjectProvider.class);
    private TransactionTemplate tx;
    private CustomerOrderMapper orders;
    private CustomerOrderItemMapper items;
    private DeliveryOrderMapper deliveries;
    private JdbcTemplate db;

    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        db = new JdbcTemplate(source);
        db.execute("create table customer_order(order_id bigint primary key, order_no varchar, customer_name varchar," +
                "customer_contact varchar,customer_phone varchar,order_date date,required_delivery_date date," +
                "order_amount decimal,audit_status varchar,audit_user_id bigint,audit_at timestamp,audit_opinion varchar," +
                "remark varchar,created_by bigint,created_at timestamp,updated_at timestamp)");
        db.execute("create table customer_order_item(order_item_id bigint primary key,order_id bigint,material_id bigint," +
                "product_name varchar,specification varchar,quantity decimal,unit varchar,unit_price decimal,line_amount decimal," +
                "delivery_date date,item_status varchar,created_at timestamp,updated_at timestamp)");
        db.execute("create table delivery_order(delivery_id bigint primary key,delivery_no varchar,order_id bigint,work_order_id bigint," +
                "customer_name varchar,material_id bigint,batch_no varchar,delivery_quantity decimal,delivery_date date," +
                "logistics_company varchar,logistics_no varchar,receiver_name varchar,receiver_phone varchar,receiver_address varchar," +
                "delivery_status varchar,shipped_by bigint,remark varchar,created_at timestamp,updated_at timestamp)");
        ObjectProvider<RealtimeHub> hubs = mock(ObjectProvider.class);
        ObjectProvider<MesSnapshotService> services = mock(ObjectProvider.class);
        when(hubs.getObject()).thenReturn(hub);
        when(services.getObject()).thenReturn(snapshots);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setPlugins(new OrderChangeInterceptor(hubs, services, stores));
        var sql = new SqlSessionTemplate(factory.getObject());
        sql.getConfiguration().addMapper(CustomerOrderMapper.class);
        sql.getConfiguration().addMapper(CustomerOrderItemMapper.class);
        sql.getConfiguration().addMapper(DeliveryOrderMapper.class);
        orders = sql.getMapper(CustomerOrderMapper.class);
        items = sql.getMapper(CustomerOrderItemMapper.class);
        deliveries = sql.getMapper(DeliveryOrderMapper.class);
    }

    @Test void localRefreshFollowsEachCommitAndCoalescesMultiTableWrites() {
        var order = new CustomerOrder();
        order.setOrderId(1L);
        var line = new CustomerOrderItem();
        line.setOrderItemId(2L);
        line.setOrderId(1L);
        var delivery = new DeliveryOrder();
        delivery.setDeliveryId(3L);
        delivery.setOrderId(1L);
        tx.executeWithoutResult(status -> {
            orders.insertCustomerOrder(order);
            items.insertOrderItem(line);
            verifyNoInteractions(hub, snapshots);
        });
        verify(hub).broadcast(argThat(e -> e.eventType().equals("order.changed") && e.data().isEmpty()
                && e.recipients().stream().map(BusinessEvent.Target::role).toList().equals(java.util.List.of("ADMIN","MANAGER"))));
        tx.executeWithoutResult(status -> items.updateOrderItem(line));
        order.setAuditStatus("PLAN_PENDING");
        tx.executeWithoutResult(status -> orders.updateCustomerOrder(order));
        tx.executeWithoutResult(status -> deliveries.insertDelivery(delivery));
        tx.executeWithoutResult(status -> {
            delivery.setDeliveryStatus("SHIPPED");
            deliveries.updateDelivery(delivery);
            order.setAuditStatus("SHIPPED");
            orders.updateCustomerOrder(order);
        });
        tx.executeWithoutResult(status -> {
            deliveries.deleteDelivery(3L);
            items.deleteOrderItem(2L);
            orders.deleteCustomerOrder(1L);
        });
        verify(hub, times(6)).broadcast(any());
        verify(snapshots, times(6)).invalidateSnapshotCache();
    }

    @Test void rollbackAndMissingRowsAreSilent() {
        tx.executeWithoutResult(status -> {
            var order = new CustomerOrder();
            order.setOrderId(1L);
            orders.insertCustomerOrder(order);
            status.setRollbackOnly();
        });
        tx.executeWithoutResult(status -> orders.deleteCustomerOrder(1L));
        verifyNoInteractions(hub, snapshots);
    }

    @Test void clusterUsesTransactionalOutboxOnly() {
        var store = mock(OutboxStore.class);
        when(stores.getIfAvailable()).thenReturn(store);
        var order = new CustomerOrder();
        order.setOrderId(1L);
        tx.executeWithoutResult(status -> {
            orders.insertCustomerOrder(order);
            status.setRollbackOnly();
        });
        verifyNoInteractions(store);
        tx.executeWithoutResult(status -> orders.insertCustomerOrder(order));
        verify(store).append(any());
        doThrow(new IllegalStateException("unavailable")).when(store).append(any());
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> orders.deleteCustomerOrder(1L)));
        assertEquals(1, db.queryForObject("select count(*) from customer_order", Integer.class));
        verifyNoInteractions(hub);
    }
}
