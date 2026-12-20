package com.upc.computer.modules.messaging;
import com.upc.computer.modules.observability.TeachingLog;

import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Called inside actual workflow transitions, including reviewed assistant actions. */
public class TrainingEvents {
    private final OutboxStore store;
    public TrainingEvents(OutboxStore store){this.store=store;}
    @Transactional public void notice(String type,String aggregate,String role,String username,String title,String content,String path,String kind,Map<String,Object> detail){
        var data=new LinkedHashMap<String,Object>();data.put("title",title);data.put("content",content);data.put("targetPath",path);data.put("kind",kind);data.putAll(detail);
        var event=BusinessEvent.create(type,aggregate,List.of(new BusinessEvent.Target(role,username==null?"":username)),data);
        store.append(event);
        TeachingLog.LOG.info("[MES][业务发件箱] 事务内登记 Jackson JSON 类型={} 事件={} 等待提交",
                type.matches("[a-z.]{1,80}") ? type : "other", event.eventId());
    }
    @org.springframework.beans.factory.annotation.Value("${mes.instance-id:mes-local}")
    private String instance = "mes-local";

    @Transactional public void planSubmitted(String planNo) {
        var detail = new LinkedHashMap<String,Object>();
        detail.put("planNo",planNo);
        detail.put("instance",instance);
        if (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes attributes) {
            var request = attributes.getRequest();
            detail.put("request", request.getMethod() + " " + request.getServletPath());
        }
        notice("production.plan.submitted",planNo,"MANAGER","","生产计划待派工 "+planNo,"计划员已提交生产计划，请核对资源并派工。","/production/dispatch","plan",detail);
    }
}
