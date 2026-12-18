package org.jetlinks.pro.smartpark.repair.service;

import lombok.AllArgsConstructor;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.DimensionInfo;
import org.jetlinks.pro.assets.scope.AssetScopeContext;
import org.jetlinks.pro.authorize.BusinessApplicationDimension;
import org.jetlinks.pro.assets.impl.supports.OrgAssetsAccessSupport;
import org.jetlinks.pro.assets.impl.terms.DimensionAssetsTerm;
import org.jetlinks.pro.assets.impl.terms.DimensionAssetsTermBuilder;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.util.List;
import org.jetlinks.pro.smartpark.repair.entity.RepairExportEntity;

/**
 * 导出记录查询与下载元数据的唯一范围入口，关联创建人的平台用户资产。
 * 使用实时组织绑定和维度闭包，取同组织及下级员工与用户资产读取范围的交集；
 * 保留个人记录入口，并强制当前租户、应用。文件内工单的下载授权另行逐批复核。
 */
@Component @AllArgsConstructor
public class RepairExportScope {
    private final RepairExportRepository exports;

    private record Access(Authentication authentication,AssetsHolder holder,AssetScopeContext context) {}

    private Mono<Access> current(RepairContext context,String action) {
        // 平台在每次请求中激活应用身份。用户目录的用户资产权限与本人访问工单的权限无关。
        return Mono.zip(Authentication.currentReactive(),AssetScopeContext.currentReactive(),AssetsHolder.currentReactive())
            .filter(current -> current.getT1().getUser().getId().equals(context.userId())
                && current.getT2().getScope(BusinessApplicationDimension.TYPE)
                    .filter(scope -> scope.id().equals(context.applicationId())).isPresent()
                && current.getT1().hasPermission("repair-order",action))
            .map(current -> new Access(current.getT1(),current.getT3(),current.getT2()))
            .switchIfEmpty(Mono.error(AccessDenyException::new));
    }

    public Mono<AssetsHolder> holder(RepairContext context) {
        return current(context,"export").map(Access::holder);
    }

    public Mono<QueryParamEntity> inject(QueryParamEntity query,RepairContext context,String action) {
        return current(context,action).flatMap(accessScope -> {
            List<DimensionInfo> organizations=accessScope.authentication().getDimensions("org").stream()
                .filter(dimension -> dimension.getOption(OrgAssetsAccessSupport.IS_DIRECT)
                    .map(value -> Boolean.TRUE.equals(value) || "true".equals(value.toString())).orElse(false))
                .map(dimension -> DimensionInfo.of("org",dimension.getId())).toList();
            // s_user 和用户资产属于认证库。只读取当前应用导出创建人，再按200个候选批次远程核验。
            return exports.createQuery().where("applicationId",context.applicationId())
                .and("tenantId",context.tenantId()).fetch()
                .map(RepairExportEntity::getCreatorId).distinct().take(100001).collectList()
                .flatMap(creators -> {
                    RepairFlowRules.require(creators.size()<=100000,"export_limit");
                    // 本人的导出元数据不依赖用户目录授权，候选仅来自当前租户和应用。
                    Flux<String> own=creators.contains(context.userId())?Flux.just(context.userId()):Flux.empty();
                    Flux<String> others=organizations.isEmpty()?Flux.empty():Flux.fromIterable(creators)
                        .filter(creator -> !context.userId().equals(creator)).buffer(200)
                        .concatMap(batch -> readableCreators(batch,organizations,accessScope));
                    return own.concatWith(others).collectList();
                }).map(ids -> {
                    QueryParamEntity scoped=query.clone().toNestQuery().and("applicationId",context.applicationId())
                        .and("tenantId",context.tenantId()).getParam();
                    // 远程空授权必须为空范围，不能把空IN省略成全量导出记录。
                    scoped.toNestQuery(nest -> {
                        if(ids.isEmpty())nest.isNull("creatorId").notNull("creatorId");
                        else nest.in("creatorId",ids);
                    });
                    return scoped;
                });
        });
    }
    /** 保留当前身份与应用scope，组织闭包和user/read均由认证服务在所属数据库解析。 */
    private Flux<String> readableCreators(List<String> batch,List<DimensionInfo> organizations,Access active) {
        DimensionAssetsTerm term=DimensionAssetsTerm.of(organizations,"user");
        term.setClosure(true);
        var query=QueryParamEntity.newQuery().where("id",DimensionAssetsTermBuilder.termType,term).in("id",batch).getParam();
        query.setPaging(false);query.setIncludes(java.util.Set.of("id"));
        var command=org.jetlinks.sdk.server.commons.cmd.QueryListCommand.of(org.jetlinks.sdk.server.auth.UserInfo.class);
        command.withQueryParam(query);
        return term.applyContext().thenMany(org.jetlinks.pro.command.CommandSupportManagerProviders
            .getCommandSupport("authService:user-directory")
            .switchIfEmpty(Mono.error(new org.hswebframework.web.exception.BusinessException.NoStackTrace("error.repair.directory_unavailable",503)))
            .flatMapMany(support -> support.execute(command)))
            .map(org.jetlinks.sdk.server.auth.UserInfo::getId).filter(batch::contains).distinct()
            .timeout(java.time.Duration.ofSeconds(10))
            .contextWrite(c -> c.put(Authentication.class,active.authentication()).put(AssetsHolder.class,active.holder()))
            .contextWrite(AssetScopeContext.replace(active.context()));
    }

}
