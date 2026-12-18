package com.upc.computer.modules.warehouse;

import com.upc.computer.common.BusinessException;
import com.upc.computer.modules.cluster.InternalHttp;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.InetSocketAddress;
import java.util.Map;

import static com.upc.computer.modules.cluster.InternalHttp.JSON;

/** Standalone process. Only the three reconciliation reads are exported. */
public final class InventoryQueryMain {
    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        var config = new HikariConfig();
        config.setJdbcUrl(env.get("INVENTORY_JDBC_URL"));
        config.setUsername(env.get("INVENTORY_DB_USER"));
        config.setPassword(env.get("INVENTORY_DB_PASSWORD"));
        config.setReadOnly(true);
        config.setMaximumPoolSize(4);
        config.setConnectionTimeout(1500);
        var pool = new HikariDataSource(config);
        var db = new NamedParameterJdbcTemplate(pool);
        var query = new WarehouseReconciliation(db, JSON);
        var snapshot = new TransactionTemplate(new DataSourceTransactionManager(pool));
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
        snapshot.setTimeout(4);
        var address = new InetSocketAddress(env.getOrDefault("SERVICE_BIND", "127.0.0.1"), 8096);
        var server = new InternalHttp.Server(address, env.get("INVENTORY_TOKEN"), 16384, 4, (path, data) -> {
            if ("/health".equals(path)) {
                db.queryForList("SELECT 1 FROM mes_wh_ledger LIMIT 0", Map.of());
                return "ready";
            }
            return switch (path) {
                case "/list" -> {
                    var filter = JSON.readValue(data, WarehouseReconciliation.Filter.class);
                    yield snapshot.execute(status -> query.list(filter));
                }
                case "/detail" -> {
                    var inspect = JSON.readValue(data, WarehouseReconciliation.Inspect.class);
                    yield snapshot.execute(status -> query.detail(inspect));
                }
                case "/options" -> snapshot.execute(status -> query.options());
                default -> throw new BusinessException(404, "Unknown inventory operation");
            };
        });
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.close();
            pool.close();
        }));
    }
}
