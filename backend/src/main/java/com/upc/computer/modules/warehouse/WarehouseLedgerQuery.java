package com.upc.computer.modules.warehouse;

import com.upc.computer.modules.replication.ReadReplica;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@Service
public class WarehouseLedgerQuery {
    private final WarehouseBarcodeService warehouse;
    private final JdbcTemplate db;
    private final boolean measureServer;

    public WarehouseLedgerQuery(WarehouseBarcodeService warehouse, JdbcTemplate db,
            @Value("${mes.training.datasource.enabled:false}") boolean measureServer) {
        this.warehouse = warehouse;
        this.db = db;
        this.measureServer = measureServer;
    }

    public record PostedLedger(List<Map<String, Object>> rows, Long serverId) {}

    @ReadReplica(retryOnDisconnect = true, isolation = Isolation.REPEATABLE_READ)
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PostedLedger readPostedTransactions() {
        var rows = warehouse.transactionList();
        // Sample the connection that read the ledger and its slot labels, even for an empty ledger.
        Long serverId = measureServer ? db.queryForObject("SELECT @@server_id", Long.class) : null;
        return new PostedLedger(rows, serverId);
    }
}
