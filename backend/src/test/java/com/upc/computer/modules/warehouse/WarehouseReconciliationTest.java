package com.upc.computer.modules.warehouse;

import com.upc.computer.modules.planning.PlanRescheduleData;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class WarehouseReconciliationTest {
    private static final LocalDate DAY = LocalDate.of(2026,12,6);
    private static BigDecimal qty(long value){return BigDecimal.valueOf(value);}

    @Test void availableStockIsConsumedOnceByIssuedWorkThenPlanDate() {
        var issued = new WarehouseMaterialImpact.Demand("P2","W2",2L,DAY.plusDays(2),qty(5),"领料",true,false);
        var planned = new WarehouseMaterialImpact.Demand("P1",null,1L,DAY,qty(10),"BOM",false,false);
        var draft = new WarehouseMaterialImpact.Demand("P0",null,3L,DAY.minusDays(1),qty(4),"草稿",false,true);
        var rows = WarehouseMaterialImpact.allocate(qty(11),List.of(draft,planned,issued));
        assertEquals(issued,rows.get(0).source());
        assertEquals(qty(0),rows.get(0).shortage());
        assertEquals(qty(6),rows.get(1).availableBefore());
        assertEquals(qty(4),rows.get(1).shortage());
        assertEquals(draft,rows.get(2).source());
        assertEquals(qty(10),WarehouseMaterialImpact.allocate(qty(0),List.of(planned)).get(0).shortage());
    }

    @Test void bomUsesEffectiveVersionLossAndOnlyPositiveRemainingQuantity() {
        var current = new PlanRescheduleData.Usage(5,qty(2),new BigDecimal("0.05"),DAY,DAY);
        var expired = new PlanRescheduleData.Usage(5,qty(30),qty(0),null,DAY.minusDays(1));
        var all = List.of(current,expired);
        assertEquals(qty(7),WarehouseMaterialImpact.bomDemand(all,5,DAY,qty(3)));
        assertEquals(qty(0),WarehouseMaterialImpact.bomDemand(all,6,DAY,qty(3)));
        assertEquals(qty(0),WarehouseMaterialImpact.bomDemand(all,5,DAY,qty(-3)));
    }
}
