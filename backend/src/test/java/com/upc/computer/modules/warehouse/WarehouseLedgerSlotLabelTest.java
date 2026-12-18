package com.upc.computer.modules.warehouse;

import com.upc.computer.service.WarehouseSlotService;

import com.upc.computer.mapper.WarehouseLocationMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WarehouseLedgerSlotLabelTest {
    private final WarehouseLocationMapper mapper = mock(WarehouseLocationMapper.class);
    private final WarehouseSlotService slots = new WarehouseSlotService();

    WarehouseLedgerSlotLabelTest() {
        ReflectionTestUtils.setField(slots, "warehouseLocationMapper", mapper);
    }

    @Test
    void preservesOldLedgerLocationWhenTheOptionalDirectoryIsMissing() {
        when(mapper.getLedgerSlotLabel("OLD")).thenThrow(new BadSqlGrammarException(
                "ledger label", "select from warehouse_location_slot", new SQLException("missing table", "42S02")));
        when(mapper.getLedgerSlotLabel("unknown")).thenReturn(null);
        assertThat(slots.formatLedgerSlotLabel("OLD")).isEqualTo("OLD");
        assertThat(slots.formatLedgerSlotLabel("unknown")).isEqualTo("unknown");
        assertThat(slots.formatLedgerSlotLabel(null)).isEqualTo("—");
    }

    @Test
    void propagatesLostConnectionsSoTheWholeLedgerCanRetryOnPrimary() {
        var lost = new DataAccessResourceFailureException("reading warehouse_location_slot",
                new SQLException("connection lost", "08S01"));
        when(mapper.getLedgerSlotLabel("FG-A")).thenThrow(lost);
        assertThatThrownBy(() -> slots.formatLedgerSlotLabel("FG-A")).isSameAs(lost);
    }
}
