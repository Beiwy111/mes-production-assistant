package com.upc.computer.modules.production;

import com.upc.computer.common.BusinessException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static com.upc.computer.modules.production.OperatorProductionTime.*;

class OperatorProductionTimeTest {
    private final LocalDateTime start=LocalDateTime.of(2026,12,6,9,0);
    private Span minutes(long from,long to){return new Span(start.plusMinutes(from),start.plusMinutes(to));}

    @Test void sixtyMinutesMinusFifteenIsThreeQuartersOfAnHour() {
        long seconds=netSeconds(start,start.plusHours(1),List.of(minutes(20,35)));
        assertEquals(2700,seconds);
        assertEquals(new BigDecimal("0.75"),new Timing(start,start.plusHours(1),seconds).hours());
    }
    @Test void priorReportsAndStopsDeductOverlappingTimeOnlyOnce() {
        assertEquals(25*60,netSeconds(start,start.plusHours(1),List.of(minutes(20,35),minutes(-10,25),minutes(70,80))));
    }
    @Test void boundariesCrossingMidnightDoNotLoseSeconds() {
        LocalDateTime night=start.withHour(23).withMinute(55);
        assertEquals(420,netSeconds(night,night.plusMinutes(10),List.of(new Span(night.plusMinutes(4),night.plusMinutes(7)))));
        assertEquals(0,netSeconds(start,start,List.of()));
        assertEquals(0,netSeconds(start,start.plusMinutes(2),List.of(minutes(-1,3))));
    }
    @Test void malformedDatesCannotBeConvertedIntoProductiveTime() {
        assertNull(inputTime(""));
        assertEquals(start,inputTime("2026-12-06 09:00:00"));
        assertThrows(BusinessException.class,()->inputTime("2026-02-30 09:00:00"));
    }
}
