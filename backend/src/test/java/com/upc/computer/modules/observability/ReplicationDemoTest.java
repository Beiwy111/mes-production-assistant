package com.upc.computer.modules.observability;

import com.upc.computer.common.BusinessException;
import com.upc.computer.modules.replication.ReplicaHealth;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ReplicationDemoTest {
    private final TrainingOperations access = mock(TrainingOperations.class);
    private final DataSource primary = mock(DataSource.class);
    private final DataSource replica = mock(DataSource.class);
    private final ReplicationDemo controller = new ReplicationDemo(access, primary, replica, mock(ReplicaHealth.class));
    private final ReplicationDemo.Edit edit = new ReplicationDemo.Edit("a".repeat(32), "b".repeat(32), 10, 20);

    @Test void checksAdminBeforeTouchingEitherPool() {
        doThrow(new BusinessException(403, "denied")).when(access).requireAdmin();
        assertThatThrownBy(() -> controller.write(10)).hasMessage("denied");
        assertThatThrownBy(() -> controller.update(edit)).hasMessage("denied");
        assertThatThrownBy(() -> controller.delete(edit)).hasMessage("denied");
        assertThatThrownBy(() -> controller.read(edit.probeId())).hasMessage("denied");
        assertThatThrownBy(() -> controller.compare("")).isInstanceOf(BusinessException.class);
        verifyNoInteractions(primary, replica);
    }

    @Test void invalidTokenDoesNotQueryEitherPool() {
        assertThatThrownBy(() -> controller.compare("invalid")).isInstanceOf(BusinessException.class);
        verifyNoInteractions(primary, replica);
    }

    @Test void neverRetriesFailedInsertOnReplica() throws Exception {
        when(primary.getConnection()).thenThrow(new java.sql.SQLException("offline"));
        assertThatThrownBy(() -> controller.write(10)).isInstanceOf(BusinessException.class);
        verify(primary).getConnection();
        verifyNoInteractions(replica);
    }

    @Test void rejectsOutOfRangeValuesAndMissingEditKey() {
        assertThatThrownBy(() -> controller.write(0)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.update(new ReplicationDemo.Edit(edit.probeId(), edit.editKey(), 10, 10000)))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.delete(new ReplicationDemo.Edit(edit.probeId(), null, 10, null)))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(primary, replica);
    }

    @Test void readDoesNotFallBackToPrimary() throws Exception {
        when(replica.getConnection()).thenThrow(new java.sql.SQLException("offline"));
        assertThatThrownBy(() -> controller.read(edit.probeId())).isInstanceOf(BusinessException.class);
        verifyNoInteractions(primary);
    }
}
