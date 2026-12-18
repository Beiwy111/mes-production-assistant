package com.upc.computer.modules.planning;

import com.upc.computer.service.MesPlannerAgentService;
import com.upc.computer.service.MesPlannerSchedulingService;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.upc.computer.common.BusinessException;
import com.upc.computer.dto.LoginResponse;
import com.upc.computer.entity.*;
import com.upc.computer.mapper.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.*;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercises the existing urgent insertion and manual/batch persistence paths using isolated data. */
class OrderLineAllocationRegressionTest {
    JdbcTemplate db;
    JdbcDataSource ds;
    MesPlannerSchedulingService scheduling;
    PlanRescheduleService rush;
    final LocalDate day=LocalDate.of(2027,1,1);
    CustomerOrder order;
    CustomerOrderItem line;

    @BeforeEach void setup() throws Exception {
        ds=new JdbcDataSource(); ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db=new JdbcTemplate(ds);
        db.execute("CREATE TABLE customer_order(order_id BIGINT PRIMARY KEY,order_no VARCHAR(80),audit_status VARCHAR(30))");
        db.execute("CREATE TABLE customer_order_item(order_item_id BIGINT PRIMARY KEY,order_id BIGINT,material_id BIGINT,quantity DECIMAL(18,4),item_status VARCHAR(30))");
        db.execute("CREATE TABLE production_plan(plan_id BIGINT AUTO_INCREMENT PRIMARY KEY,plan_no VARCHAR(80),plan_name VARCHAR(100),source_order_id BIGINT,planned_start_date DATE,planned_end_date DATE,priority VARCHAR(30),plan_status VARCHAR(30),planner_id BIGINT,version_no VARCHAR(30),adjust_reason VARCHAR(500),scheduling_mode VARCHAR(30),parent_plan_no VARCHAR(80))");
        db.execute("CREATE TABLE production_plan_item(plan_item_id BIGINT AUTO_INCREMENT PRIMARY KEY,plan_id BIGINT,order_item_id BIGINT,material_id BIGINT,planned_quantity DECIMAL(18,4),completed_quantity DECIMAL(18,4),planned_start_date DATE,planned_end_date DATE,item_status VARCHAR(30))");
        db.execute("CREATE TABLE production_plan_history(plan_id BIGINT,plan_no VARCHAR(80))");
        db.execute("CREATE TABLE production_plan_schedule(plan_id BIGINT)");
        db.execute("CREATE TABLE work_order(plan_id BIGINT)");
        db.update("INSERT INTO customer_order VALUES(1,'CO1','PLAN_PENDING')");
        db.update("INSERT INTO customer_order_item VALUES(11,1,10,10,'PENDING')");
        order=new CustomerOrder();order.setOrderId(1L);order.setOrderNo("CO1");order.setAuditStatus("PLAN_PENDING");
        line=new CustomerOrderItem();line.setOrderId(1L);line.setOrderItemId(11L);line.setMaterialId(10L);line.setQuantity(BigDecimal.TEN);line.setProductName("电脑");
        var orders=mock(CustomerOrderMapper.class);when(orders.customerOrderList()).thenReturn(new ArrayList<>(List.of(order)));
        var items=mock(CustomerOrderItemMapper.class);when(items.orderItemList()).thenReturn(new ArrayList<>(List.of(line)));
        var plans=mock(ProductionPlanMapper.class);
        doAnswer(i->{ProductionPlan p=i.getArgument(0);db.update("INSERT INTO production_plan(plan_no,source_order_id,plan_status) VALUES(?,?,?)",p.getPlanNo(),p.getSourceOrderId(),p.getPlanStatus());p.setPlanId(db.queryForObject("SELECT MAX(plan_id) FROM production_plan",Long.class));return 1;}).when(plans).insertPlan(any());
        var planItems=mock(ProductionPlanItemMapper.class);
        doAnswer(i->{ProductionPlanItem p=i.getArgument(0);return db.update("INSERT INTO production_plan_item(plan_id,order_item_id,planned_quantity,item_status) VALUES(?,?,?,?)",p.getPlanId(),p.getOrderItemId(),p.getPlannedQuantity(),p.getItemStatus());}).when(planItems).insertPlanItem(any());
        scheduling=spy(new MesPlannerSchedulingService());
        ReflectionTestUtils.setField(scheduling,"customerOrderMapper",orders);
        ReflectionTestUtils.setField(scheduling,"customerOrderItemMapper",items);
        ReflectionTestUtils.setField(scheduling,"productionPlanMapper",plans);
        ReflectionTestUtils.setField(scheduling,"productionPlanItemMapper",planItems);
        ReflectionTestUtils.setField(scheduling,"userMapper",mock(UserMapper.class));
        ReflectionTestUtils.setField(scheduling,"planHistoryMapper",mock(ProductionPlanHistoryMapper.class));
        ReflectionTestUtils.setField(scheduling,"planScheduleMapper",mock(ProductionPlanScheduleMapper.class));
        var agent=mock(MesPlannerAgentService.class);when(agent.analyze(anyString(),any(),any())).thenReturn(Map.of());
        ReflectionTestUtils.setField(scheduling,"plannerAgentService",agent);
        doReturn(Map.of("conflicts",List.of())).when(scheduling).validatePlan(any());
        var sequence=new AtomicInteger();doAnswer(i->"PP202701"+String.format("%03d",sequence.incrementAndGet())).when(scheduling).nextPlanNo();
        rush=new PlanRescheduleService(null,db,scheduling,null,new ObjectMapper(),null,null);
        // No compile-time dependency on the fix: this regression also runs against the pre-fix classes.
        try {
            var guardType=Class.forName("com.upc.computer.modules.planning.OrderLineAllocationGuard");
            var guard=guardType.getConstructor(JdbcTemplate.class).newInstance(db);
            ReflectionTestUtils.setField(scheduling,"allocationGuard",guard);
            ReflectionTestUtils.setField(rush,"allocationGuard",guard);
        } catch(ClassNotFoundException expectedOnBaseline) { }
    }

    void insertRush(int qty) {
        var p=new PlanRescheduleService.ProposedPlan("CO1",11L,"电脑",BigDecimal.valueOf(qty),day,day,List.of());
        ReflectionTestUtils.invokeMethod(rush,"insertRush",p,"urgent",new LoginResponse());
    }
    Map<String,Object> row(int qty) {return new LinkedHashMap<>(Map.of("orderId","CO1","plannedQty",qty,"planStart",day.toString(),"planEnd",day.toString(),"saveAction","draft","schedules",List.of()));}
    void manual(int qty) {scheduling.savePlanWithSchedule(row(qty),"admin");}
    void batch(int qty) {scheduling.saveBatchPlans(Map.of("orders",List.of(row(qty)),"planStart",day.toString(),"planEnd",day.toString(),"saveAction","draft","batchSize",3),"admin");}
    BigDecimal allocated() {return db.queryForObject("SELECT COALESCE(SUM(i.planned_quantity),0) FROM production_plan_item i JOIN production_plan p ON p.plan_id=i.plan_id WHERE p.plan_status NOT IN ('CANCELLED','CANCELED') AND i.item_status NOT IN ('CANCELLED','CANCELED')",BigDecimal.class);}

    @Test void urgentThenManualCannotAllocateSameDemandAgain() {insertRush(10);assertThatThrownBy(()->manual(10)).isInstanceOf(BusinessException.class);assertThat(allocated()).isEqualByComparingTo("10");}
    @Test void urgentThenBatchCannotAllocateSameDemandAgain() {insertRush(10);assertThatThrownBy(()->batch(10)).isInstanceOf(BusinessException.class);assertThat(allocated()).isEqualByComparingTo("10");}
    @Test void partialRushThenManualMayConsumeOnlyRemainder() {insertRush(4);manual(6);assertThat(allocated()).isEqualByComparingTo("10");}
    @Test void partialRushThenBatchRejectsExcessBeforeWritingAnyBatch() {insertRush(4);assertThatThrownBy(()->batch(7)).isInstanceOf(BusinessException.class);assertThat(allocated()).isEqualByComparingTo("4");}
    @Test void partialRushThenBatchCanFillRemainderAcrossChunks() {insertRush(4);batch(6);assertThat(allocated()).isEqualByComparingTo("10");}
    @Test void cancelledPlanReleasesDemand() {insertRush(10);db.update("UPDATE production_plan SET plan_status='CANCELLED'");manual(10);assertThat(allocated()).isEqualByComparingTo("10");}
    @Test void cancelledItemReleasesDemand() {insertRush(10);db.update("UPDATE production_plan_item SET item_status='CANCELLED'");manual(10);assertThat(allocated()).isEqualByComparingTo("10");}
    @Test void cancelledSpellingIsAlsoExcluded() {insertRush(10);db.update("UPDATE production_plan_item SET item_status='CANCELED'");manual(10);assertThat(allocated()).isEqualByComparingTo("10");}
    @Test void completedPlanStillConsumesDemand() {insertRush(10);db.update("UPDATE production_plan SET plan_status='COMPLETED'");assertThatThrownBy(()->manual(1)).isInstanceOf(BusinessException.class);}
    @Test void nullHistoricalStatusesStillConsumeDemand() {insertRush(10);db.update("UPDATE production_plan SET plan_status=NULL");db.update("UPDATE production_plan_item SET item_status=NULL");assertThatThrownBy(()->manual(1)).isInstanceOf(BusinessException.class);}
    @Test void directQuantityAboveOrderDemandIsRejected() {assertThatThrownBy(()->manual(11)).isInstanceOf(BusinessException.class);assertThat(allocated()).isZero();}
    @Test void combinedBatchAggregatesRepeatedOrderBeforeWritingChunks() {
        insertRush(4);
        var payload=Map.<String,Object>of("orders",List.of(row(4),row(4)),"combinedBatch",true,"planStart",day.toString(),"planEnd",day.toString(),"saveAction","draft","batchSize",3);
        assertThatThrownBy(()->scheduling.saveBatchPlans(payload,"admin")).isInstanceOf(BusinessException.class);
        assertThat(allocated()).isEqualByComparingTo("4");
    }
    @Test void unknownHistoricalAllocationCannotSilentlyReleaseDemand() {
        insertRush(4);db.update("UPDATE production_plan_item SET planned_quantity=NULL");
        assertThatThrownBy(()->manual(1)).isInstanceOf(BusinessException.class);
    }
    @Test void urgentInsertionAlsoRechecksEffectiveAllocations() {insertRush(6);assertThatThrownBy(()->insertRush(5)).isInstanceOf(BusinessException.class);assertThat(allocated()).isEqualByComparingTo("6");}

    @Test void replacementCountsOtherAllocationsWithoutDoubleCountingItself() {
        insertRush(4);insertRush(3);
        var guard=new OrderLineAllocationGuard(db);
        Long first=db.queryForObject("SELECT MIN(plan_item_id) FROM production_plan_item",Long.class);
        guard.requireReplacementCapacity(11L,first,BigDecimal.valueOf(7));
        assertThatThrownBy(()->guard.requireReplacementCapacity(11L,first,BigDecimal.valueOf(8))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->guard.requireReplacementCapacity(11L,999L,BigDecimal.ONE)).isInstanceOf(BusinessException.class);
    }

    @Test void concurrentUrgentAndOrdinaryWritersShareOrderLock() throws Exception {
        var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        var firstHasLock=new CountDownLatch(1);var releaseFirst=new CountDownLatch(1);var ordinaryStarted=new CountDownLatch(1);
        var executor=Executors.newFixedThreadPool(2);
        try {
            var urgent=executor.submit(()->tx.execute(status->{
                new OrderLineAllocationGuard(db).lockOrderLine(11L);
                firstHasLock.countDown();
                try {if(!releaseFirst.await(5,TimeUnit.SECONDS))throw new AssertionError("release timeout");}
                catch(InterruptedException ex){Thread.currentThread().interrupt();throw new AssertionError(ex);}
                insertRush(10);return true;
            }));
            assertThat(firstHasLock.await(5,TimeUnit.SECONDS)).isTrue();
            var ordinary=executor.submit(()->tx.execute(status->{ordinaryStarted.countDown();manual(10);return true;}));
            assertThat(ordinaryStarted.await(5,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->ordinary.get(150,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            releaseFirst.countDown();assertThat(urgent.get(10,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->ordinary.get(10,TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).hasCauseInstanceOf(BusinessException.class);
            assertThat(allocated()).isEqualByComparingTo("10");
        } finally {releaseFirst.countDown();executor.shutdownNow();}
    }
}
