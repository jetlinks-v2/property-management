package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.entity.AggregateCollectionEntity;
import org.jetlinks.pro.property.finance.payment.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@Service
@RequiredArgsConstructor
public class AggregateCollectionService {
    private final FinanceScope scope;
    private final TemporaryService temporary;
    private final FundsService funds;
    private final ReactiveRepository<AggregateCollectionEntity, String> batches;
    private static final ObjectMapper JSON = new ObjectMapper();

    public record Item(String type, String subjectId, String standardId, String startDate,
                       String endDate, BigDecimal amount, String remark) {}
    public record Input(String companyId, String spaceId, String relationshipId, String payerName,
                        String paidAt, String method, String recordedId, BigDecimal total, List<Item> items) {}
    public record Submission(String requestId, String token, Input input) {}
    public record Preview(String token, String total) {}
    public record Line(String sourceType, String sourceId, String type, String customerId,
                       String companyName, String customerName, String fullName, String subjectName, String standardName,
                       String startDate, String endDate, String amount) {}
    public record Result(String id, String total, String companyId, String companyName,
                         String spaceId, String paidAt, List<Line> lines) {}

    public Mono<Preview> preview(String project, Input input, LocalDate date) {
        return check(project, input).then(Mono.defer(() -> quote(project, input, date)))
                .map(tokens -> new Preview(token(input, tokens), input.total().toPlainString()));
    }

    @Transactional
    public Mono<Result> collect(String project, Submission request, LocalDate date) {
        if (request == null || request.requestId() == null
                || !request.requestId().matches("[A-Za-z0-9_-]{8,100}") || request.token() == null
                || !request.token().matches("[a-f0-9]{64}"))
            return Mono.error(error("temporary_invalid", 400));
        var input = request.input();
        return check(project, input).then(scope.authenticated()).flatMap(auth -> {
            var id = PaymentRules.digest(encode(List.of(project, request.requestId())));
            var fingerprint = PaymentRules.digest(encode(List.of(input, request.token(), auth.getUser().getId())));
            return batches.findById(id)
                    .flatMap(batch -> {
                        if (!fingerprint.equals(batch.getRequestFingerprint()))
                            return Mono.<Result>error(error("temporary_preview_expired", 409));
                        return Mono.fromCallable(() -> JSON.readValue(batch.getResultJson(), Result.class));
                    })
                    .switchIfEmpty(Mono.defer(() -> quote(project, input, date)
                            .flatMap(tokens -> {
                                if (!token(input, tokens).equals(request.token()))
                                    return Mono.error(error("temporary_preview_expired", 409));
                                return post(project, input, id, tokens, date);
                            }).flatMap(result -> {
                                var batch = new AggregateCollectionEntity();
                                batch.setId(id);
                                InvoiceCompanyService.init(batch, auth);
                                batch.setProjectId(project);
                                batch.setSpaceId(input.spaceId());
                                batch.setRequestFingerprint(fingerprint);
                                batch.setAmount(input.total());
                                batch.setResultJson(encode(result));
                                return batches.insert(batch).thenReturn(result);
                            })));
        });
    }

    private Mono<Void> check(String project, Input input) {
        if (input == null || input.spaceId() == null || input.items() == null
                || input.items().isEmpty() || input.items().size() > 100
                || !PaymentRules.MANUAL_METHODS.contains(Objects.toString(input.method(), "")))
            return Mono.error(error("temporary_invalid", 400));
        BigDecimal sum = BigDecimal.ZERO;
        for (var item : input.items()) {
            if (item == null || FundRules.blank(item.subjectId())
                    || !Set.of("TEMPORARY", "ADVANCE", "DEPOSIT").contains(Objects.toString(item.type(), ""))
                    || !"TEMPORARY".equals(item.type()) && (item.standardId() != null
                            || item.startDate() != null || item.endDate() != null))
                return Mono.error(error("temporary_invalid", 400));
            sum = sum.add(TemporaryRules.money(item.amount()));
        }
        if (sum.compareTo(TemporaryRules.money(input.total())) != 0)
            return Mono.error(error("cashier_total_mismatch", 400));
        return scope.project(project, CrudAssetPermission.save)
                .then(AssetsHolder.assertPermission(AssetType.of("space"), input.spaceId(), CrudAssetPermission.save));
    }

    private Mono<List<String>> quote(String project, Input input, LocalDate date) {
        return Flux.fromIterable(input.items())
                .concatMap(item -> "TEMPORARY".equals(item.type())
                        ? temporary.preview(project, temporaryInput(input, item), date)
                                .map(TemporaryService.Preview::token)
                        : funds.preview(project, fundInput(input, item), date)
                                .map(FundsService.Preview::token))
                .collectList();
    }

    private Mono<Result> post(String project, Input input, String id, List<String> tokens, LocalDate date) {
        var credited = new HashSet<List<String>>();
        return Flux.range(0, input.items().size()).concatMap(index -> {
            var item = input.items().get(index);
            var key = "aggregate_" + id + "_" + index;
            var amount = TemporaryRules.money(item.amount()).toPlainString();
            if ("TEMPORARY".equals(item.type())) {
                var request = new TemporaryService.Submission(key, tokens.get(index), temporaryInput(input, item));
                return temporary.collect(project, request, date).map(detail -> {
                    var row = detail.lines().get(0);
                    return new Line("TEMP_PAYMENT", detail.payment().getId(), item.type(), row.getCustomerId(),
                            detail.payment().getCompanyName(), row.getCustomerName(), row.getFullName(), row.getSubjectName(), org.jetlinks.pro.property.finance.setting.SettingRules
                                    .standard(detail.payment().getSourceSnapshotJson()).getStandardName(),
                            item.startDate(), item.endDate(), amount);
                });
            }
            var topup = fundInput(input, item);
            // 同一账户在本事务内再次存入时，上一笔已经改变余额和版本。
            var current = credited.add(List.of(item.type(), item.subjectId()))
                    ? Mono.just(tokens.get(index))
                    : funds.preview(project, topup, date).map(FundsService.Preview::token);
            return current.flatMap(value -> funds.execute(project,
                    new FundsService.Submission(key, value, topup), date)).map(detail -> {
                var row = detail.entry();
                return new Line("FUND_TOPUP", row.getId(), item.type(), detail.account().getCustomerId(),
                        row.getCompanyName(), row.getCustomerName(), row.getFullName(), row.getSubjectName(), "", null, null, amount);
            });
        }).collectList().flatMap(lines -> {
            if (lines.size() != input.items().size() || lines.stream().map(Line::customerId).distinct().count() != 1)
                return Mono.error(error("document_sources_incompatible", 409));
            return Mono.just(new Result(id, TemporaryRules.money(input.total()).toPlainString(),
                    input.companyId(), lines.get(0).companyName(), input.spaceId(), input.paidAt(), lines));
        });
    }

    private static TemporaryInput temporaryInput(Input input, Item item) {
        var value = new TemporaryInput();
        value.setCompanyId(input.companyId());
        value.setSpaceId(input.spaceId());
        value.setRelationshipId(input.relationshipId());
        value.setPayerName(input.payerName());
        value.setPaidAt(input.paidAt());
        value.setSubjectId(item.subjectId());
        value.setStandardId(item.standardId());
        value.setStartDate(item.startDate());
        value.setEndDate(item.endDate());
        value.setAccountPeriod(input.paidAt() == null || input.paidAt().length() < 7 ? "" : input.paidAt().substring(0, 7));
        value.setRemark(item.remark());
        value.setAmount(item.amount());
        value.setTenders(List.of(new CashierInput.Tender(input.method(), input.recordedId(), item.amount())));
        return value;
    }

    private static FundsInput fundInput(Input input, Item item) {
        var value = new FundsInput();
        value.setAction("TOPUP");
        value.setType(item.type());
        value.setCompanyId(input.companyId());
        value.setSpaceId(input.spaceId());
        value.setRelationshipId(input.relationshipId());
        value.setPayerName(input.payerName());
        value.setOccurredAt(input.paidAt());
        value.setSubjectId(item.subjectId());
        value.setReason(item.remark());
        value.setAmount(item.amount());
        value.setMethod(input.method());
        value.setRecordedId(input.recordedId());
        return value;
    }

    private static String token(Input input, List<String> tokens) {
        if (tokens.size() != input.items().size()) throw error("temporary_invalid", 400);
        return PaymentRules.digest(encode(List.of(input, tokens)));
    }

    private static String encode(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException invalid) {
            throw error("temporary_invalid", 400);
        }
    }
}
