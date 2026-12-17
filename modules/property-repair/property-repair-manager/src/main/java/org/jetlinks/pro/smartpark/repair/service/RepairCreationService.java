package org.jetlinks.pro.smartpark.repair.service;

import lombok.AllArgsConstructor;
import org.hswebframework.ezorm.rdb.executor.SqlRequests;
import org.hswebframework.ezorm.rdb.executor.wrapper.ResultWrappers;
import org.hswebframework.ezorm.rdb.operator.DatabaseOperator;
import org.hswebframework.web.id.IDGenerator;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.smartpark.repair.api.CreateRepairRequest;
import org.jetlinks.pro.smartpark.repair.entity.RepairConfigurationEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairOrderEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairProcessEntity;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/** 登录与二维码入口共用持久化、候选池和过程/通知事务；各入口先完成自己的身份与关联校验。 */
@Service @AllArgsConstructor
public class RepairCreationService {
    private static final ZoneId REPORT_ZONE = ZoneId.of("Asia/Shanghai");

    private final RepairOrderService orders;
    private final RepairProcessService processes;
    private final RepairCandidateService candidates;
    private final DatabaseOperator database;

    Mono<RepairOrderEntity> create(CreateRepairRequest request,PropertyOrganizationInfo project,
        RepairConfigurationEntity category,RepairConfigurationEntity channel,RepairContext ctx,
        Function<RepairOrderEntity,Mono<?>> populate,Function<RepairOrderEntity,Mono<Void>> bind,
        org.jetlinks.pro.property.base.space.PropertySpaceInfo space) {
        return Mono.defer(() -> {
            RepairOrderEntity order=new RepairOrderEntity();order.setId(IDGenerator.MD5.generate());
            order.setExtension("tenantId",ctx.tenantId());order.setApplicationId(ctx.applicationId());
            order.setBusinessProjectId(project.getId());order.setOrganizationId(project.getOrganizationId());
            order.setBusinessProjectName(display(project.getName(),project.getName()));
            order.setCategoryId(category.getId());order.setCategoryName(category.getName());
            order.setChannelId(channel.getId());order.setChannelName(channel.getName());
            order.setSpaceId(request.getSpaceId());order.setLocation(request.getLocation());
            order.setCreatorId(ctx.userId());order.setCreatorName(ctx.userName());
            order.setTransferCount(0);order.setDelayCount(0);order.setStaffEvaluated(false);order.setOwnerEvaluated(false);
            order.setReporterId(ctx.userId());order.setStatus(0);order.setVersion(0L);order.setFlowVersion(2);
            order.setAttachmentIds(request.getAttachmentIds());order.setCreateTime(System.currentTimeMillis());order.setModifyTime(order.getCreateTime());
            if (space != null) order.setSpaceName(space.getName());
            return populate.apply(order)
                .then(Mono.defer(() -> nextNumber(order)))
                .flatMap(number -> {
                    order.setNumber(number);
                    return orders.insert(order);
                })
                .then(Mono.defer(()->bind.apply(order))).then(candidates.initialize(order,category,ctx))
                .flatMap(created->record(created,ctx,request).thenReturn(created));
        });
    }

    Mono<String> nextNumber(RepairOrderEntity order) {
        var day = Instant.ofEpochMilli(order.getCreateTime()).atZone(REPORT_ZONE).toLocalDate();
        String prefix = "BS-" + day.format(DateTimeFormatter.BASIC_ISO_DATE) + "-";
        String lockKey = "property.repair.number:" + order.getApplicationId() + ":" + order.getBusinessProjectId() + ":" + prefix;
        var sql = database.sql().reactive();
        // 锁和查询分开执行，等待前一笔创建提交后，再读取该项目当天的最大流水号。
        return sql.select(SqlRequests.of(
                "select true as acquired from pg_advisory_xact_lock(hashtextextended(?, 0))", lockKey),
                ResultWrappers.map())
            .thenMany(sql.select(SqlRequests.of("""
                select coalesce(max(cast(substring(number from ?) as bigint)), 0) + 1 as next_number
                from sp_repair_order
                where application_id = ? and business_project_id = ? and create_time >= ? and create_time < ?
                """, "^" + prefix + "([0-9]+)$", order.getApplicationId(), order.getBusinessProjectId(),
                day.atStartOfDay(REPORT_ZONE).toInstant().toEpochMilli(),
                day.plusDays(1).atStartOfDay(REPORT_ZONE).toInstant().toEpochMilli()), ResultWrappers.map()))
            .single()
            .map(row -> prefix + String.format(Locale.ROOT, "%03d", ((Number) row.get("next_number")).longValue()));
    }

    private Mono<Void> record(RepairOrderEntity order,RepairContext ctx,CreateRepairRequest request) {
        RepairProcessEntity process=new RepairProcessEntity();process.setId(IDGenerator.MD5.generate());process.setOrderId(order.getId());
        process.setTenantId(ctx.tenantId());process.setApplicationId(ctx.applicationId());process.setAction("create");process.setRequestId(process.getId());
        process.setActorId(ctx.userId());process.setActorName(ctx.userName());process.setAfterStatus(order.getStatus());process.setOrderVersion(order.getVersion());
        process.setDescription(request.getDescription());process.setAttachmentIds(request.getAttachmentIds());process.setCreateTime(System.currentTimeMillis());
        if(order.getCandidateRoleId()!=null)process.setDetails(Map.of("candidateRoleId",order.getCandidateRoleId(),"candidateSource",order.getCandidateSource()));
        return processes.insert(process).then();
    }
    private static String display(String custom,String source){return custom==null||custom.isBlank()?source:custom;}
}
