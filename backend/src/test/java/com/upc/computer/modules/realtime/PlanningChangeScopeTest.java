package com.upc.computer.modules.realtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.upc.computer.common.JwtUtil;
import com.upc.computer.dto.LoginResponse;
import com.upc.computer.service.AuthService;
import com.upc.computer.modules.messaging.BusinessEvent;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.*;
import java.util.*;
import static org.mockito.Mockito.*;

class PlanningChangeScopeTest {
    static class Clients implements AutoCloseable {
        final JwtUtil jwt = mock(JwtUtil.class);
        final AuthService auth = mock(AuthService.class);
        final RealtimeHub hub = new RealtimeHub(jwt, auth, new ObjectMapper(), "test");
        void expects(String role, String username, BusinessEvent event, boolean expected) throws Exception {
            String token = UUID.randomUUID().toString();
            var actor = new LoginResponse(); actor.setUserId(7L); actor.setRoleCode(role); actor.setUsername(username);
            when(jwt.validateToken(token)).thenReturn(true); when(auth.getLoginSession(token)).thenReturn(actor);
            var socket = mock(WebSocketSession.class);
            when(socket.getId()).thenReturn(token); when(socket.isOpen()).thenReturn(true);
            hub.afterConnectionEstablished(socket);
            hub.handleTextMessage(socket, new TextMessage("{\"type\":\"authenticate\",\"token\":\""+token+"\"}"));
            clearInvocations(socket);
            hub.broadcast(event);
            verify(socket, expected ? times(1) : never()).sendMessage(argThat(m -> m.getPayload().toString().contains("business.changed")));
        }
        public void close() { hub.close(); }
    }
    @Test void ordersRefreshOnlyAuthorizedCommandCenterSessions() throws Exception {
        var event = BusinessEvent.orderChanged();
        try (var clients = new Clients()) {
            for (var role : List.of("ADMIN", "MANAGER")) clients.expects(role, "user", event, true);
            for (var role : List.of("ORDER", "CUSTOMER", "WAREHOUSE", "PLANNER")) clients.expects(role, "user", event, false);
        }
    }
    @Test void rescheduleRefreshesAuthorizedPlanningBoardsButNotUnrelatedRoles() throws Exception {
        var event = BusinessEvent.create("production.plan.rescheduled", "PP1",
                List.of(new BusinessEvent.Target("PLANNER", "")), Map.of());
        try (var c = new Clients()) {
            for (var role : List.of("ADMIN", "MANAGER", "PLANNER")) c.expects(role, "user", event, true);
            for (var role : List.of("OPERATOR", "QC", "WAREHOUSE")) c.expects(role, "user", event, false);
        }
    }
    @Test void reassignmentRefreshesBothOwnersAndPlanningBoardsWithoutBroadcastingToAllOperators() throws Exception {
        var event = BusinessEvent.create("production.dispatch.reassigned", "DS1",
                List.of(new BusinessEvent.Target("OPERATOR", "new")), Map.of("previousOperator", "old"));
        try (var c = new Clients()) {
            for (var role : List.of("ADMIN", "MANAGER", "PLANNER")) c.expects(role, "manager", event, true);
            c.expects("OPERATOR", "new", event, true);
            c.expects("OPERATOR", "old", event, true);
            c.expects("OPERATOR", "other", event, false);
            c.expects("QC", "old", event, false);
            c.expects("WAREHOUSE", "old", event, false);
        }
    }
    @Test void previousOperatorDoesNotAuthorizeOtherEventTypesOrCaseInsensitiveAccountMatches() throws Exception {
        var ordinary = BusinessEvent.create("production.dispatch.reminded", "DS1",
                List.of(new BusinessEvent.Target("OPERATOR", "new")), Map.of("previousOperator", "old"));
        var reassigned = BusinessEvent.create("production.dispatch.reassigned", "DS2",
                List.of(new BusinessEvent.Target("OPERATOR", "new")), Map.of("previousOperator", "old"));
        try (var c = new Clients()) {
            c.expects("OPERATOR", "old", ordinary, false);
            c.expects("OPERATOR", "OLD", reassigned, false);
            c.expects("OPERATOR", "", reassigned, false);
        }
    }
}
