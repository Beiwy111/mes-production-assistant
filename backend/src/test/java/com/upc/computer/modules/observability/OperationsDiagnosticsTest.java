package com.upc.computer.modules.observability;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.upc.computer.common.BusinessException;
import com.upc.computer.modules.cache.ReferenceCacheBackend;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationsDiagnosticsTest {
    private final TrainingOperations admin = mock(TrainingOperations.class);
    private final ObjectProvider<RabbitTemplate> rabbit = mock();
    private final ObjectProvider<ReferenceCacheBackend> cache = mock();
    private final JdbcTemplate db = mock();
    private final OperationsDiagnostics probes = new OperationsDiagnostics(admin, rabbit, cache, db);

    @Test void bothProbesRequireAdministratorBeforeAnyAccess() {
        doThrow(new BusinessException(403, "denied")).when(admin).requireAdmin();
        assertThatThrownBy(probes::queueProbe).isInstanceOf(BusinessException.class);
        assertThatThrownBy(probes::cacheProbe).isInstanceOf(BusinessException.class);
        verifyNoInteractions(rabbit, cache, db);
    }

    @Test void noDeliveryMustNotBeAcknowledgedAndQueueIsDeleted() throws Exception {
        Channel channel = mock();
        AMQP.Queue.DeclareOk declared = mock();
        when(channel.queueDeclare(eq(""), eq(false), eq(true), eq(true), anyMap())).thenReturn(declared);
        when(declared.getQueue()).thenReturn("temporary");
        when(channel.waitForConfirms(2500)).thenReturn(true);
        assertThatThrownBy(() -> OperationsDiagnostics.roundTrip(channel)).isInstanceOf(IOException.class);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        verify(channel).queueDelete("temporary");
    }

    @Test void aHitUsesTheStoredValueWithoutASecondDatabaseRead() throws IOException {
        ReferenceCacheBackend store = mock();
        when(cache.getIfAvailable()).thenReturn(store);
        when(store.get(startsWith("mes:monitor:routes:"))).thenReturn(null, "12".getBytes(StandardCharsets.US_ASCII));
        when(db.queryForObject(anyString(), eq(Long.class))).thenReturn(12L);
        var result = probes.cacheProbe().getData();
        assertThat(result.first()).isEqualTo(new OperationsDiagnostics.CacheRead(false,12));
        assertThat(result.second()).isEqualTo(new OperationsDiagnostics.CacheRead(true,12));
        verify(db).queryForObject(anyString(), eq(Long.class));
        verify(store).delete(startsWith("mes:monitor:routes:"));
    }

    @Test void evictionOrUnavailableCacheCannotBeShownAsAHit() throws IOException {
        ReferenceCacheBackend store = mock();
        when(cache.getIfAvailable()).thenReturn(store);
        when(db.queryForObject(anyString(), eq(Long.class))).thenReturn(9L,10L);
        assertThat(probes.cacheProbe().getData().second()).isEqualTo(new OperationsDiagnostics.CacheRead(false,10));
        when(store.get(anyString())).thenThrow(new IOException());
        assertThatThrownBy(probes::cacheProbe).isInstanceOf(BusinessException.class);
        verify(store, times(2)).delete(startsWith("mes:monitor:routes:"));
    }
}
