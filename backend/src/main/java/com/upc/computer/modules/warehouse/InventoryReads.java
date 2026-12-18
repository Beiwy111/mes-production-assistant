package com.upc.computer.modules.warehouse;

import com.upc.computer.common.BusinessException;
import com.upc.computer.modules.cluster.InternalHttp;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.function.Supplier;

/** MVC authorization runs before this boundary. Writes stay on the primary. */
@Service
public class InventoryReads {
    private final WarehouseReconciliation local;
    private final InternalHttp remote;
    private volatile long retryAfter;

    public InventoryReads(WarehouseReconciliation local,
                          @Value("${INVENTORY_URL:}") String url,
                          @Value("${INVENTORY_TOKEN:}") String token) {
        this.local = local;
        remote = url.isBlank() ? null : new InternalHttp(url, token, 5);
    }

    public Object options() { return read("/options", Map.of(), local::options); }
    public Object list(WarehouseReconciliation.Filter filter) {
        return read("/list", filter, () -> local.list(filter));
    }
    public Object detail(WarehouseReconciliation.Inspect inspect) {
        return read("/detail", inspect, () -> local.detail(inspect));
    }

    private Object read(String path, Object request, Supplier<?> fallback) {
        if (remote != null && System.currentTimeMillis() >= retryAfter) {
            try {
                return remote.post(path, request, Map.class);
            } catch (BusinessException error) {
                // Revalidate rejected requests locally to preserve original business messages.
                if (error.getCode() == 503) {
                    retryAfter = System.currentTimeMillis() + 15000;
                    LoggerFactory.getLogger(getClass()).warn("Inventory query unavailable, using local reads for 15s");
                }
            }
        }
        return fallback.get();
    }
}
