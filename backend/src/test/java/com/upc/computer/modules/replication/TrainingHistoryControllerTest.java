package com.upc.computer.modules.replication;

import com.upc.computer.dto.LoginResponse;
import com.upc.computer.modules.security.TrainingIdentity;
import com.upc.computer.modules.observability.RequestTraceFilter;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TrainingHistoryControllerTest {
    @Test void responseMatchesActualServerEvenWhenRoutingFallsBack() throws Exception {
        var identity = mock(TrainingIdentity.class);
        var admin = new LoginResponse();
        admin.setRoleCode("ADMIN");
        admin.setUserId(7L);
        when(identity.requireCurrent()).thenReturn(admin);
        var service = mock(TrainingHistory.class);
        var mvc = MockMvcBuilders.standaloneSetup(new TrainingHistoryController(identity, service))
                .addFilters(new RequestTraceFilter("mes-test")).build();

        for (int id : List.of(102, 101)) {
            when(service.history("inventory", "ADMIN", 7L)).thenReturn(Map.of(
                    "serverId", id, "route", id == 101 ? "primary" : "replica", "rows", List.of()));
            mvc.perform(get("/training/history/inventory"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().string("X-MES-DB-Server-Id", Integer.toString(id)))
                    .andExpect(header().string("X-MES-Instance", "mes-test"))
                    .andExpect(jsonPath("$.data.serverId").value(id));
        }
    }
}
