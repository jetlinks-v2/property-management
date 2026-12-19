package org.jetlinks.pro.smartpark.repair.service;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import lombok.extern.slf4j.Slf4j;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.i18n.LocaleUtils;
import org.jetlinks.core.trace.MonoTracer;
import org.jetlinks.pro.property.base.message.PropertyInbox;
import org.jetlinks.pro.property.base.user.PropertyUserInfo;
import org.jetlinks.pro.smartpark.repair.entity.RepairNotificationEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairOrderEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairProcessEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairReviewEntity;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 事务内生成受限收件人快照，提交后复核接收人，按过程和接收人幂等写入物业收件箱。
 */
@Service @Slf4j
public class RepairNotificationService {
    private final PropertyInbox inbox;
    private final RepairNotificationStore store;
    private final RepairOrderService orders;
    private final RepairConfigurationService configurations;
    private final RepairReviewService reviews;
    private final RepairDirectory people;
    private final RepairRoleService roles;
    private final AtomicLong sent=new AtomicLong(),failures=new AtomicLong();
    private volatile long pendingObserved;
    private volatile String lastErrorType="";

    public RepairNotificationService(RepairNotificationStore store,RepairOrderService orders,
        RepairConfigurationService configurations,RepairReviewService reviews,
        RepairDirectory people,RepairRoleService roles,PropertyInbox inbox){
        this.inbox=inbox;
        this.store=store;this.orders=orders;this.configurations=configurations;
        this.reviews=reviews;this.people=people;this.roles=roles;
    }

    Mono<Void> record(RepairProcessEntity process){
        if(Set.of("archive","autoEvaluate").contains(process.getAction()))return Mono.empty();
        // 在异步查库和收件人校验前读取请求语言，并随发件快照保存供后台投递及重试使用。
        return LocaleUtils.currentReactive().flatMap(locale->orders.findById(process.getOrderId())
            .filter(order->sameScope(process.getTenantId(),process.getApplicationId(),order))
            .flatMap(order->targets(process,order)
                .concatMap(target->recipients(target,order,context(order)))
                .distinct(Recipient::userId)
                .concatMap(recipient->store.insert(entry(process,order,recipient,locale))).then()));
    }

    private Flux<Target> targets(RepairProcessEntity process,RepairOrderEntity order){
        List<Target> targets=new ArrayList<>();
        String action=process.getAction();
        boolean intake=Set.of("create","autoDispatch").contains(action);
        boolean remind=Set.of("urge","timeout").contains(action);
        if(intake||remind){
            if(order.getCandidateRoleId()!=null)targets.add(new Target(null,order.getCandidateRoleId(),"accept"));
            else if(remind&&order.getAssignedUserId()!=null)targets.add(new Target(null,null,"query"));
            else targets.add(new Target(null,null,"dispatch"));
        }
        if(Set.of("dispatch","transfer","sign","review").contains(action)&&order.getAssignedUserId()!=null)
            targets.add(new Target(null,null,"query"));
        if(Set.of("accept","grab","follow","finish","callback","review","quote","close","abandonApply").contains(action)
            &&order.getCreatorId()!=null)targets.add(new Target(order.getCreatorId(),null,"query"));
        Flux<Target> callback="finish".equals(action)&&order.getStatus()==8
            ? configurations.findById(order.getCategoryId())
                .filter(category->RepairScheduledService.sameConfigurationScope(order,category))
                .filter(category->RepairFlowConfiguration.enabled(category.getConfiguration()))
                .flatMapMany(category->Mono.justOrEmpty(category.getConfiguration().get("callbackRoleId")).flux())
                .map(role->new Target(null,role.toString(),"callback"))
                .switchIfEmpty(order.getAssignedUserId()==null?Flux.empty():Flux.just(new Target(null,null,"callback"))) : Flux.empty();
        // 等级、延期、非关和废弃使用已落库的审核角色快照，不从客户端读角色ID。
        boolean firstFollow="follow".equals(action)&&Objects.equals(process.getBeforeStatus(),7);
        Flux<Target> review=Flux.empty();
        if(firstFollow||Set.of("finish","delay","changeLevel","close","abandonApply").contains(action)){
            var pending=reviews.createQuery().where(RepairReviewEntity::getOrderId,order.getId()).and(RepairReviewEntity::getStatus,1);
            if(firstFollow)pending.and(RepairReviewEntity::getKind,"levelChange").and(RepairReviewEntity::getApplicantId,process.getActorId());
            review=pending.fetch().map(row->new Target(null,row.getRoleId(),"review"));
        }
        // 申请人可能既不是发起人也不是责任人，审批结果仍应回到可信申请快照中的员工。
        Object reviewId=process.getDetails()==null?null:process.getDetails().get("reviewId");
        Flux<Target> applicant="review".equals(action)&&reviewId!=null
            ? reviews.findById(reviewId.toString()).filter(row->order.getId().equals(row.getOrderId())
                &&process.getTenantId().equals(row.getTenantId())&&order.getApplicationId().equals(row.getApplicationId()))
                .map(row->new Target(row.getApplicantId(),null,"query")).flux() : Flux.empty();
        return Flux.concat(review,callback,applicant,Flux.fromIterable(targets));
    }

    private Flux<Recipient> recipients(Target target,RepairOrderEntity order,RepairContext context){
        Flux<String> users=target.userId()!=null?Flux.just(target.userId()):
            people.employeesFor(order)
                .filter(person -> "dispatch".equals(target.action()) || target.roleId() != null || person.getId().equals(order.getAssignedUserId()))
                .flatMapIterable(PropertyUserInfo::getUserIds);
        return users.filterWhen(user->allowed(user,target.roleId(),target.action(),order,context),8)
            .map(user->new Recipient(user,target.roleId(),target.action()));
    }

    private Mono<Boolean> allowed(String userId,String roleId,String action,RepairOrderEntity order,RepairContext context){
        return roleId==null?roles.permitted(userId,action,order,context):roles.eligible(userId,roleId,action,order,context);
    }

    /** 每轮最多100项，租约CAS防止多个节点或上一轮未结束时重复发送。 */
    public Mono<Void> poll(){
        long now=System.currentTimeMillis();
        QueryParamEntity query=QueryParamEntity.newQuery().where("state","in",List.of("pending","sending"))
            .and("nextAttemptTime","lte",now).orderByAsc("nextAttemptTime").orderByAsc("id").getParam();
        query.setPageIndex(0);query.setPageSize(100);
        return store.createQuery().setParam(query).fetch().collectList()
            .doOnNext(rows->pendingObserved=rows.size())
            .flatMapMany(Flux::fromIterable).concatMap(entry->deliver(entry,now)).then()
            .as(MonoTracer.create("/smart-park/repair/inside-mail"));
    }

    private Mono<Void> deliver(RepairNotificationEntity entry,long now){
        int attempts=entry.getAttempts()+1;
        return store.createUpdate().set(RepairNotificationEntity::getState,"sending")
            .set(RepairNotificationEntity::getAttempts,attempts)
            .set(RepairNotificationEntity::getNextAttemptTime,now+60_000)
            .where(RepairNotificationEntity::getId,entry.getId())
            .and(RepairNotificationEntity::getState,entry.getState())
            .and(RepairNotificationEntity::getNextAttemptTime,entry.getNextAttemptTime()).execute()
            .flatMap(changed->changed==1?sendEligible(entry)
                .onErrorResume(error->retry(entry,attempts,error)):Mono.empty());
    }

    private Mono<Void> sendEligible(RepairNotificationEntity entry){
        return orders.findById(entry.getOrderId())
            .filter(order->sameScope(entry.getTenantId(),entry.getApplicationId(),order))
            .filterWhen(order->allowed(entry.getUserId(),entry.getRoleId(),entry.getRequiredAction(),order,context(order)))
            .flatMap(order->inbox.send(command(entry, order.getBusinessProjectId()),entry.getUserId()).timeout(Duration.ofSeconds(20))
                .then(store.createUpdate().set(RepairNotificationEntity::getState,"sent")
                    .set(RepairNotificationEntity::getSentTime,System.currentTimeMillis())
                    .where(RepairNotificationEntity::getId,entry.getId()).execute())
                .doOnNext(ignore->sent.incrementAndGet()).thenReturn(true))
            .switchIfEmpty(store.createUpdate().set(RepairNotificationEntity::getState,"cancelled")
                .where(RepairNotificationEntity::getId,entry.getId()).execute().thenReturn(false))
            .then().contextWrite(PropertyPartition.restore(entry.getTenantId()));
    }

    private Mono<Void> retry(RepairNotificationEntity entry,int attempts,Throwable error){
        failures.incrementAndGet();lastErrorType=error.getClass().getSimpleName();
        log.warn("Repair inside-mail delivery failed: entryId={}, errorType={}",entry.getId(),lastErrorType);
        return store.createUpdate().set(RepairNotificationEntity::getState,"pending")
            .set(RepairNotificationEntity::getNextAttemptTime,System.currentTimeMillis()+retryDelay(attempts))
            .set(RepairNotificationEntity::getLastErrorType,lastErrorType)
            .where(RepairNotificationEntity::getId,entry.getId()).execute().then();
    }

    static long retryDelay(int attempts){return Math.min(600_000L,5_000L*(1L<<Math.min(attempts,7)));}
    static boolean sameScope(String tenantId,String applicationId,RepairOrderEntity order){
        return tenantId!=null&&applicationId!=null&&tenantId.equals(order.getExtension("tenantId"))
            &&applicationId.equals(order.getApplicationId());
    }
    private RepairContext context(RepairOrderEntity order){
        return new RepairContext(Objects.toString(order.getExtension("tenantId")),order.getApplicationId(),"system","系统");
    }

    static RepairNotificationEntity entry(RepairProcessEntity process,RepairOrderEntity order,Recipient recipient,Locale locale){
        RepairNotificationEntity entry=new RepairNotificationEntity();
        entry.setId(java.util.UUID.nameUUIDFromBytes((process.getId()+":"+recipient.userId()).getBytes(StandardCharsets.UTF_8)).toString().replace("-",""));
        entry.setProcessId(process.getId());entry.setOrderId(order.getId());entry.setTenantId(process.getTenantId());
        entry.setApplicationId(order.getApplicationId());entry.setUserId(recipient.userId());
        entry.setRoleId(recipient.roleId());entry.setRequiredAction(recipient.action());entry.setAction(process.getAction());
        entry.setState("pending");entry.setAttempts(0);entry.setCreateTime(process.getCreateTime());entry.setNextAttemptTime(process.getCreateTime());
        String noticeAction="follow".equals(process.getAction())&&"review".equals(recipient.action())?"changeLevel":process.getAction();
        String actionText=LocaleUtils.resolveMessage("message.repair.notice."+noticeAction,locale,noticeAction);
        entry.setMessage(LocaleUtils.resolveMessage("message.repair.notice.content",locale,"[{0}]工单{1}：{2}",order.getBusinessProjectName(),order.getNumber(),actionText));
        entry.setDetail(Map.of("orderId",order.getId(),"number",order.getNumber(),"applicationId",order.getApplicationId(),
            "businessProjectId",order.getBusinessProjectId(),"action",process.getAction(),"status",order.getStatus(),"locale",locale.toLanguageTag()));
        return entry;
    }

    static PropertyInbox.Letter command(RepairNotificationEntity entry, String projectId){
        // 已发布的旧发件记录没有语言快照，保留原来的语言解析；新记录的标题与正文使用同一语言。
        Object language=entry.getDetail()==null?null:entry.getDetail().get("locale");
        Locale locale=language instanceof String tag&&!tag.isBlank()?Locale.forLanguageTag(tag):LocaleUtils.current();
        String category = "timeout".equals(entry.getAction()) || "urge".equals(entry.getAction()) ? "alert"
            : "query".equals(entry.getRequiredAction()) && !Set.of("dispatch","transfer","sign").contains(entry.getAction()) ? "notice" : "todo";
        return new PropertyInbox.Letter(
            new PropertyInbox.Scope(entry.getTenantId(),entry.getApplicationId(),projectId),
            "employee","repair",category,entry.getProcessId(),
            LocaleUtils.resolveMessage("message.repair.notifications",locale,"报事报修通知"),
            entry.getMessage(),"repair_order",entry.getOrderId(),null,null,entry.getCreateTime());
    }

    record Target(String userId,String roleId,String action){}
    record Recipient(String userId,String roleId,String action){}
    public long getSentCount(){return sent.get();}
    public long getFailureCount(){return failures.get();}
    public long getPendingObserved(){return pendingObserved;}
    public String getLastErrorType(){return lastErrorType;}
}
