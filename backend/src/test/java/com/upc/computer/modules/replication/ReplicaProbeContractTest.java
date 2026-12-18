package com.upc.computer.modules.replication;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.dao.DataAccessResourceFailureException;
import javax.sql.DataSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReplicaProbeContractTest {
    private final JdbcTemplate primary = mock(JdbcTemplate.class), replica = mock(JdbcTemplate.class);
    private ReplicaHealth fence() {
        var result = new ReplicaHealth(mock(DataSource.class), mock(DataSource.class));
        ReflectionTestUtils.setField(result, "primary", primary);
        ReflectionTestUtils.setField(result, "replica", replica);
        when(primary.queryForObject("SELECT @@GLOBAL.gtid_executed", String.class)).thenReturn("required-gtid");
        return result;
    }
    @Test void subsetOneMeansCaughtUpAndZeroMeansLagging() {
        var fence = fence();
        when(replica.queryForObject("SELECT GTID_SUBSET(?, @@GLOBAL.gtid_executed)", Integer.class, "required-gtid")).thenReturn(1, 0);
        assertThat(fence.getAsBoolean()).isTrue();
        assertThat(fence.lastHealthy()).isTrue();
        assertThat(fence.inspect().state()).isEqualTo("LAGGING");
        assertThat(fence.lastHealthy()).isFalse();
    }
    @Test void unavailableReplicaFallsBackAndHasADiagnosticState() {
        var fence = fence();
        when(replica.queryForObject("SELECT GTID_SUBSET(?, @@GLOBAL.gtid_executed)", Integer.class, "required-gtid"))
                .thenThrow(new DataAccessResourceFailureException("unavailable"));
        assertThat(fence.getAsBoolean()).isFalse();
        assertThat(fence.inspect().state()).isEqualTo("UNREACHABLE");
    }
    @Test void unknownPrimaryNeverProbesOrAuthorizesReplica() {
        var fence = fence();
        when(primary.queryForObject("SELECT @@GLOBAL.gtid_executed", String.class)).thenThrow(new DataAccessResourceFailureException("unavailable"));
        assertThat(fence.inspect().state()).isEqualTo("SOURCE_UNKNOWN");
        assertThat(fence.getAsBoolean()).isFalse();
        verifyNoInteractions(replica);
    }
    @Test void missingSubsetResultNeverMeansHealthy() {
        var fence = fence();
        assertThat(fence.inspect().state()).isEqualTo("GTID_UNKNOWN");
        assertThat(fence.getAsBoolean()).isFalse();
    }
}
