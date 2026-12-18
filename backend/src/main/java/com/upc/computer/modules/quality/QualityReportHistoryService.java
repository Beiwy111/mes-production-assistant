package com.upc.computer.modules.quality;

import com.upc.computer.service.QualityService;

import com.upc.computer.common.BusinessException;
import com.upc.computer.modules.replication.ReadReplica;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The print page reads saved inspection facts. Report generation stays in the quality workflow. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class QualityReportHistoryService {
    private static final Set<String> CATEGORIES = Set.of("RAW_MATERIAL", "SEMI_FINISHED", "FINISHED_PRODUCT");
    private final QualityService quality;
    private final JdbcTemplate db;
    private final boolean measureServer;

    public QualityReportHistoryService(QualityService quality, JdbcTemplate db,
            @Value("${mes.training.datasource.enabled:false}") boolean measureServer) {
        this.quality = quality;
        this.db = db;
        this.measureServer = measureServer;
    }

    public record Catalog(List<Map<String,Object>> inspections, List<Map<String,Object>> nonconformities) {}
    public record Read<T>(T data, Long serverId) {}

    @ReadReplica(retryOnDisconnect = true, isolation = Isolation.REPEATABLE_READ)
    public Read<Catalog> catalog(String category) {
        validateCategory(category);
        return receipt(new Catalog(quality.listHistoricalInspectionViews(category),
                                   quality.listCompletedNonconformingViews(category)));
    }

    @ReadReplica(retryOnDisconnect = true, isolation = Isolation.REPEATABLE_READ)
    public Read<Map<String,Object>> inspection(String category, long id) {
        validateCategory(category);
        return receipt(quality.getHistoricalInspectionDetail(category, id));
    }

    private static void validateCategory(String category) {
        if (category == null || !CATEGORIES.contains(category)) throw new BusinessException(400, "检验类别无效");
    }

    private <T> Read<T> receipt(T data) {
        // Both the MyBatis projections and this diagnostic use the same transaction-bound connection.
        Long serverId = measureServer ? db.queryForObject("SELECT @@server_id", Long.class) : null;
        return new Read<>(data, serverId);
    }
}
