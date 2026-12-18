package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;

import lombok.RequiredArgsConstructor;

import org.hswebframework.ezorm.core.param.SqlTerm;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.*;
import org.hswebframework.web.crud.query.QueryHelper;
import org.jetlinks.core.trace.MonoTracer;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.document.DocumentRules;
import org.jetlinks.pro.property.finance.entity.*;
import org.springframework.stereotype.Service;

import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.*;

/** 可开具来源只从规范应收/临时主单读取；分页前授权，分页后复用冻结快照与精确额度校验。 */
@Service
@RequiredArgsConstructor
public class DocumentCandidateService {
    private final FinanceScope scope;
    private final DocumentQueryScope visibility;
    private final DocumentSourceService sources;
    private final DocumentRuleService settings;
    private final DocumentRules rules;
    private final ReactiveRepository<ReceivableEntity, String> bills;
    private final ReactiveRepository<PaymentEntity, String> payments;
    private final ReactiveRepository<PaymentAllocationEntity, String> lines;
    private final ReactiveRepository<FundEntryEntity, String> fundEntries;

    private final ReactiveRepository<AggregateCollectionEntity, String> batches;
    private static final ObjectMapper JSON = new ObjectMapper();

    // 批次只做导航，开具仍提交原始流水。候选过滤与普通收款共用同一额度条件。
    private static final String TEMP_PAID = """
            id in (select payment_id from pm_fin_payment_line
              where project_id=? and deleted=false
              group by payment_id having
              sum(case when method in ('1','2','3','4') then
                greatest(amount-refunded_amount-coalesce(refund_reserved_amount,0),0)
                else 0 end) > sum(coalesce(invoice_occupied_amount,0)))
            """;
    private static final String FUND_PAID = """
            amount=cash_amount and method in ('1','2','3','4') and id in (
                select entry_id from pm_fin_fund_credit where project_id=? and deleted=false
                and remaining_amount=original_amount
                and original_amount>coalesce(invoice_occupied_amount,0))
            """;

    public record Batch(String id, String paidAt, String total, int originalCount, List<View> lines) {}

    public Mono<PagerResult<Batch>> aggregateReceipts(String project, Input input, LocalDateTime now) {
        return scope.project(project, CrudAssetPermission.save).then(Mono.defer(() -> {
            validate("RECEIPT", input, now, Set.of("AGGREGATE"));
            var q = page(input);
            q.toQuery().and("projectId", project).and("deleted", false);
            if (input.companyId() != null)
                q.toQuery().accept(SqlTerm.of("cast(result_json as jsonb)->>'companyId' = ?", input.companyId()));
            if (input.customerId() != null)
                q.toQuery().accept(SqlTerm.of("cast(result_json as jsonb)->'lines'->0->>'customerId' = ?", input.customerId()));
            if (input.spaceIds() != null && !input.spaceIds().isEmpty())
                q.toQuery().in("spaceId", input.spaceIds());
            if (input.keywords() != null && !input.keywords().isBlank()) {
                var word = "%" + input.keywords().trim() + "%";
                q.toQuery().accept(SqlTerm.of("""
                        exists (select 1 from jsonb_array_elements(cast(result_json as jsonb)->'lines') line
                          where line->>'fullName' ilike ? or line->>'customerName' ilike ?
                            or line->>'subjectName' ilike ?)
                        """, word, word, word));
            }
            q.toQuery().accept(SqlTerm.of("""
                    exists (select 1 from jsonb_array_elements(cast(result_json as jsonb)->'lines') x(item)
                      where (x.item->>'sourceType'='TEMP_PAYMENT' and x.item->>'sourceId' in
                        (select id from pm_fin_payment where project_id=? and deleted=false
                         and source_type='TEMPORARY' and status='SUCCEEDED' and %s))
                      or (x.item->>'sourceType'='FUND_TOPUP' and x.item->>'sourceId' in
                        (select id from pm_fin_fund_entry where project_id=? and deleted=false
                         and action='TOPUP' and %s)))
                    """.formatted(TEMP_PAID, FUND_PAID), project, project, project, project));
            return visibility.inject(q, batches, CrudAssetPermission.save)
                    .flatMap(secured -> settings.effective(project, false)
                            .flatMap(rule -> QueryHelper.queryPager(secured, batches::createQuery)
                                    .flatMap(page -> Flux.fromIterable(page.getData())
                                            .concatMap(row -> batch(project, row, rule, now))
                                            .collectList()
                                            .flatMap(rows -> {
                                                if (rows.stream().allMatch(row -> !row.lines().isEmpty()))
                                                    return Mono.just(PagerResult.of(page.getTotal(), rows, secured));
                                                // 分页查询与明细复核之间可能发生开具或退款。重新按可开批次计数，补齐当前页。
                                                return availablePage(project, secured, rule, now);
                                            }))));
        }));
    }

    private Mono<PagerResult<Batch>> availablePage(String project, QueryParamEntity query,
            DocumentRuleService.View rule, LocalDateTime now) {
        var all = query.clone();
        all.setPaging(false);
        long start = (long) query.getPageIndex() * query.getPageSize();
        var items = new ArrayList<Batch>();
        return batches.createQuery().setParam(all).fetch()
                .concatMap(row -> batch(project, row, rule, now), 1)
                .filter(row -> !row.lines().isEmpty())
                .index()
                .doOnNext(entry -> {
                    if (entry.getT1() >= start && items.size() < query.getPageSize()) items.add(entry.getT2());
                })
                .count()
                .map(total -> PagerResult.of(Math.toIntExact(total), items, query));
    }

    private Mono<Batch> batch(String project, AggregateCollectionEntity row,
                              DocumentRuleService.View rule, LocalDateTime now) {
        return Mono.fromCallable(() -> JSON.readValue(row.getResultJson(), AggregateCollectionService.Result.class))
                .flatMap(result -> {
                    var temporary = new HashSet<String>();
                    var funds = new HashSet<String>();
                    for (var line : result.lines()) {
                        if ("TEMP_PAYMENT".equals(line.sourceType())) temporary.add(line.sourceId());
                        else if ("FUND_TOPUP".equals(line.sourceType())) funds.add(line.sourceId());
                        else return Mono.error(error("document_source_snapshot_invalid", 409));
                    }
                    Flux<String> paid = temporary.isEmpty() ? Flux.empty() : payments.createQuery()
                            .where("projectId", project).and("deleted", false).in("id", temporary)
                            .and("sourceType", "TEMPORARY").and("status", "SUCCEEDED")
                            .accept(SqlTerm.of(TEMP_PAID, project)).fetch().map(p -> "TEMP_PAYMENT:" + p.getId());
                    Flux<String> credits = funds.isEmpty() ? Flux.empty() : fundEntries.createQuery()
                            .where("projectId", project).and("deleted", false).in("id", funds)
                            .and("action", "TOPUP").accept(SqlTerm.of(FUND_PAID, project))
                            .fetch().map(f -> "FUND_TOPUP:" + f.getId());
                    return paid.concatWith(credits).collectList().flatMap(ids -> {
                        var refs = result.lines().stream()
                                .filter(line -> ids.contains(line.sourceType() + ":" + line.sourceId()))
                                .map(line -> new DocumentSourceService.Reference(line.sourceType(), line.sourceId()))
                                .toList();
                        return views(project, "RECEIPT", refs, rule, now)
                                .map(lines -> new Batch(row.getId(), result.paidAt(), row.getAmount().toPlainString(),
                                        result.lines().size(), lines.stream().filter(View::selectable).toList()));
                    });
                });
    }

    public Mono<PagerResult<View>> query(
            String project, String type, Input input, LocalDateTime now) {
        return scope.project(project, CrudAssetPermission.save)
                .then(
                        Mono.defer(
                                () -> {
                                    validate(type, input, now, Set.of("RECEIVABLE", "TEMP_PAYMENT", "FUND_TOPUP"));
                                    return settings.effective(project, false)
                                            .flatMap(
                                                    rule ->
                                                            "RECEIVABLE".equals(input.sourceType())
                                                                    ? receivables(
                                                                            project, type, input,
                                                                            rule, now)
                                                                    : "FUND_TOPUP"
                                                                                    .equals(
                                                                                            input
                                                                                                    .sourceType())
                                                                            ? originalFunds(
                                                                                    project, type,
                                                                                    input, rule,
                                                                                    now)
                                                                            : temporary(
                                                                                    project, type,
                                                                                    input, rule,
                                                                                    now));
                                }))
                .as(MonoTracer.create("property.finance.document.sources"));
    }

    private Mono<PagerResult<View>> receivables(
            String project,
            String type,
            Input input,
            DocumentRuleService.View rule,
            LocalDateTime now) {
        var q = page(input);
        q.toQuery()
                .and("projectId", project)
                .and("deleted", false)
                .nest()
                .isNull("split")
                .or()
                .is("split", false)
                .end();
        q.toQuery().accept(SqlTerm.of("""
                id in (select b.id from pm_fin_receivable b
                  join pm_fin_payment_line l on l.receivable_id=b.id and l.project_id=b.project_id
                  join pm_fin_payment p on p.id=l.payment_id and p.project_id=l.project_id
                  where b.project_id=? and l.deleted=false and p.deleted=false
                    and p.status='SUCCEEDED' and l.method in ('1','2','3','4')
                  group by b.id, b.actual_receivable_amount, b.invoice_occupied_amount
                  having least(b.actual_receivable_amount,
                    sum(greatest(l.amount-l.refunded_amount-coalesce(l.refund_reserved_amount,0),0)))
                    > coalesce(b.invoice_occupied_amount,0))
                """, project));
        filters(q, input);
        // 标准/公司只取历史JSON快照，不用当前标准关联替换。当前服务的业务数据库为PostgreSQL。
        if (input.companyId() != null)
            q.toQuery()
                    .accept(
                            SqlTerm.of(
                                    "cast(snapshot_json as jsonb) -> 'standard' ->> 'companyId' ="
                                            + " ?",
                                    input.companyId()));
        return visibility
                .inject(q, bills, CrudAssetPermission.save)
                .flatMap(
                        secured ->
                                QueryHelper.transformPageResult(
                                        QueryHelper.queryPager(secured, bills::createQuery),
                                        rows ->
                                                views(
                                                        project,
                                                        type,
                                                        rows.stream()
                                                                .map(
                                                                        row ->
                                                                                new DocumentSourceService
                                                                                        .Reference(
                                                                                        "RECEIVABLE",
                                                                                        row
                                                                                                .getId()))
                                                                .toList(),
                                                        rule,
                                                        now)));
    }

    private Mono<PagerResult<View>> temporary(
            String project,
            String type,
            Input input,
            DocumentRuleService.View rule,
            LocalDateTime now) {
        var match = new QueryParamEntity();
        match.setPaging(false);
        match.toQuery().and("projectId", project).and("deleted", false);
        filters(match, input);
        var matching = lines.nativeQuery().select("paymentId").setParam(match).getSql();
        return visibility
                .payments(project)
                .flatMap(
                        permitted -> {
                            var q = page(input);
                            q.toQuery()
                                    .and("projectId", project)
                                    .and("deleted", false)
                                    .and("sourceType", "TEMPORARY")
                                    .and("status", "SUCCEEDED")
                                    .accept(permitted)
                                    .accept(
                                            SqlTerm.of(
                                                    "id in (" + matching.getSql() + ")",
                                                    matching.getParameters()));
                            q.toQuery().accept(SqlTerm.of(TEMP_PAID, project));
                            if (input.companyId() != null)
                                q.toQuery().and("companyId", input.companyId());
                            return QueryHelper.transformPageResult(
                                    QueryHelper.queryPager(q, payments::createQuery),
                                    rows ->
                                            views(
                                                    project,
                                                    type,
                                                    rows.stream()
                                                            .map(
                                                                    row ->
                                                                            new DocumentSourceService
                                                                                    .Reference(
                                                                                    "TEMP_PAYMENT",
                                                                                    row.getId()))
                                                            .toList(),
                                                    rule,
                                                    now));
                        });
    }

    private Mono<List<View>> views(
            String project,
            String type,
            List<DocumentSourceService.Reference> refs,
            DocumentRuleService.View rule,
            LocalDateTime now) {
        if (refs.isEmpty()) return Mono.just(List.of());
        // 损坏快照、权限或来源失败明确拒绝整次查询，不静默跳过后伪装成成功空页。
        return sources.load(project, refs, false)
                .map(rows -> rows.stream().map(row -> view(type, row, rule, now)).toList());
    }

    private Mono<PagerResult<View>> originalFunds(
            String project,
            String type,
            Input input,
            DocumentRuleService.View rule,
            LocalDateTime now) {
        var q = page(input);
        q.toQuery()
                .and("projectId", project)
                .and("deleted", false)
                .and("action", "TOPUP")
                .accept(SqlTerm.of("RECEIPT".equals(type)
                        ? "cast(document_snapshot_json as jsonb) ->> 'fundType' in ('ADVANCE','DEPOSIT')"
                        : "cast(document_snapshot_json as jsonb) ->> 'fundType' = 'ADVANCE' and cast(document_snapshot_json as jsonb) -> 'subject' is null"))
                .gt("amount", 0);
        q.toQuery().accept(SqlTerm.of(FUND_PAID, project));
        // 客户ID来自每笔存入的不可变快照，不能关联到可变账户的当前客户或标准。
        if (input.customerId() != null)
            q.toQuery()
                    .accept(
                            SqlTerm.of(
                                    "cast(document_snapshot_json as jsonb) ->> 'customerId' = ?",
                                    input.customerId()));
        if (input.companyId() != null) q.toQuery().and("companyId", input.companyId());
        if (input.spaceIds() != null && !input.spaceIds().isEmpty())
            q.toQuery().in("spaceId", input.spaceIds());
        if (input.keywords() != null && !input.keywords().isBlank()) {
            var keyword = "%" + input.keywords().trim() + "%";
            q.toQuery()
                    .nest()
                    .like("fullName", keyword)
                    .or()
                    .like("customerName", keyword)
                    .or()
                    .like("subjectName", keyword)
                    .end();
        }
        // 已消费原存入不再是候选。SQL只使用本财务模块的控制账，不跨基础表。
        q.toQuery()
                .accept(
                        SqlTerm.of(
                                "id in (select entry_id from pm_fin_fund_credit where project_id ="
                                        + " ? and deleted = false and remaining_amount ="
                                        + " original_amount)",
                                project));
        return visibility
                .inject(q, fundEntries, CrudAssetPermission.save)
                .flatMap(
                        secured ->
                                QueryHelper.transformPageResult(
                                        QueryHelper.queryPager(secured, fundEntries::createQuery),
                                        rows ->
                                                views(
                                                        project,
                                                        type,
                                                        rows.stream()
                                                                .map(
                                                                        row ->
                                                                                new DocumentSourceService
                                                                                        .Reference(
                                                                                        "FUND_TOPUP",
                                                                                        row
                                                                                                .getId()))
                                                                .toList(),
                                                        rule,
                                                        now)));
    }

    private View view(
            String type,
            DocumentSourceService.Source row,
            DocumentRuleService.View rule,
            LocalDateTime now) {
        String unavailable = null;
        if (row.issuableAmount().signum() == 0)
            unavailable = "error.property_finance_document_quota_insufficient";
        else if ("INVOICE".equals(type)
                && !rules.withinTime(row.paidAt(), now, rule.timeLimitType(), rule.limitDays()))
            unavailable = "error.property_finance_document_expired";
        return new View(
                row.canonical().type(),
                row.canonical().id(),
                row.spaceId(),
                row.fullName(),
                row.customerId(),
                row.customerName(),
                row.subjectName(),
                row.standardName(),
                row.startDate(),
                row.endDate(),
                row.tax().companyId(),
                row.tax().companyName(),
                row.allowedAmount().toPlainString(),
                row.collectedAmount().toPlainString(),
                row.issuableAmount().toPlainString(),
                row.paidAt() == null ? null : row.paidAt().toString(),
                row.tax().taxRate(),
                row.tax().goodsCode(),
                unavailable == null,
                unavailable,
                row.fund() == null ? null : row.fund().account().getType());
    }

    private static void filters(QueryParamEntity q, Input input) {
        if (input.customerId() != null) q.toQuery().and("customerId", input.customerId());
        if (input.spaceIds() != null && !input.spaceIds().isEmpty())
            q.toQuery().in("spaceId", input.spaceIds());
        if (input.keywords() != null && !input.keywords().isBlank()) {
            var words = "%" + input.keywords().trim() + "%";
            q.toQuery()
                    .nest()
                    .like("fullName", words)
                    .or()
                    .like("customerName", words)
                    .or()
                    .like("subjectName", words)
                    .end();
        }
    }

    private static QueryParamEntity page(Input input) {
        var q = new QueryParamEntity();
        q.setPageIndex(input.pageIndex() == null ? 0 : Math.max(0, input.pageIndex()));
        q.setPageSize(input.pageSize() == null ? 12 : Math.min(200, Math.max(1, input.pageSize())));
        q.setPaging(true);
        q.setForUpdate(false);
        q.toQuery().orderByDesc("createTime").orderByDesc("id");
        return q;
    }

    private static void validate(String type, Input input, LocalDateTime now, Set<String> allowed) {
        DocumentStore.validateType(type);
        if (input == null
                || now == null
                || !allowed.contains(Objects.toString(input.sourceType(), ""))
                || input.companyId() != null && !id(input.companyId())
                || input.customerId() != null && !id(input.customerId())
                || input.keywords() != null && input.keywords().length() > 255
                || input.spaceIds() != null
                        && (input.spaceIds().size() > 1000
                                || input.spaceIds().stream().anyMatch(room -> !id(room))))
            throw error("document_candidate_invalid", 400);
    }

    private static boolean id(String value) {
        return value != null
                && !value.isBlank()
                && value.length() <= 64
                && value.equals(value.trim());
    }

    public record Input(
            String sourceType,
            String companyId,
            String customerId,
            List<String> spaceIds,
            String keywords,
            Integer pageIndex,
            Integer pageSize) {}

    public record View(
            String sourceType,
            String sourceId,
            String spaceId,
            String fullName,
            String customerId,
            String customerName,
            String subjectName,
            String standardName,
            String startDate,
            String endDate,
            String companyId,
            String companyName,
            String allowedAmount,
            String paidAmount,
            String availableAmount,
            String paidAt,
            String taxRate,
            String goodsCode,
            boolean selectable,
            String unavailableCode,
            String fundType) {}
}
