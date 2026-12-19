package org.jetlinks.pro.smartpark.repair.service;

import lombok.RequiredArgsConstructor;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.smartpark.repair.api.CreateRepairRequest;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairOptions;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairRequest;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairSource;
import org.jetlinks.pro.smartpark.repair.api.PatrolRepairTicket;
import org.jetlinks.pro.smartpark.repair.asset.RepairAssetType;
import org.jetlinks.pro.smartpark.repair.entity.PatrolRepairLinkEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairOrderEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;

@Service
@RequiredArgsConstructor
public class PatrolRepairTransaction {
    private final PatrolRepairLinks links;
    private final RepairContextProvider contexts;
    private final RepairDirectory directory;
    private final RepairConfigurationManager configurations;
    private final RepairConfigurationControllerAdapter options;
    private final RepairCreationService creation;

    Mono<PatrolRepairOptions> options(String project) {
        return contexts.current().flatMap(context -> options.options(project, List.of("category", "level"))
            .concatMap(option -> {
                if ("level".equals(option.kind())) return Mono.just(option);
                return configurations.enabled(option.id(), "category", project, context)
                    .flatMap(category -> configurations.categoryDepth(category, context, 1, null))
                    .filter(depth -> depth == 3).map(depth -> option);
            }).collectList().map(rows -> new PatrolRepairOptions(
                rows.stream().filter(row -> "category".equals(row.kind())).map(row -> new PatrolRepairOptions.Option(row.id(), row.name())).toList(),
                rows.stream().filter(row -> "level".equals(row.kind())).map(row -> new PatrolRepairOptions.Option(row.id(), row.name())).toList())));
    }

    /** 来源唯一键与报事的创建、办理记录同事务。 */
    @Transactional
    public Mono<PatrolRepairTicket> create(PatrolRepairLinkEntity link, PatrolRepairSource.Anomaly source,
                                           PatrolRepairRequest input) {
        String projectId = source.projectId();
        return contexts.current().flatMap(context -> directory.employee(context.personId()).flatMap(employee ->
            directory.project(projectId).flatMap(project ->
                configurations.enabled(input.categoryId(), "category", projectId, context).flatMap(category ->
                    configurations.categoryDepth(category, context, 1, null).flatMap(depth -> {
                        RepairFlowRules.require(depth == 3, "category_leaf_required");
                        return configurations.enabled(input.levelId(), "level", projectId, context);
                    }).flatMap(level -> options(projectId).flatMap(allowed -> {
                        RepairFlowRules.require(allowed.categories().stream().anyMatch(option -> category.getId().equals(option.id()))
                                && allowed.levels().stream().anyMatch(option -> level.getId().equals(option.id())), "configuration_invalid");
                        var request = new CreateRepairRequest();
                        request.setBusinessProjectId(projectId);
                        request.setCategoryId(category.getId());
                        request.setReportSource(1);
                        request.setPositionType(1);
                        request.setDescription(input.content().trim());
                        request.setContactName(context.userName());
                        request.setContactPhone(employee.getTelephone());
                        request.setLocation(source.pointName());
                        return options.options(projectId, List.of("channel"))
                            .filter(channel -> "巡更转报事".equals(channel.name()))
                            .singleOrEmpty()
                            .switchIfEmpty(Mono.error(new org.hswebframework.web.exception.BusinessException("error.repair.patrol_channel_missing", 400)))
                            .flatMap(channel -> configurations.enabled(channel.id(), "channel", projectId, context))
                            .flatMap(channel -> links.insert(link).then(creation.create(request, project, category, channel, context,
                                order -> {
                                    RepairIntakeService.applyFields(order, request);
                                    RepairWorkflowService.applyLevel(order, level);
                                    order.setRegisterPhone(employee.getTelephone());
                                    order.setIntakeIdentity("patrol");
                                    return Mono.empty();
                                }, order -> AssetsHolder.bindAssets(Flux.just(order), RepairAssetType.repairOrder, RepairOrderEntity::getId).then(), null)))
                            .flatMap(order -> {
                                link.setOrderId(order.getId());
                                return links.updateById(link.getId(), link).thenReturn(ticket(order, link.getNote()));
                            });
                    }))))));
    }

    static PatrolRepairTicket ticket(RepairOrderEntity order, String note) {
        return new PatrolRepairTicket(order.getId(), order.getNumber(), order.getApplicationId(), order.getStatus(),
                order.getCategoryName(), order.getLevelName(), order.getDescription(), order.getCreatorName(),
                order.getCreateTime(), note);
    }
}
