package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;
import static org.jetlinks.pro.property.finance.service.InvoiceCompanyService.audit;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.authorization.Authentication;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.entity.DocumentEntity;
import org.jetlinks.pro.property.finance.payment.PaymentRules;
import org.jetlinks.pro.tenant.holder.TenantHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.*;

import java.time.*;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ReceiptMaintenanceService {
    private final FinanceScope scope;
    private final DocumentStore store;
    private final DocumentReverseService reverse;
    private final BillingJobProperties properties;
    private final ReactiveRepository<DocumentEntity, String> documents;

    public record Target(String id, Long version) {}
    public record Batch(String requestId, List<Target> items, String reason) {}

    @Transactional
    public Mono<Void> batch(String project, Batch input, boolean voiding) {
        if (input == null || input.items() == null || input.items().isEmpty() || input.items().size() > 100)
            return Mono.error(error("receipt_book_input", 400));
        DocumentStore.validateRequest(input.requestId());
        var reason = ReceiptBookRules.text(input.reason(), 200, true);
        var targets = new TreeMap<String, Target>();
        for (var item : input.items()) {
            if (item == null || item.id() == null || item.id().isBlank() || item.version() == null
                    || targets.put(item.id(), item) != null) return Mono.error(error("receipt_book_input", 400));
        }
        var now = LocalDateTime.now(ZoneId.of(properties.getZone()));
        return Flux.fromIterable(targets.values()).concatMap(item -> {
            var key = PaymentRules.digest(input.requestId() + ":" + item.id());
            if (voiding) return reverse.reverse(project, "RECEIPT", item.id(),
                    new DocumentReverseService.Input(key, item.version(), reason), now).then();
            return printState(project, item, false, reason);
        }).then();
    }

    @Transactional
    public Mono<Void> printed(String project, Target item) {
        return printState(project, item, true, null);
    }

    private Mono<Void> printState(String project, Target item, boolean printed, String reason) {
        return scope.project(project, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> TenantHolder.currentId().defaultIfEmpty("")
                        .flatMap(tenant -> store.require(project, "RECEIPT", item.id(), tenant, true))
                        .flatMap(row -> store.lines(row, CrudAssetPermission.save)
                                .then(Mono.defer(() -> update(row, item, printed, reason, auth)))));
    }

    private Mono<Void> update(DocumentEntity row, Target item, boolean printed, String reason, Authentication auth) {
        if (!row.getVersion().equals(item.version()) || !"ISSUED".equals(row.getStatus())
                || !printed && !Boolean.TRUE.equals(row.getPrinted()))
            return Mono.error(error("receipt_book_changed", 409));
        var action = printed ? "PRINT" : "RESET_PRINT";
        var operation = PaymentRules.digest(row.getId() + ":" + row.getVersion() + ":" + action);
        var update = audit(documents.createUpdate(), auth, row.getVersion())
                .set("tenantId", row.getTenantId()).set("printed", printed);
        if (printed) update.set("printCount", Objects.requireNonNullElse(row.getPrintCount(), 0) + 1);
        else update.set("maintenanceReason", reason);
        return update.where("id", row.getId()).and("version", row.getVersion())
                .and("status", "ISSUED").execute().flatMap(SubjectService::changed)
                .then(store.operation(operation, row, row.getId(), action, operation,
                        row.getStatus(), row.getStatus(), reason, auth));
    }
}
