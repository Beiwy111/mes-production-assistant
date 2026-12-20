package com.upc.computer.modules.observability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Only log controlled labels, timings, counts and correlation IDs. No request bodies or credentials. */
public final class TeachingLog {
    private TeachingLog() {}
    public static final Logger LOG = LoggerFactory.getLogger("com.upc.computer.training");

    static void request(String path, String instance, int status, long start, boolean redis, boolean forced) {
        String action = switch(path) {
            case "/training/health" -> "健康检查";
            case "/training/history/inventory" -> "库存流水";
            case "/training/history/quality" -> "质检历史";
            case "/training/history/production" -> "生产报工";
            case "/training/operations/history" -> "运行监控·性能采样";
            case "/training/operations/logs" -> "Log4j2 日志检索";
            case "/training/operations/alerts" -> "运维告警";
            case "/training/operations/replication-demo" -> "主从验证";
            case "/training/operations/replication-demo/read" -> "从库查询";
            case "/training/operations/replication-demo/update" -> "主库修改";
            case "/training/operations/replication-demo/delete" -> "主库删除";
            case "/training/operations/cache-probe", "/training/operations/lab/cache-change" -> "缓存验证";
            case "/production/process/routes/search" -> "工艺路线查询";
            case "/training/operations/queue-probe" -> "队列验证";
            case "/training/inventory-reference" -> "RMI 库存参考";
            case "/training/work-order-trace" -> "SOAP 工单追溯";
            case "/training/quality/export" -> "POI 导出";
            case "/mes/dashboard/command-center" -> "运营大屏数据";
            case "/mes/action" -> "MES 业务操作";
            default -> null;
        };
        if (action == null) return;
        LOG.info("[MES][请求追踪] {} Tomcat节点={} 状态={}{}{} 请求耗时={} ms",
                action, instance, status, redis ? " Redis会话=已核验" : "",
                path.startsWith("/training/history/") ? forced ? " 指定主库" : " 自动选库" : "", ms(start));
    }

    public static double ms(long start) {
        return Math.round((System.nanoTime() - start) / 1000.0) / 1000.0;
    }

    public static String id(String value) {
        return value != null && value.matches("[a-f0-9-]{32,36}") ? value : "-";
    }
}
