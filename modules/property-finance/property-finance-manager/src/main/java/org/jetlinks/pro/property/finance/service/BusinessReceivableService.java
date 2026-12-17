package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;

import com.alibaba.fastjson.JSON;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.assets.AssetType;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.business.BusinessReceivables.*;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.tenant.holder.TenantHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class BusinessReceivableService {
    private final FinanceScope scope;
    private final FinancialPeriodGate periods;
    private final ReactiveRepository<ReceivableEntity, String> bills;
    private final ReactiveRepository<ReceivableLogEntity, String> logs;
    private final ReactiveRepository<StandardEntity, String> standards;
    private final CollectionStandardSource source;
    private final CashierConfiguration companies;
    private final HouseArchiveSource archive;
    private final BusinessChargeRules rules;

    private <T> Mono<T> inProject(String project, CrudAssetPermission permission,
            java.util.function.Function<String, Mono<T>> action) {
        return scope.authenticated().then(Mono.defer(scope::currentTenant))
                .filter(id -> !id.isBlank())
                .switchIfEmpty(Mono.error(error("business_tenant_required", 403)))
                .flatMap(tenant -> scope.project(project, permission)
                        .then(Mono.defer(() -> action.apply(tenant)))
                        .contextWrite(TenantHolder.makeCurrent(tenant)));
    }

    private <T> Mono<T> withHouse(String project, Input input,
            java.util.function.Function<String, Mono<T>> action) {
        return inProject(project, CrudAssetPermission.save, tenant -> {
            BusinessChargeRules.validate(input);
            return AssetsHolder.assertPermission(AssetType.of("space"), input.spaceId(), CrudAssetPermission.save)
                    .then(Mono.defer(() -> action.apply(tenant)));
        });
    }

    public Mono<Preview> preview(String project, Input input, LocalDate date) {
        return withHouse(project, input, tenant -> quote(tenant, project, input, date, false))
                .map(BusinessChargeRules.Quote::preview);
    }

    private Mono<BusinessChargeRules.Quote> quote(
            String tenant, String project, Input input, LocalDate date, boolean lock) {
        return standards.findById(input.standardId())
                .filter(row -> project.equals(row.getProjectId()) && !Boolean.TRUE.equals(row.getDeleted()))
                .switchIfEmpty(Mono.error(error("setting_standard_unavailable", 409)))
                .flatMap(row -> row.getCompanyId() == null
                        ? companies.defaultCompanyId(project, lock) : Mono.just(row.getCompanyId()))
                .switchIfEmpty(Mono.error(error("cashier_default_company_required", 409)))
                .flatMap(company -> companies.balanceCompany(project, company, lock))
                .switchIfEmpty(Mono.error(error("cashier_default_company_required", 409)))
                .flatMap(company -> {
                    String id = company.getId();
                    Mono<Void> guard = lock ? source.lock(project, id, Set.of(input.standardId())) : Mono.empty();
                    return guard.then(Mono.defer(() -> source.current(project, input.standardId(), id)))
                            .map(row -> {
                                row.setCompanyId(id);
                                return row;
                            });
                })
                .flatMap(row -> archive.context(project, input.spaceId(), lock)
                        .switchIfEmpty(Mono.error(error("setting_house_unavailable", 409)))
                        .map(context -> rules.calculate(tenant, project, input, row, context, date)));
    }

    @Transactional
    public Mono<Bill> create(String project, Submission request, LocalDate date) {
        return withHouse(project, request.input(), tenant -> {
            String prefix = BusinessChargeRules.prefix(tenant, project, request.businessType(), request.businessId());
            String fingerprint = BusinessChargeRules.fingerprint(request);
            String key = prefix + BusinessChargeRules.digest(request.requestId());
            // 在项目账期锁内查重。已出账请求允许跨日重试，删除后也不能复用原请求号。
            return periods.lock(project).flatMap(control -> bills.createQuery()
                    .where("tenantId", tenant).and("projectId", project).and("billKey", key)
                    .fetchOne()
                    .map(row -> {
                        if (Boolean.TRUE.equals(row.getDeleted())) throw error("business_deleted", 409);
                        if (!fingerprint.equals(JSON.parseObject(row.getSnapshotJson()).getString("fingerprint")))
                            throw error("business_conflict", 409);
                        return BusinessBills.view(row);
                    })
                    .switchIfEmpty(Mono.defer(() -> periods.assertOpen(control, date)
                            .then(quote(tenant, project, request.input(), date, true))
                            .flatMap(quote -> {
                                if (!quote.preview().previewToken().equals(request.previewToken()))
                                    return Mono.error(error("business_changed", 409));
                                return scope.authenticated().flatMap(auth -> {
                                    var bill = BusinessBills.create(tenant, key, fingerprint, request,
                                            quote, control, auth, date);
                                    return bills.insert(bill).then(logs.insert(BusinessBills.log(bill, auth)))
                                            .thenReturn(BusinessBills.view(bill));
                                });
                            }))));
        });
    }

    public Mono<Status> status(String project, String type, String businessId, String requestId) {
        return inProject(project, CrudAssetPermission.read, tenant -> {
            String prefix = BusinessChargeRules.prefix(tenant, project, type, businessId);
            var query = bills.createQuery().where("tenantId", tenant).and("projectId", project)
                    .and("sourceType", type).and("deleted", false).and("split", false);
            if (requestId == null) query.like("billKey", prefix + "%");
            else {
                BusinessChargeRules.id(requestId);
                query.and("billKey", prefix + BusinessChargeRules.digest(requestId));
            }
            return query.fetch()
                    .sort(Comparator.comparing(ReceivableEntity::getCreateTime).thenComparing(ReceivableEntity::getId))
                    .concatMap(row -> AssetsHolder.assertPermission(
                            AssetType.of("space"), row.getSpaceId(), CrudAssetPermission.read)
                            .thenReturn(row))
                    .map(BusinessBills::view).collectList()
                    .map(rows -> summarize(businessId, rows));
        });
    }

    private static Status summarize(String id, List<Bill> rows) {
        var total = BigDecimal.ZERO.setScale(2);
        var paid = total;
        var arrears = total;
        boolean writtenOff = false;
        for (Bill row : rows) {
            total = total.add(new BigDecimal(row.amount()));
            paid = paid.add(new BigDecimal(row.paidAmount()));
            arrears = arrears.add(new BigDecimal(row.arrears()));
            writtenOff |= "WRITTEN_OFF".equals(row.payStatus());
        }
        String state = rows.isEmpty() ? "NOT_BILLED" : arrears.signum() > 0
                ? (paid.signum() > 0 ? "PARTIAL" : "UNPAID")
                : writtenOff ? "WRITTEN_OFF" : "PAID";
        return new Status(id, total.toPlainString(), paid.toPlainString(), arrears.toPlainString(), state, rows);
    }
}
