package com.upc.training.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@RestController
public class NotificationController {
    private final InboxRepository inbox;private final JdbcTemplate db;private final PrincipalVerifier auth;
    public NotificationController(InboxRepository inbox,JdbcTemplate db,ObjectMapper json,@Value("${MES_SERVICE_SECRET}")String secret){this.inbox=inbox;this.db=db;this.auth=new PrincipalVerifier(secret,json);}
    @GetMapping("/internal/notifications") public List<Map<String,Object>> list(@RequestHeader(value="X-MES-Principal",required=false)String principal,@RequestHeader(value="X-MES-Signature",required=false)String signature){
        try{var actor=auth.verify(principal,signature);return inbox.list(actor.role(),actor.username());}
        catch(IllegalArgumentException e){throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Trusted MES identity required");}
    }
    @GetMapping("/internal/notifications/plan-receipts")
    public List<Map<String,Object>> receipts(@RequestHeader("X-MES-Principal") String principal,
            @RequestHeader("X-MES-Signature") String signature, @RequestParam("ids") String ids) {
        authorize(principal, signature, "plans.receipts." + ids, "ADMIN");
        var keys = Arrays.asList(ids.split(",", -1));
        if (keys.size() > 30 || keys.stream().anyMatch(id -> !id.matches("[a-f0-9-]{36}")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return inbox.planReceipts(keys);
    }

    @PostMapping("/internal/notifications/plan-open/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void open(@RequestHeader("X-MES-Principal") String principal,
            @RequestHeader("X-MES-Signature") String signature, @PathVariable("id") long id) {
        authorize(principal, signature, "plans.open." + id, "MANAGER");
        inbox.openPlan(id);
    }

    private void authorize(String principal, String signature, String purpose, String role) {
        try {
            if (!role.equals(auth.verify(principal,signature,purpose).role()))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }

    @GetMapping("/health") public ResponseEntity<Map<String,String>> health(){
        try{db.queryForObject("SELECT 1",Integer.class);return ResponseEntity.ok(Map.of("status","UP","service","notification"));}
        catch(Exception e){return ResponseEntity.status(503).body(Map.of("status","DOWN","service","notification"));}
    }
}
