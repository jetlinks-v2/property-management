package org.jetlinks.pro.property.finance.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.executor.SqlRequests;
import org.hswebframework.ezorm.rdb.executor.wrapper.ResultWrappers;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.ezorm.rdb.operator.DatabaseOperator;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.entity.CorrectionEntity;
import org.jetlinks.pro.property.finance.entity.ReceivableChangeEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import reactor.core.publisher.Mono;

import java.util.*;

/** 两类申请分别约束项目、空间，再统一筛选、排序和分页。 */
@Service
@RequiredArgsConstructor
public class ReceivableApprovalQuery {
    private final FinanceScope scope;
    private final DatabaseOperator database;
    private final ReactiveRepository<ReceivableChangeEntity, String> changes;
    private final ReactiveRepository<CorrectionEntity, String> corrections;

    public record Filter(int pageIndex, int pageSize, String status, String operation, String search) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Mono<PagerResult<Map<String, Object>>> query(String project, Filter filter) {
        var change = scoped(project, filter.status());
        var correction = scoped(project, filter.status());
        correction.toQuery().and("kind", "writeOff");
        return scope.project(project, CrudAssetPermission.read)
                .then(FinanceSpaceQuery.inject(change, changes, CrudAssetPermission.read))
                .flatMap(a -> FinanceSpaceQuery.inject(correction, corrections, CrudAssetPermission.read)
                        .flatMap(b -> page(a, b, filter)));
    }

    private QueryParamEntity scoped(String project, String status) {
        var q = new QueryParamEntity();
        q.setPaging(false);
        q.toQuery().and("projectId", project).and("deleted", false);
        if (status != null && !"ALL".equals(status)) q.toQuery().and("status", status);
        return q;
    }

    private Mono<PagerResult<Map<String, Object>>> page(QueryParamEntity a, QueryParamEntity b, Filter filter) {
        var first = changes.nativeQuery().select("id", "version", "status", "operation", "fullName",
                "customerName", "subjectName", "reason", "applicantName", "createTime", "reviewReason",
                "reviewedName", "reviewedAt").setParam(a).getSql();
        var second = corrections.nativeQuery().select("id", "version", "status", "detailJson", "reason",
                "applicant", "createTime", "reviewReason", "reviewer", "modifyTime", "amount",
                "sourceNo").setParam(b).getSql();
        List<Object> args = new ArrayList<>(Arrays.asList(first.getParameters()));
        args.addAll(Arrays.asList(second.getParameters()));
        String from = """
                from (
                  select c."id", c."version", c."status", c."operation", c."fullName",
                         c."customerName", c."subjectName", c."reason", c."applicantName",
                         c."createTime", c."reviewReason", c."reviewedName", c."reviewedAt",
                         null as "sourceNo", null as "amount", null as "originalAmount", null as "paidAmount"
                  from (%s) c
                  union all
                  select w."id", w."version", w."status", 'WRITE_OFF', w.info->>'fullName',
                         w.info->>'customer', w.info->'items'->0->>'subject', w."reason", w."applicant",
                         w."createTime", w."reviewReason", w."reviewer",
                         case when w."status"<>'PENDING' then w."modifyTime" end,
                         w."sourceNo", cast(w."amount" as text), w.info->'items'->0->>'amount',
                         w.info->'items'->0->>'method'
                  from (select x.*, cast(x."detailJson" as jsonb) as info from (%s) x) w
                ) approvals where 1=1
                """.formatted(first.getSql(), second.getSql());
        if (filter.operation() != null && !"ALL".equals(filter.operation())) {
            from += " and \"operation\" = ?";
            args.add(filter.operation());
        }
        if (filter.search() != null && !filter.search().isBlank()) {
            from += " and \"fullName\" ilike ?";
            args.add("%" + filter.search().strip() + "%");
        }
        var page = new QueryParamEntity();
        page.setPageIndex(Math.max(0, filter.pageIndex()));
        page.setPageSize(Math.max(1, Math.min(200, filter.pageSize())));
        var count = SqlRequests.of("select count(*) as total " + from, args.toArray());
        args.add((long) page.getPageIndex() * page.getPageSize());
        args.add(page.getPageSize());
        var data = SqlRequests.of("select * " + from
                + " order by \"createTime\" desc, \"id\" desc offset ? rows fetch next ? rows only", args.toArray());
        return database.sql().reactive().select(count, ResultWrappers.map()).single()
                .flatMap(row -> database.sql().reactive().select(data, ResultWrappers.map()).collectList()
                        .map(rows -> PagerResult.of(((Number) row.get("total")).intValue(), rows, page)));
    }
}
