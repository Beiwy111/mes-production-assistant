package com.upc.computer.service;

import com.upc.computer.modules.planning.OrderLineAllocationGuard;

import com.upc.computer.common.BusinessException;
import com.upc.computer.entity.*;
import com.upc.computer.mapper.*;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowPlanAllocationGuardTest {
    MesWorkflowService workflow;
    OrderLineAllocationGuard guard;
    ProductionPlanMapper plans;
    ProductionPlanItemMapper items;
    @BeforeEach void setup() {
        workflow=new MesWorkflowService(); guard=mock(OrderLineAllocationGuard.class);
        try { ReflectionTestUtils.setField(workflow,"allocationGuard",guard); }
        catch(IllegalArgumentException absentOnBaseline) { }
        var orders=mock(CustomerOrderMapper.class);var order=new CustomerOrder();
        order.setOrderId(1L);order.setOrderNo("CO1");order.setAuditStatus("PLAN_PENDING");
        when(orders.customerOrderList()).thenReturn(new ArrayList<>(List.of(order)));
        var lines=mock(CustomerOrderItemMapper.class);var line=new CustomerOrderItem();
        line.setOrderItemId(11L);line.setOrderId(1L);line.setMaterialId(7L);line.setQuantity(BigDecimal.TEN);
        when(lines.orderItemList()).thenReturn(new ArrayList<>(List.of(line)));
        plans=mock(ProductionPlanMapper.class);items=mock(ProductionPlanItemMapper.class);
        ReflectionTestUtils.setField(workflow,"customerOrderMapper",orders);
        ReflectionTestUtils.setField(workflow,"customerOrderItemMapper",lines);
        ReflectionTestUtils.setField(workflow,"productionPlanMapper",plans);
        ReflectionTestUtils.setField(workflow,"productionPlanItemMapper",items);
        ReflectionTestUtils.setField(workflow,"userMapper",mock(UserMapper.class));
        var runtime=mock(MesRuntimeStore.class);when(runtime.load()).thenReturn(new MesRuntimeStore.MesRuntimeState());
        ReflectionTestUtils.setField(workflow,"mesRuntimeStore",runtime);
    }
    @Test void legacyCreateRejectsCapacityBeforeWritingAnyHeader() {
        doThrow(new BusinessException(409,"remaining demand")).when(guard).requireCapacity(eq(11L),any());
        assertThatThrownBy(()->ReflectionTestUtils.invokeMethod(workflow,"createPlan",Map.of("orderId","CO1","plannedQty",10),"admin","planner"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("remaining demand");
        verify(plans,never()).insertPlan(any());verify(items,never()).insertPlanItem(any());
    }
    @Test void legacyCreateUsesTheActualOrderLineAndRequestedQuantity() {
        ReflectionTestUtils.invokeMethod(workflow,"createPlan",Map.of("orderId","CO1","plannedQty",6),"admin","planner");
        verify(guard).lockOrders(List.of("CO1"));verify(guard).requireCapacity(11L,BigDecimal.valueOf(6));
    }
    private void editablePlan() {
        var plan=new ProductionPlan();plan.setPlanId(2L);plan.setPlanNo("PP1");plan.setSourceOrderId(1L);plan.setPlanStatus("DRAFT");
        when(plans.planList()).thenReturn(new ArrayList<>(List.of(plan)));
        var item=new ProductionPlanItem();item.setPlanItemId(21L);item.setPlanId(2L);item.setOrderItemId(11L);item.setPlannedQuantity(BigDecimal.valueOf(4));
        when(items.planItemList()).thenReturn(new ArrayList<>(List.of(item)));
    }
    @Test void legacyEditRejectsExcessBeforeWritingAnyPlan() {
        editablePlan();
        doThrow(new BusinessException(409,"remaining demand")).when(guard).requireReplacementCapacity(eq(11L),eq(21L),any());
        assertThatThrownBy(()->ReflectionTestUtils.invokeMethod(workflow,"updatePlan",Map.of("planId","PP1","plannedQty",11),"admin","planner"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("remaining demand");
        verify(plans,never()).updatePlan(any());verify(items,never()).updatePlanItem(any());
    }
    @Test void legacyEditUsesReplacementCapacityForItsOwnPlanItem() {
        editablePlan();
        ReflectionTestUtils.invokeMethod(workflow,"updatePlan",Map.of("planId","PP1","plannedQty",6),"admin","planner");
        verify(guard).lockOrderLine(11L);verify(guard).requireReplacementCapacity(11L,21L,BigDecimal.valueOf(6));
    }
}
