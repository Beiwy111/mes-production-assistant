package com.upc.computer.modules.dispatch;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static com.upc.computer.modules.dispatch.DispatchExceptionStore.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DispatchExceptionServiceTest {
    private final DispatchExceptionStore store = mock(DispatchExceptionStore.class);
    private final DispatchExceptionService service = new DispatchExceptionService(store, mock(DispatchExceptionAudit.class),
            null, null, null, null, new ObjectMapper().findAndRegisterModules(), 2, 30);
    private final LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));

    private Task task(long id, long person, long machine, String status, LocalDateTime assigned, int recorded, int reported) {
        return new Task(id, "DT-" + id, id, "WO-" + id, "PRODUCING", "PLAN", 1L, "主板装配", "主板线",
                person, "user" + person, "操作员", machine, "EQ-" + machine, "主板线", "IDLE", BigDecimal.TEN,
                BigDecimal.valueOf(recorded), BigDecimal.valueOf(reported), reported > 0 ? 1 : 0, status,
                assigned, "ASSIGNED".equals(status) ? null : now, now, 0);
    }

    @SuppressWarnings("unchecked")
    private List<DispatchExceptionService.Row> list(Task... tasks) {
        when(store.openTasks()).thenReturn(List.of(tasks));
        return (List<DispatchExceptionService.Row>) service.list().get("rows");
    }

    @Test void queueCountsPendingTasksByEitherResourceAndKeepsTheWaitClockSeparate() {
        var rows = list(task(1,1,8,"ASSIGNED",null,0,0),task(2,2,8,"ASSIGNED",now.minusMinutes(45),0,0),
                task(3,2,9,"ACCEPTED",now.minusDays(1),2,2));
        assertEquals(2,rows.size());
        assertNull(rows.get(0).waitedMinutes());
        assertEquals(List.of("BACKLOG"),rows.get(0).issues().stream().map(DispatchExceptionService.Incident::code).toList());
        assertEquals(List.of("BACKLOG","OVERDUE"),rows.get(1).issues().stream().map(DispatchExceptionService.Incident::code).toList());
    }

    @Test void alarmWithEquipmentFollowsTheMachineAndAlarmWithoutEquipmentFollowsOnlyItsNamedTask() {
        var task = task(11,1,8,"PRODUCING",now,3,3);
        var machineAlarm = new Alarm("A",12L,8L,"OPEN","故障");
        var dispatchAlarm = new Alarm("B",11L,null,"RECEIVED","待核实");
        when(store.openAlarms()).thenReturn(List.of(machineAlarm,dispatchAlarm,
                new Alarm("C",11L,7L,"OPEN","来自原设备"),new Alarm("D",12L,null,"OPEN","其他派工")));
        var row = list(task).get(0);
        assertEquals(List.of(machineAlarm,dispatchAlarm),row.alarms());
        assertEquals(new BigDecimal("7"),row.remaining());
        assertTrue(row.canAdjust());
        when(store.openAlarms()).thenReturn(List.of(machineAlarm));
        assertNotEquals(row.version(),list(task).get(0).version());
    }

    @Test void quantityMismatchAllowsFollowingUpButPreventsAnAdjustment() {
        var row = list(task(1,1,8,"ASSIGNED",now.minusHours(1),5,3)).get(0);
        assertFalse(row.quantitiesMatch());
        assertFalse(row.canAdjust());
        assertTrue(row.canRemind());
        assertEquals(7,row.remaining().intValueExact());
        assertTrue(list(task(2,1,8,"ASSIGNED",now.minusHours(1),10,10)).isEmpty());
    }
}
