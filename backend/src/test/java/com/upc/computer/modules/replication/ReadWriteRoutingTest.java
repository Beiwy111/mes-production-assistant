package com.upc.computer.modules.replication;
import com.upc.computer.modules.replication.TrainingDataSources.ReadRoute;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.sql.Connection;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class ReadWriteRoutingTest {
    @Test void nestedRouteFailureRestoresThePreviousScope() {
        assertThat(ReadRoute.current()).isEqualTo("primary");
        try (var outer = ReadRoute.use("replica")) {
            assertThatThrownBy(() -> {
                try (var inner = ReadRoute.use("primary")) {
                    assertThat(ReadRoute.current()).isEqualTo("primary");
                    throw new IllegalStateException("test failure");
                }
            }).isInstanceOf(IllegalStateException.class);
            assertThat(ReadRoute.current()).isEqualTo("replica");
        }
        assertThat(ReadRoute.current()).isEqualTo("primary");
    }

    static class Report {
        final java.util.List<String> attempts = new java.util.ArrayList<>();
        @ReadReplica(retryOnDisconnect = true)
        public String read(String sqlState) throws java.sql.SQLException {
            attempts.add(ReadRoute.current());
            if (ReadRoute.current().equals("replica")) throw new java.sql.SQLException("test", sqlState);
            return ReadRoute.current();
        }
    }

    @Test void reportRetriesOnlyAConnectionFailureAfterEndingTheReplicaTransaction() throws Exception {
        DataSource data = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        when(data.getConnection()).thenReturn(connection);
        when(connection.getAutoCommit()).thenReturn(true);
        var target = new Report();
        var proxy = new AspectJProxyFactory(target);
        proxy.addAspect(new ReadReplicaAspect(new DataSourceTransactionManager(data), () -> true));
        Report report = proxy.getProxy();
        assertThat(report.read("08S01")).isEqualTo("primary");
        assertThat(target.attempts).containsExactly("replica", "primary");
        var order = inOrder(connection);
        order.verify(connection).rollback();
        order.verify(connection).commit();
        target.attempts.clear();
        assertThatThrownBy(() -> report.read("42000")).isInstanceOf(java.sql.SQLException.class);
        assertThat(target.attempts).containsExactly("replica");
        assertThat(ReadRoute.current()).isEqualTo("primary");
    }
    static class History {
        @ReadReplica public String read(){return ReadRoute.current();}
        @ReadReplica public String failed(){throw new IllegalStateException("fixture");}
        @ReadReplica public String async()throws Exception{return java.util.concurrent.CompletableFuture.supplyAsync(ReadRoute::current).get();}
    }
    @Test void explicitHistoryUsesReplicaButWriteTransactionAndAsyncStayPrimary()throws Exception{
        DataSource data=mock(DataSource.class);Connection connection=mock(Connection.class);when(data.getConnection()).thenReturn(connection);when(connection.getAutoCommit()).thenReturn(true);
        var tx=new DataSourceTransactionManager(data);var factory=new AspectJProxyFactory(new History());factory.addAspect(new ReadReplicaAspect(tx,()->true));History history=factory.getProxy();
        assertThat(history.read()).isEqualTo("replica");assertThat(ReadRoute.current()).isEqualTo("primary");
        String nested=new TransactionTemplate(tx).execute(s->history.read());assertThat(nested).isEqualTo("primary");
        assertThat(history.async()).isEqualTo("primary");
        assertThatThrownBy(history::failed).isInstanceOf(IllegalStateException.class);assertThat(ReadRoute.current()).isEqualTo("primary");
    }
    @Test void unhealthyReplicaFallsBackBeforeOpeningReadTransaction()throws Exception{
        DataSource data=mock(DataSource.class);Connection connection=mock(Connection.class);when(data.getConnection()).thenReturn(connection);when(connection.getAutoCommit()).thenReturn(true);
        var factory=new AspectJProxyFactory(new History());factory.addAspect(new ReadReplicaAspect(new DataSourceTransactionManager(data),()->false));History history=factory.getProxy();assertThat(history.read()).isEqualTo("primary");
    }
}
