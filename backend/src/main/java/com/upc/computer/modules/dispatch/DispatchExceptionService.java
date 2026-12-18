package com.upc.computer.modules.dispatch;

import com.upc.computer.service.MesDispatchRecommendService;
import com.upc.computer.service.MesSnapshotService;
import com.upc.computer.service.OperatorWorkshopCatalog;
import com.upc.computer.service.ProductionWorkshopCatalog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.upc.computer.common.BusinessException;
import com.upc.computer.dto.LoginResponse;
import com.upc.computer.entity.Equipment;
import com.upc.computer.entity.ProcessStep;
import com.upc.computer.mapper.EquipmentMapper;
import com.upc.computer.mapper.ProcessStepMapper;
import com.upc.computer.modules.messaging.TrainingEvents;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.*;
import static com.upc.computer.modules.dispatch.DispatchExceptionStore.*;

@Service
public class DispatchExceptionService {
    public record Incident(String code,String description) {}
    public record Row(Task task,java.math.BigDecimal remaining,boolean quantitiesMatch,Long waitedMinutes,
                      List<Incident> issues,List<Alarm> alarms,String version) {
        public boolean canRemind(){return task.open() && task.operatorId()!=null && task.username()!=null &&
                remaining.signum()>0 && !issues.isEmpty();}
        public boolean canAdjust(){return task.open() && remaining.signum()>0 && quantitiesMatch && !issues.isEmpty();}
    }
    public record MachineChoice(long id,String code,String name,String workshop) {}
    public record Choice(Worker worker,List<MachineChoice> machines) {}
    public record Command(String version,String reason,Long targetOperatorId,Long targetEquipmentId) {}

    private final DispatchExceptionStore store;
    private final DispatchExceptionAudit audit;
    private final EquipmentMapper equipment;
    private final ProcessStepMapper steps;
    private final MesSnapshotService snapshots;
    private final ObjectProvider<TrainingEvents> events;
    private final ObjectMapper json;
    private final int backlogThreshold,timeoutMinutes;
    public DispatchExceptionService(DispatchExceptionStore store,DispatchExceptionAudit audit,EquipmentMapper equipment,
            ProcessStepMapper steps,MesSnapshotService snapshots,ObjectProvider<TrainingEvents> events,ObjectMapper json,
            @Value("${mes.dispatch.exceptions.backlog-threshold:2}") int backlogThreshold,
            @Value("${mes.dispatch.exceptions.accept-timeout-minutes:30}") int timeoutMinutes) {
        this.store=store;this.audit=audit;this.equipment=equipment;this.steps=steps;this.snapshots=snapshots;
        this.events=events;this.json=json;this.backlogThreshold=backlogThreshold;this.timeoutMinutes=timeoutMinutes;
        if(backlogThreshold<2 || timeoutMinutes<1)throw new IllegalArgumentException("派工积压阈值至少 2 张，接单时限至少 1 分钟");
    }

    private static LocalDateTime now(){return LocalDateTime.now(ZoneId.of("Asia/Shanghai"));}
    private static class Board {
        final List<Task> open;
        final List<Alarm> alarms;
        final Map<Long,Integer> byPerson=new HashMap<>(), byMachine=new HashMap<>();
        Board(List<Task> open,List<Alarm> alarms) {
            this.open=open;this.alarms=alarms;
            for(Task task:open) if(task.open() && "ASSIGNED".equals(task.status()) && task.remaining().signum()>0) {
                if(task.operatorId()!=null)byPerson.merge(task.operatorId(),1,Integer::sum);
                if(task.equipmentId()!=null)byMachine.merge(task.equipmentId(),1,Integer::sum);
            }
        }
    }
    private Board board(){return new Board(store.openTasks(),store.openAlarms());}
    private Row evaluate(Task task,Board board,LocalDateTime time) {
        var issues=new ArrayList<Incident>();
        var alarms=board.alarms.stream().filter(a->a.appliesTo(task)).toList();
        Long waited=null;
        if(task.open() && task.remaining().signum()>0) {
            if("ASSIGNED".equals(task.status())) {
                int person=board.byPerson.getOrDefault(task.operatorId(),0);
                int machine=board.byMachine.getOrDefault(task.equipmentId(),0);
                if(person>=backlogThreshold || machine>=backlogThreshold)
                    issues.add(new Incident("BACKLOG","该操作员待接 "+person+" 张，设备待接 "+machine+" 张"));
                if(task.acceptedAt()==null && task.assignedAt()!=null) {
                    waited=Math.max(0,Duration.between(task.assignedAt(),time).toMinutes());
                    if(waited>=timeoutMinutes)issues.add(new Incident("OVERDUE","已超过 "+timeoutMinutes+" 分钟接单时限"));
                }
            }
            if(Set.of("FAULT","MAINTAINING","MAINTENANCE","SCRAPPED").contains(Objects.toString(task.equipmentStatus(),"")) || !alarms.isEmpty())
                issues.add(new Incident("EQUIPMENT","设备"+equipmentState(task.equipmentStatus())+"，关联未关闭设备报警 "+alarms.size()+" 条"));
        }
        // Elapsed minutes are display data; crossing a threshold or changing a linked alarm invalidates the review.
        String version=version(Arrays.asList(task,issues,alarms));
        return new Row(task,task.remaining(),task.reconciled(),waited,issues,alarms,version);
    }
    private static String equipmentState(String status) {
        return switch(Objects.toString(status,"")) {
            case "FAULT" -> "故障"; case "MAINTAINING","MAINTENANCE" -> "维保中"; case "SCRAPPED" -> "已报废";
            case "IDLE" -> "空闲"; case "RUNNING" -> "运行中"; default -> "状态待核实";
        };
    }
    private String version(Object input) {
        try{return "DX1-"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(input)));}
        catch(JsonProcessingException|NoSuchAlgorithmException ex){throw new IllegalStateException("无法核对派工版本",ex);}
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> list() {
        audit.requireTable();
        var board=board();var time=now();
        var rows=board.open.stream().map(t->evaluate(t,board,time)).filter(r->!r.issues().isEmpty()).toList();
        return Map.of("rows",rows,"checkedAt",time,"backlogThreshold",backlogThreshold,"timeoutMinutes",timeoutMinutes);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> detail(String no) {
        audit.requireTable();
        var task=store.task(no);var board=board();var row=evaluate(task,board,now());
        return Map.of("row",row,"canRemind",row.canRemind(),"canAdjust",row.canAdjust(),"history",audit.history(task.id(),no),
                "reports",store.reports(task.id()),"choices",row.canAdjust()?choices(task,board):List.of());
    }

    private List<Choice> choices(Task task,Board board) {
        ProcessStep step=task.stepId()==null?null:steps.getStepById(task.stepId());
        if(step==null || step.getStandardEquipmentType()==null || step.getStandardEquipmentType().isBlank())return List.of();
        var machines=equipment.equipmentList();
        var options=new ArrayList<Choice>();
        for(Worker w:store.workers()) {
            var workshop=OperatorWorkshopCatalog.workshopForOperator(w.username());
            if(workshop==null || !OperatorWorkshopCatalog.operatorMatchesStep(w.username(),step))continue;
            boolean sameWorker=Objects.equals(task.operatorId(),w.id());
            boolean blocked=board.open.stream().anyMatch(other->other.id()!=task.id() && Objects.equals(other.operatorId(),w.id()) &&
                    (!sameWorker || Objects.equals(other.workOrderId(),task.workOrderId()) ||
                     OperatorWorkshopCatalog.IN_PROGRESS_DISPATCH_STATUS.contains(other.status())));
            if(blocked)continue;
            var compatible=new ArrayList<MachineChoice>();
            for(Equipment m:machines) {
                if(!step.getStandardEquipmentType().equals(m.getEquipmentType()) || MesDispatchRecommendService.isUnavailableForProduction(m)
                        || !ProductionWorkshopCatalog.equipmentBelongsToWorkshop(m,workshop))continue;
                boolean sameMachine=Objects.equals(task.equipmentId(),m.getEquipmentId());
                if(sameMachine && sameWorker)continue;
                if(!sameMachine && !"IDLE".equals(m.getStatus()))continue;
                if(board.alarms.stream().anyMatch(a->Objects.equals(a.equipmentId(),m.getEquipmentId())))continue;
                if(board.open.stream().anyMatch(other->other.id()!=task.id() && Objects.equals(other.equipmentId(),m.getEquipmentId()) &&
                        (!sameMachine || OperatorWorkshopCatalog.IN_PROGRESS_DISPATCH_STATUS.contains(other.status()))))continue;
                compatible.add(new MachineChoice(m.getEquipmentId(),m.getEquipmentCode(),m.getEquipmentName(),m.getWorkshop()));
            }
            if(!compatible.isEmpty())options.add(new Choice(w,compatible));
        }
        return options;
    }

    @Transactional(isolation=Isolation.READ_COMMITTED,timeout=30)
    public Map<String,Object> apply(String no,Command input,boolean adjust,LoginResponse actor) {
        audit.requireTable();
        if(input==null || input.version()==null || !input.version().matches("DX1-[a-f0-9]{64}"))throw new BusinessException(409,"请先刷新派工详情");
        String reason=input.reason()==null?"":input.reason().strip();
        if(reason.isEmpty()||reason.length()>500)throw new BusinessException(400,"请填写 1 至 500 字处置原因");
        if(adjust && (input.targetOperatorId()==null || input.targetEquipmentId()==null))throw new BusinessException(400,"请选择操作员和设备");
        Task seen=store.task(no);
        store.lock(seen,adjust?input.targetOperatorId():null,adjust?input.targetEquipmentId():null);
        Task current=store.task(no);
        if(!Objects.equals(current.operatorId(),seen.operatorId()) || !Objects.equals(current.equipmentId(),seen.equipmentId()))
            throw new BusinessException(409,"派工归属已变化，请刷新后重新核对");
        Board board=board();var time=now();var row=evaluate(current,board,time);
        if(!row.version().equals(input.version()))throw new BusinessException(409,"派工、报工或异常依据已变化，请刷新后重新核对");
        if(adjust?!row.canAdjust():!row.canRemind())throw new BusinessException(409,"当前派工或数量已不符合处置条件，请刷新核对");

        Long targetId=current.operatorId();
        String target=current.username(), machine=current.equipmentCode(), status=current.status();
        String action=adjust?DispatchExceptionAudit.ADJUST:DispatchExceptionAudit.REMIND;
        if(adjust) {
            store.lockOperatorRole(input.targetOperatorId());
            Choice choice=choices(current,board).stream().filter(c->c.worker().id()==input.targetOperatorId().longValue() &&
                    c.machines().stream().anyMatch(m->m.id()==input.targetEquipmentId().longValue())).findFirst()
                    .orElseThrow(()->new BusinessException(409,"目标人员或设备已占用、不可用或岗位不匹配，请刷新重选"));
            targetId=choice.worker().id();target=choice.worker().username();
            Equipment selected=equipment.getEquipmentById(input.targetEquipmentId());
            boolean newOwner=!Objects.equals(current.operatorId(),targetId);
            status=newOwner || "ASSIGNED".equals(current.status())?"ASSIGNED":"ACCEPTED";
            machine=selected.getEquipmentCode();
            store.changeAssignment(current,choice.worker(),selected,status,newOwner,time);
        }
        var facts=new DispatchExceptionAudit.Facts(reason,actor.getUsername(),targetId,current.username(),target,
                current.equipmentCode(),machine,current.status(),status,current.assigned(),current.reported());
        var entry=audit.record(current.id(),no,action,actor,facts,time);
        var bus=events.getIfAvailable();
        if(bus!=null)bus.notice(adjust?"production.dispatch.reassigned":"production.dispatch.reminded","DS-"+entry.id(),"OPERATOR",target,
                DispatchExceptionAudit.title(action,no),DispatchExceptionAudit.message(action,facts),"/production/my-dispatch","dispatch",
                Map.of("dispatchNo",no,"workOrderNo",current.workOrderNo(),"actionId",entry.id(),
                        "previousOperator",Objects.toString(current.username(),"")));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit(){snapshots.invalidateSnapshotCache();}
        });
        return Map.of("dispatchNo",no,"actionId",entry.id(),"confirmedBy",actor.getUsername(),"recipient",target,
                "status",status,"assigned",current.assigned(),"reported",current.reported(),"remaining",current.remaining());
    }
}
