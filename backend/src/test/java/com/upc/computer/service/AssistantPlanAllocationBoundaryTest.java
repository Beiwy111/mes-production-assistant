package com.upc.computer.service;

import com.upc.computer.modules.planning.OrderLineAllocationGuard;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.upc.computer.assistant.v2.action.AgentDomainCrudService;
import com.upc.computer.common.BusinessException;
import com.upc.computer.entity.*;
import com.upc.computer.mapper.*;
import com.upc.computer.service.impl.ProductionServiceImpl;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class AssistantPlanAllocationBoundaryTest {
    JdbcTemplate db;AgentDomainCrudService crud;
    @BeforeEach void setup() {
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");db=new JdbcTemplate(ds);
        db.execute("CREATE TABLE customer_order(order_id BIGINT PRIMARY KEY,order_no VARCHAR(80))");
        db.execute("CREATE TABLE customer_order_item(order_item_id BIGINT PRIMARY KEY,order_id BIGINT,material_id BIGINT,quantity DECIMAL(18,4),item_status VARCHAR(30))");
        db.execute("CREATE TABLE production_plan(plan_id BIGINT PRIMARY KEY,source_order_id BIGINT,plan_status VARCHAR(30))");
        db.execute("CREATE TABLE production_plan_item(plan_item_id BIGINT AUTO_INCREMENT PRIMARY KEY,plan_id BIGINT,order_item_id BIGINT,material_id BIGINT,planned_quantity DECIMAL(18,4),item_status VARCHAR(30))");
        db.update("INSERT INTO customer_order VALUES(1,'CO1'),(2,'CO2')");
        db.update("INSERT INTO customer_order_item VALUES(11,1,10,10,'PENDING'),(21,2,10,10,'PENDING')");
        db.update("INSERT INTO production_plan VALUES(1,1,'DRAFT'),(2,1,'DRAFT'),(3,2,'DRAFT')");
        db.update("INSERT INTO production_plan_item VALUES(101,1,11,10,10,'PENDING')");
        var plans=mock(ProductionPlanMapper.class);var items=mock(ProductionPlanItemMapper.class);
        when(plans.getPlanById(anyLong())).thenAnswer(i->db.query("SELECT * FROM production_plan WHERE plan_id=?",(rs,n)->{var p=new ProductionPlan();p.setPlanId(rs.getLong("plan_id"));p.setSourceOrderId(rs.getLong("source_order_id"));p.setPlanStatus(rs.getString("plan_status"));return p;},i.getArgument(0,Long.class)).stream().findFirst().orElse(null));
        when(items.getPlanItemById(anyLong())).thenAnswer(i->db.query("SELECT * FROM production_plan_item WHERE plan_item_id=?",(rs,n)->{var p=new ProductionPlanItem();p.setPlanItemId(rs.getLong("plan_item_id"));p.setPlanId(rs.getLong("plan_id"));p.setOrderItemId(rs.getObject("order_item_id",Long.class));p.setMaterialId(rs.getLong("material_id"));p.setPlannedQuantity(rs.getBigDecimal("planned_quantity"));p.setItemStatus(rs.getString("item_status"));return p;},i.getArgument(0,Long.class)).stream().findFirst().orElse(null));
        doAnswer(i->{ProductionPlanItem p=i.getArgument(0);db.update("INSERT INTO production_plan_item(plan_id,order_item_id,material_id,planned_quantity,item_status) VALUES(?,?,?,?,?)",p.getPlanId(),p.getOrderItemId(),p.getMaterialId(),p.getPlannedQuantity(),p.getItemStatus());return null;}).when(items).insertPlanItem(any());
        doAnswer(i->{ProductionPlanItem p=i.getArgument(0);db.update("UPDATE production_plan_item SET plan_id=?,order_item_id=?,material_id=?,planned_quantity=?,item_status=? WHERE plan_item_id=?",p.getPlanId(),p.getOrderItemId(),p.getMaterialId(),p.getPlannedQuantity(),p.getItemStatus(),p.getPlanItemId());return null;}).when(items).updatePlanItem(any());
        doAnswer(i->{ProductionPlan p=i.getArgument(0);db.update("UPDATE production_plan SET source_order_id=?,plan_status=? WHERE plan_id=?",p.getSourceOrderId(),p.getPlanStatus(),p.getPlanId());return null;}).when(plans).updatePlan(any());
        var service=new ProductionServiceImpl();ReflectionTestUtils.setField(service,"productionPlanMapper",plans);ReflectionTestUtils.setField(service,"productionPlanItemMapper",items);
        try {ReflectionTestUtils.setField(service,"allocationGuard",new OrderLineAllocationGuard(db));}catch(IllegalArgumentException baseline){}
        var factory=new ProxyFactory(service);factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(ds),new AnnotationTransactionAttributeSource()));
        crud=new AgentDomainCrudService(null,(ProductionService)factory.getProxy(),null,null,null,null,null,null,null,new ObjectMapper());
    }
    void create(Map<String,Object> p){crud.execute("crud.production.planItem.create",p);}
    void update(Map<String,Object> p){crud.execute("crud.production.planItem.update",p);}
    @Test void allowedAssistantCreateCannotDuplicateUrgentAllocation(){assertThatThrownBy(()->create(Map.of("planId",2,"orderItemId",11,"materialId",10,"plannedQuantity",1))).isInstanceOf(BusinessException.class);}
    @Test void allowedAssistantMergedUpdateCannotExceedDemand(){assertThatThrownBy(()->update(Map.of("planItemId",101,"plannedQuantity",11))).isInstanceOf(BusinessException.class);assertThat(db.queryForObject("SELECT planned_quantity FROM production_plan_item WHERE plan_item_id=101",BigDecimal.class)).isEqualByComparingTo("10");}
    @Test void catalogCreateWithoutLineResolvesUniqueSourceAndConsumesQuota(){db.update("UPDATE production_plan_item SET planned_quantity=4");create(Map.of("planId",2,"materialId",10,"plannedQuantity",6));assertThat(db.queryForObject("SELECT order_item_id FROM production_plan_item WHERE plan_id=2",Long.class)).isEqualTo(11L);assertThatThrownBy(()->create(Map.of("planId",2,"materialId",10,"plannedQuantity",1))).isInstanceOf(BusinessException.class);}
    @Test void absentOrAmbiguousSourceLineRequiresReview(){db.update("INSERT INTO customer_order_item VALUES(12,1,10,10,'PENDING')");assertThatThrownBy(()->create(Map.of("planId",2,"materialId",10,"plannedQuantity",1))).isInstanceOf(BusinessException.class);assertThatThrownBy(()->create(Map.of("planId",2,"materialId",999,"plannedQuantity",1))).isInstanceOf(BusinessException.class);}
    @Test void wrongExplicitLineCannotBorrowAnotherOrdersDemand(){assertThatThrownBy(()->create(Map.of("planId",2,"orderItemId",21,"materialId",10,"plannedQuantity",1))).isInstanceOf(BusinessException.class);}
    @Test void historicalAssistantOrphanAllocationRequiresReview(){db.update("UPDATE production_plan_item SET order_item_id=NULL");assertThatThrownBy(()->create(Map.of("planId",2,"materialId",10,"plannedQuantity",1))).isInstanceOf(BusinessException.class);}
    @Test void cancelledItemReactivationRechecksOtherAllocations(){db.update("UPDATE production_plan_item SET item_status='CANCELLED'");db.update("INSERT INTO production_plan_item VALUES(102,2,11,10,10,'PENDING')");assertThatThrownBy(()->update(Map.of("planItemId",101,"itemStatus","PENDING"))).isInstanceOf(BusinessException.class);}
    @Test void cancelledHeaderRevivalAggregatesAllOfItsItems(){db.update("UPDATE production_plan SET plan_status='CANCELLED' WHERE plan_id=1");db.update("INSERT INTO production_plan_item VALUES(102,2,11,10,1,'PENDING')");assertThatThrownBy(()->crud.execute("crud.production.plan.update",Map.of("planId",1,"planStatus","DRAFT"))).isInstanceOf(BusinessException.class);}
    @Test void cancelledHeaderRevivalCountsSiblingItemsTogether(){db.update("UPDATE production_plan SET plan_status='CANCELLED' WHERE plan_id=1");db.update("UPDATE production_plan_item SET planned_quantity=6");db.update("INSERT INTO production_plan_item VALUES(102,1,11,10,6,'PENDING')");assertThatThrownBy(()->crud.execute("crud.production.plan.update",Map.of("planId",1,"planStatus","DRAFT"))).isInstanceOf(BusinessException.class);}
    @Test void movingItemToFullOrderCannotBypassCap(){db.update("INSERT INTO production_plan_item VALUES(102,3,21,10,10,'PENDING')");assertThatThrownBy(()->update(Map.of("planItemId",101,"planId",3,"orderItemId",21))).isInstanceOf(BusinessException.class);}
    @Test void movingItemToAnotherOrderWithCapacityIsAllowed(){update(Map.of("planItemId",101,"planId",3,"orderItemId",21));assertThat(db.queryForObject("SELECT order_item_id FROM production_plan_item WHERE plan_item_id=101",Long.class)).isEqualTo(21L);}
    @Test void validQuantityDecreaseAndCancellationRemainAllowed(){update(Map.of("planItemId",101,"plannedQuantity",6));update(Map.of("planItemId",101,"itemStatus","CANCELLED"));create(Map.of("planId",2,"materialId",10,"plannedQuantity",10));}
    @Test void headerSourceChangeCannotDetachExistingAllocationIdentity(){assertThatThrownBy(()->crud.execute("crud.production.plan.update",Map.of("planId",1,"sourceOrderId",2))).isInstanceOf(BusinessException.class);}
    @Test void validHeaderRevivalRetainsItsAllocation(){db.update("UPDATE production_plan SET plan_status='CANCELED' WHERE plan_id=1");crud.execute("crud.production.plan.update",Map.of("planId",1,"planStatus","DRAFT"));assertThat(db.queryForObject("SELECT plan_status FROM production_plan WHERE plan_id=1",String.class)).isEqualTo("DRAFT");}
    @Test void movingItemMayResolveNewSourceWhenCallerClearsOldLink(){var payload=new HashMap<String,Object>(Map.of("planItemId",101,"planId",3));payload.put("orderItemId",null);update(payload);assertThat(db.queryForObject("SELECT order_item_id FROM production_plan_item WHERE plan_item_id=101",Long.class)).isEqualTo(21L);}
    @Test void concurrentAssistantCreatesCannotSpendSameRemainingDemand() throws Exception {
        var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        Callable<Boolean> writer=()->{start.await();try{create(Map.of("planId",3,"materialId",10,"plannedQuantity",6));return true;}catch(BusinessException expected){return false;}};
        try {var a=pool.submit(writer);var b=pool.submit(writer);start.countDown();assertThat(List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);assertThat(db.queryForObject("SELECT SUM(planned_quantity) FROM production_plan_item WHERE order_item_id=21",BigDecimal.class)).isEqualByComparingTo("6");}
        finally {pool.shutdownNow();}
    }
}
