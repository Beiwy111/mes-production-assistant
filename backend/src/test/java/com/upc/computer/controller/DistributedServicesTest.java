package com.upc.computer.controller;

import com.upc.computer.common.BusinessException;
import com.upc.computer.modules.cluster.InternalHttp;
import com.upc.computer.modules.storage.CustomerFiles;
import com.upc.computer.modules.warehouse.InventoryReads;
import com.upc.computer.modules.warehouse.WarehouseReconciliation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DistributedServicesTest {
    @TempDir Path root;
    private final String token = UUID.randomUUID().toString();
    private final InetSocketAddress address = new InetSocketAddress("127.0.0.1", 0);

    @Test void twoClientsShareFilesAndScopedReceiptsWithoutLocalCopies() throws Exception {
        var routes = new FileServiceMain(root.resolve("images"), root.resolve("uploads"));
        CustomerFiles first;
        String name;
        var data = new CustomerFiles.Upload("png", new byte[]{1,2,3});
        try (var server = new InternalHttp.Server(address, token, 4096, 2, routes)) {
            var url = "http://127.0.0.1:" + server.port();
            first = new CustomerFiles(root.resolve("a").toString(), url, token);
            var second = new CustomerFiles(root.resolve("b").toString(), url, token);
            name = first.save(data);
            assertThat(second.read(name)).containsExactly(data.content());
            assertThatThrownBy(() -> second.read("../" + name)).isInstanceOf(BusinessException.class);
            var a = new ChatImageMemory(null, url, token);
            var b = new ChatImageMemory(null, url, token);
            var id = a.save(7, "mine", data.content(), "png", "run", Map.of("count", 3));
            assertThat(b.read(7, "mine", id).count()).isEqualTo(3);
            assertThatThrownBy(() -> b.read(8, "mine", id)).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> b.read(7, "other", id)).isInstanceOf(BusinessException.class);
            var wrong = new InternalHttp(url, UUID.randomUUID().toString(), 2);
            assertThatThrownBy(() -> wrong.post("/customer/read", name, byte[].class))
                    .isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> first.save(new CustomerFiles.Upload("png", new byte[4096])))
                    .hasMessageContaining("过大");
        }
        assertThatThrownBy(() -> first.save(data)).isInstanceOf(BusinessException.class);
        assertThat(root.resolve("a")).doesNotExist();
        assertThat(root.resolve("b")).doesNotExist();
        var recovered = new CustomerFiles(root.resolve("uploads").toString(), "", "");
        assertThat(recovered.read(name)).containsExactly(data.content());
    }

    @Test void remoteReadFallsBackToLocalOnOutage() throws Exception {
        var local = mock(WarehouseReconciliation.class);
        when(local.options()).thenReturn(Map.of("source","local"));
        InventoryReads reads;
        try (var server = new InternalHttp.Server(address, token, 128, 1,
                (path, body) -> Map.of("source", "remote"))) {
            reads = new InventoryReads(local, "http://127.0.0.1:" + server.port(), token);
            assertThat(reads.options()).isEqualTo(Map.of("source","remote"));
            verifyNoInteractions(local);
        }
        assertThat(reads.options()).isEqualTo(Map.of("source","local"));
        verify(local).options();
    }
}
