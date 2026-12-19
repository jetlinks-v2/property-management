package org.jetlinks.pro.property.base.service;

import lombok.RequiredArgsConstructor;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.crud.query.QueryHelper;
import org.jetlinks.pro.property.base.entity.PropertyUserEntity;
import org.jetlinks.pro.property.base.entity.PropertyUserOrganizationEntity;
import org.springframework.stereotype.Service;

import reactor.core.publisher.Mono;

import java.util.List;

@Service
@RequiredArgsConstructor
public class PropertyUserService {
    private final ReactiveRepository<PropertyUserEntity, String> users;
    private final ReactiveRepository<PropertyUserOrganizationEntity, String> organizations;
    private final PropertyUserScope scope;

    private Mono<QueryParamEntity> scoped(QueryParamEntity input) {
        var query = input.clone();
        query.setTotal(null);
        query.setPaging(true);
        query.setPageSize(Math.max(1, Math.min(200, query.getPageSize())));
        query.setPageIndex(Math.max(0, query.getPageIndex()));
        return scope.query(query);
    }

    public Mono<PagerResult<PropertyUserEntity>> query(QueryParamEntity input) {
        return scoped(input)
                .flatMap(query -> QueryHelper.queryPager(query, users::createQuery))
                .flatMap(
                        page ->
                                QueryHelper.transformPageResult(
                                        Mono.just(page), this::withOrganizations));
    }

    /** Excel 用户参考沿用统一资产范围；显式拒绝超限，不能截断可选用户。 */
    public Mono<List<PropertyUserEntity>> customerReferences() {
        return scoped(new QueryParamEntity())
                .flatMap(
                        query -> {
                            query.setPaging(false);
                            return users.createQuery()
                                    .setParam(query)
                                    .and("status", 1)
                                    .fetch()
                                    .take(10_001)
                                    .collectList()
                                    .map(
                                            rows -> {
                                                if (rows.size() > 10_000)
                                                    throw org.jetlinks.pro.property.base.excel
                                                            .ArchiveExcel.failure(
                                                            "reference_limit");
                                                return rows;
                                            });
                        });
    }

    /** 兼容旧版把账号写入姓名的记录；仅补全展示，不改写已保存的审计姓名快照。 */
    private Mono<List<PropertyUserEntity>> withOrganizations(List<PropertyUserEntity> list) {
        if (list.isEmpty()) return Mono.just(list);
        return organizations
                .createQuery()
                .in("userId", list.stream().map(PropertyUserEntity::getId).toList())
                .and("deleted", false)
                .fetch()
                .collectMultimap(PropertyUserOrganizationEntity::getUserId)
                .map(
                        byUser -> {
                            list.forEach(
                                    user ->
                                            user.setOrgList(
                                                    List.copyOf(
                                                            byUser.getOrDefault(
                                                                    user.getId(), List.of()))));
                            return list;
                        });
    }
}
