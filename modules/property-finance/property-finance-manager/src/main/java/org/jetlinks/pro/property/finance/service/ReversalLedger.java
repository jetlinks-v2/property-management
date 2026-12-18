package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;
import static org.jetlinks.pro.property.finance.service.InvoiceCompanyService.*;

import com.alibaba.fastjson.JSON;
import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.*;
import org.hswebframework.web.authorization.Authentication;
import org.jetlinks.pro.assets.*;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.payment.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static org.jetlinks.pro.property.finance.service.CorrectionService.*;

/** 返销申请按原收款单归组，聚合收款的所有资金来源必须同时可撤回。 */
@Service
@RequiredArgsConstructor
class ReversalLedger {
    private final ReactiveRepository<PaymentEntity, String> payments;
    private final ReactiveRepository<PaymentAllocationEntity, String> allocations;
    private final ReactiveRepository<ReceivableEntity, String> bills;
    private final ReactiveRepository<AggregateCollectionEntity, String> batches;
    private final ReactiveRepository<HandoverSourceEntity, String> handed;
    private final ReactiveRepository<FundEntryEntity, String> entries;
    private final ReactiveRepository<FundCreditEntity, String> credits;
    private final ReactiveRepository<FundAccountEntity, String> accounts;
    private final FinancialPeriodGate periods;
    private final ReversalDocuments documents;
    private final FundRevokeService funds;
    private final RefundSourceService sources;
    private final RefundLedger ledger;

    record Ref(String type, String id) {}
    private record Group(String key, List<Ref> refs, BigDecimal amount) {}
    private record Part(String space, String customer, String name, Item item, Ref document,
                        String snapshot, PaymentAllocationEntity allocation) {}

    Mono<Plan> prepare(String project, Input input, LocalDateTime now) {
        String type = switch (input.sourceType()) {
            case "ADVANCE", "DEPOSIT" -> "FUND_TOPUP";
            case "TEMPORARY", "RECEIVABLE" -> "TEMP_PAYMENT";
            default -> throw error("correction_invalid", 400);
        };
        var id = input.sourceId();
        var selected = new Ref(type, id);
        return batches.createQuery().where("projectId", project).and("deleted", false)
                .like("resultJson", "%" + id + "%").fetch().map(batch -> {
            var result = JSON.parseObject(batch.getResultJson(), AggregateCollectionService.Result.class);
            var refs = result.lines().stream().map(l -> new Ref(l.sourceType(), l.sourceId())).distinct().toList();
            return new Group("batch:" + batch.getId(), refs, batch.getAmount());
        }).filter(g -> g.refs().contains(selected)).singleOrEmpty()
                .defaultIfEmpty(new Group(type + ":" + id, List.of(new Ref(type, id)), null))
                .flatMap(group -> Flux.fromIterable(group.refs()).concatMap(ref -> {
                    boolean fund = "FUND_TOPUP".equals(ref.type());
                    return handed.createQuery().where("projectId", project).and("sourceType", fund ? "FUND" : "PAYMENT")
                            .and("sourceId", ref.id()).and("deleted", false).count()
                            .flatMapMany(n -> n > 0 ? Flux.error(error("reversal_blocked", 409))
                                    : fund ? fund(project, ref, now).flux() : payment(project, ref, now));
                }).collectList().flatMap(parts -> plan(project, group, parts, now)));
    }

    private Mono<Plan> plan(String project, Group group, List<Part> parts, LocalDateTime now) {
        if (parts.isEmpty() || parts.stream().map(Part::space).distinct().count() != 1)
            return Mono.error(error("reversal_blocked", 409));
        var first = parts.get(0);
        var items = parts.stream().map(Part::item).toList();
        var total = items.stream().map(item -> new BigDecimal(item.amount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (group.amount() != null && group.amount().compareTo(total) != 0)
            return Mono.error(error("reversal_blocked", 409));
        var refs = new LinkedHashMap<Ref, BigDecimal>();
        parts.forEach(p -> refs.merge(p.document(), new BigDecimal(p.item().amount()), BigDecimal::add));
        return documents.check(project, refs).map(docs -> {
            var token = PaymentRules.digest(CorrectionService.snapshot(List.of(group.key(), parts, docs)));
            var info = new Preview(token, first.item().number(), first.name(), first.customer(),
                    total.toPlainString(), items, docs.stream().map(doc -> doc.getPaperNumber() == null
                            ? doc.getDocumentNumber() : doc.getPaperNumber()).toList());
            return new Plan(group.key(), first.space(), info, (app, auth) ->
                    documents.release(project, docs, app.getReason(), now)
                            .thenMany(Flux.fromIterable(group.refs()).concatMap(ref ->
                                    "FUND_TOPUP".equals(ref.type())
                                            ? funds.reverseApproved(project, ref.id(), app.getReason(), now, auth)
                                            : reversePayment(project, ref.id(), parts, app, now, auth))).then());
        });
    }

    private Mono<Part> fund(String project, Ref ref, LocalDateTime now) {
        return entries.createQuery().setParam(locked()).where("projectId", project).and("id", ref.id())
                .and("deleted", false).and("action", "TOPUP").fetchOne().flatMap(e ->
                        permission(e.getSpaceId()).then(checkDate(project, e.getOccurredAt(), now))
                                .then(accounts.createQuery().setParam(locked()).where("projectId", project)
                                        .and("deleted", false).and("id", e.getAccountId()).fetchOne())
                                .flatMap(account -> credits.createQuery().setParam(locked()).where("projectId", project)
                                        .and("accountId", account.getId()).and("entryId", e.getId())
                                        .and("deleted", false).fetchOne().map(c -> {
                                            if (!PaymentRules.MANUAL_METHODS.contains(e.getMethod())
                                                    || e.getCashAmount().compareTo(e.getAmount()) != 0
                                                    || e.getAmount().signum() <= 0 || positive(account.getRefundReservedAmount())
                                                    || account.getBalance().compareTo(e.getAmount()) < 0
                                                    || c.getRemainingAmount().compareTo(e.getAmount()) != 0
                                                    || Boolean.TRUE.equals(c.getMonthClosed()) || Boolean.TRUE.equals(c.getDayClosed()))
                                                throw error("reversal_blocked", 409);
                                            var item = new Item(e.getBillNo(), e.getSubjectName(), e.getAmount().toPlainString(),
                                                    e.getMethodText(), e.getOccurredAt());
                                            return new Part(e.getSpaceId(), e.getCustomerName(), e.getFullName(), item, ref,
                                                    JSON.toJSONString(List.of(e, account, c)), null);
                                        }))).switchIfEmpty(Mono.error(error("reversal_blocked", 409)));
    }

    private Mono<Void> checkDate(String project, String date, LocalDateTime now) {
        var at = LocalDateTime.parse(date);
        if (at.isAfter(now.plusSeconds(1))) return Mono.error(error("reversal_blocked", 409));
        return periods.assertOpen(project, at.toLocalDate());
    }

    private Flux<Part> payment(String project, Ref ref, LocalDateTime now) {
        return payments.createQuery().setParam(locked()).where("projectId", project).and("id", ref.id())
                .and("deleted", false).and("status", "SUCCEEDED").fetchOne()
                .switchIfEmpty(Mono.error(error("reversal_blocked", 409))).flatMapMany(p ->
                    checkDate(project, p.getPaidAt(), now).thenMany(allocations.createQuery()
                            .setParam(locked()).where("paymentId", p.getId()).and("projectId", project)
                            .and("deleted", false).fetch().sort(Comparator.comparing(PaymentAllocationEntity::getId))).collectList().flatMapMany(lines -> {
                        if (lines.isEmpty() || lines.stream().map(PaymentAllocationEntity::getAmount)
                                .reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(p.getAmount()) != 0)
                            return Flux.error(error("reversal_blocked", 409));
                        return Flux.fromIterable(lines).concatMap(l -> {
                            if (!PaymentRules.MANUAL_METHODS.contains(l.getMethod()) || positive(l.getRefundedAmount())
                                    || positive(l.getRefundReservedAmount()) || !positive(l.getAmount()))
                                return Mono.error(error("reversal_blocked", 409));
                            var item = new Item(p.getBillNo(), l.getSubjectName(), l.getAmount().toPlainString(),
                                    l.getMethodText(), p.getPaidAt());
                            var receipt = l.getReceivableId() == null ? ref : new Ref("RECEIVABLE", l.getReceivableId());
                            Mono<String> version = l.getReceivableId() == null ? Mono.just("") :
                                    bills.createQuery().setParam(locked()).where("projectId", project)
                                            .and("id", l.getReceivableId()).and("deleted", false).fetchOne()
                                            .filter(b -> !Boolean.TRUE.equals(b.getFinancialClosed()) && !Boolean.TRUE.equals(b.getFrozen())
                                                    && b.getWriteOffAmount() == null && !Boolean.TRUE.equals(b.getChargeLocked()))
                                            .map(b -> b.getVersion().toString())
                                            .switchIfEmpty(Mono.error(error("reversal_blocked", 409)));
                            return permission(l.getSpaceId()).then(version).map(v -> new Part(l.getSpaceId(),
                                    l.getCustomerName(), l.getFullName(), item, receipt, v + JSON.toJSONString(p), l));
                        });
                    }));
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    private Mono<Void> reversePayment(String project, String id, List<Part> parts, CorrectionEntity app,
                                      LocalDateTime now, Authentication auth) {
        var input = new RefundInput();
        input.setRefundedAt(now.toString());
        input.setItems(parts.stream().map(Part::allocation).filter(Objects::nonNull)
                .filter(l -> id.equals(l.getPaymentId())).map(l -> new RefundInput.Item(l.getId(), l.getVersion())).toList());
        return payments.createQuery().where("projectId", project).and("id", id).fetchOne()
                .switchIfEmpty(Mono.error(error("reversal_blocked", 409))).flatMap(p -> {
                    input.setCompanyId(p.getCompanyId());
                    return sources.load(project, input, true).flatMap(original ->
                            Flux.fromIterable(original.lines()).concatMap(l -> {
                                var row = new RefundEntity();
                                row.setId(UUID.randomUUID().toString());
                                init(row, auth);
                                row.setBillNo(FinanceDocumentNumbers.next("FX"));
                                row.setDestination("REVERSAL");
                                row.setProjectId(project);
                                row.setCompanyId(p.getCompanyId());
                                row.setCompanyName(p.getCompanyName());
                                row.setRequestFingerprint(PaymentRules.digest(app.getId() + l.getId()));
                                row.setStatus("SUCCEEDED");
                                row.setReceiverName(Objects.toString(p.getPayerName(), l.getCustomerName()));
                                row.setRefundedAt(input.getRefundedAt());
                                row.setAmount(l.getAmount());
                                row.setMethod(l.getMethod());
                                row.setMethodText(l.getMethodText());
                                row.setRecordedId(l.getRecordedId());
                                row.setBankId(l.getBankId());
                                row.setBankName(l.getBankName());
                                row.setBankAccount(l.getBankAccount());
                                row.setReason("返销 " + p.getBillNo() + " · " + app.getReason());
                                var single = new RefundInput();
                                single.setCompanyId(p.getCompanyId());
                                single.setRefundedAt(input.getRefundedAt());
                                single.setItems(List.of(new RefundInput.Item(l.getId(), l.getVersion())));
                                return sources.load(project, single, true).flatMap(locked ->
                                        ledger.persist(row, locked, List.of(new RefundRules.Share(l.getId(), l.getAmount())), auth));
                            }).then());
                });
    }
}
