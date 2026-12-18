package com.upc.computer.modules.replication;
import com.upc.computer.modules.replication.TrainingDataSources.ReadRoute;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.*;
import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.util.function.BooleanSupplier;
@Aspect @Order(-100)
public class ReadReplicaAspect {
    private final PlatformTransactionManager manager;private final BooleanSupplier healthy;
    public ReadReplicaAspect(PlatformTransactionManager manager,BooleanSupplier healthy){this.manager=manager;this.healthy=healthy;}
    @Around(value="@annotation(policy)", argNames="invocation,policy")
    public Object read(ProceedingJoinPoint invocation, ReadReplica policy) throws Throwable {
        if (TransactionSynchronizationManager.isActualTransactionActive()) return invocation.proceed();
        if (!healthy.getAsBoolean()) return execute(invocation, policy, "primary");
        try {
            return execute(invocation, policy, "replica");
        } catch (Exception failure) {
            if (!policy.retryOnDisconnect() || !connectionLost(failure)) throw failure;
            return execute(invocation, policy, "primary");
        }
    }

    private Object execute(ProceedingJoinPoint invocation, ReadReplica policy, String route) throws Throwable {
        try (var ignored = ReadRoute.use(route)) {
            var tx = new TransactionTemplate(manager);
            tx.setReadOnly(true);
            tx.setIsolationLevel(policy.isolation().value());
            try {
                return tx.execute(status -> {
                    try { return invocation.proceed(); }
                    catch (Throwable failure) { throw new InvocationFailure(failure); }
                });
            } catch (InvocationFailure failure) {
                throw failure.getCause();
            }
        }
    }

    private static boolean connectionLost(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLTransientConnectionException || cause instanceof SQLRecoverableException) return true;
            if (cause instanceof SQLException sql && sql.getSQLState() != null && sql.getSQLState().startsWith("08")) return true;
        }
        return false;
    }
    private static class InvocationFailure extends RuntimeException{InvocationFailure(Throwable cause){super(cause);}}
}
