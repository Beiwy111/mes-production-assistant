package com.upc.computer.modules.planning;

import static com.upc.computer.modules.planning.PlanRescheduleData.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

class PlanRescheduleEngineTest {
    private static final LocalDate MON=LocalDate.of(2027,2,1);
    private static final BigDecimal TEN=BigDecimal.TEN;
    private final Map<Long,Plan> plans=new LinkedHashMap<>();
    private final Map<Long,Line> lines=new LinkedHashMap<>();
    private final Book book=new Book(plans,lines);
    private Line line(long id,long order,BigDecimal qty){
        var l=new Line(id,order,"CO"+order,"APPROVED","PENDING",10,"显示器",qty,MON.plusDays(2));
        lines.put(id,l);return l;
    }
    private Plan plan(long id,Line l,int day,String resource,boolean issued){
        LocalDate d=MON.plusDays(day);
        var item=new Item(id,l.id(),10,TEN,BigDecimal.ZERO,d,d,"PENDING");
        var slot=new Slot(1L,1,"装配",1L,resource,"车间",d.atTime(8,0),d.atTime(18,0),BigDecimal.ONE);
        var p=new Plan(id,"PP"+id,"V1","DRAFT",d,d,issued,List.of(item),List.of(slot));
        plans.put(id,p);return p;
    }
    private PlanRescheduleEngine outage(LocalDate recovered) {
        var e=new PlanRescheduleEngine(book,new PlanRescheduleService.Scenario("EQUIPMENT",MON,recovered,null,null,"A",null));
        e.outage(new Machine(1,"A","装配 A","装配","车间","FAULT"));e.schedule();return e;
    }

    @Test void delayedBatchPushesOnlyOverlappingResourcesAndPreservesLastBatchDate() {
        var a=line(1,1,TEN);var b=line(2,2,TEN.multiply(BigDecimal.valueOf(2)));
        plan(1,a,0,"A",false);plan(2,b,2,"A",false);plan(3,b,7,"B",false);
        plan(4,line(3,3,TEN),2,"C",false);
        var e=outage(MON.plusDays(2));
        assertEquals(Set.of(1L,2L),e.changes.keySet());
        assertEquals(MON.plusDays(3),e.changes.get(2L).newEnd());
        assertEquals(MON.plusDays(7),e.orders().get(1).newReady());
        assertTrue(e.blockers.isEmpty());
    }

    @Test void unknownRecoveryAndPartialOrderHaveNoPromisedWholeOrderDate() {
        var first=line(1,1,TEN);line(2,1,TEN);
        plan(1,first,0,"A",false);
        var pending=outage(null);
        assertFalse(pending.blockers.isEmpty());assertNull(pending.orders().get(0).newReady());
        var e=outage(MON.plusDays(1));
        assertNull(e.orders().get(0).newReady());
        assertEquals(MON.plusDays(1),e.orders().get(0).lines().get(0).newReady());
        assertEquals(TEN,e.orders().get(0).lines().get(1).uncovered());
    }

    @Test void issuedOrderIsProtectedEvenIfPlanIsStillDraft() {
        plan(1,line(1,1,TEN),0,"A",true);
        var e=outage(MON.plusDays(1));
        assertFalse(e.blockers.isEmpty());assertNull(e.changes.get(1L).shiftDays());
    }

    @Test void urgentLineChoosesFreeEquivalentMachineBeforeDisplacingAnotherOrder() {
        plan(1,line(1,1,TEN),0,"A",false);
        var urgent=line(2,2,TEN);
        var e=new PlanRescheduleEngine(book,new PlanRescheduleService.Scenario("URGENT",MON,null,null,null,null,2L));
        e.insert(urgent,TEN,List.of(new Step(1,1,"装配","装配",BigDecimal.ONE)),
                List.of(new Machine(1,"A","A","装配","车间","IDLE"),new Machine(2,"B","B","装配","车间","IDLE")),
                List.of(new Need(1,"面板","片",TEN,TEN)));
        e.schedule();
        assertEquals("B",e.rush.slots().get(0).machine());assertTrue(e.changes.isEmpty());
        assertNull(e.orders().get(0).oldReady());assertEquals(MON,e.orders().get(0).newReady());
    }

    @Test void urgentStockAllocatedOnceAlsoFindsOrdersOnOtherEquipment() {
        plan(1,line(1,1,TEN),1,"B",false);
        var urgent=line(2,2,TEN);
        var e=new PlanRescheduleEngine(book,new PlanRescheduleService.Scenario("URGENT",MON,null,null,null,null,2L));
        var m=new Need(1,"面板","片",TEN,TEN);
        e.insert(urgent,TEN,List.of(new Step(1,1,"装配","装配",BigDecimal.ONE)),
                List.of(new Machine(1,"A","A","装配","车间","IDLE")),List.of(m));
        e.checkDisplacedStock(m,List.of(new Usage(10,BigDecimal.ONE,BigDecimal.ZERO,null,null)));
        e.schedule();assertFalse(e.blockers.isEmpty());assertNull(e.changes.get(1L).newEnd());
    }
}
