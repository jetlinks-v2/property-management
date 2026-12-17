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

import org.jetlinks.pro.property.finance.service.ReversalLedger.Ref;

/** 收据以占用表为准，任意一行不属于本次原单即拒绝整票作废。 */
@Service
@RequiredArgsConstructor
class ReversalDocuments {
    private final ReactiveRepository<DocumentOccupationEntity, String> occupations;
    private final ReactiveRepository<DocumentEntity, String> documents;
    private final ReactiveRepository<ReceivableEntity, String> bills;
    private final FinancialPeriodGate periods;
    private final DocumentReverseService reverse;

    Mono<List<DocumentEntity>> check(String project, Map<Ref, BigDecimal> refs) {
        return occupations.createQuery().where("projectId", project).and("state", "ACTIVE")
                .in("sourceId", refs.keySet().stream().map(Ref::id).toList())
                .and("deleted", false).fetch()
                .filter(o -> refs.containsKey(new Ref(o.getSourceType(), o.getSourceId())))
                .map(DocumentOccupationEntity::getDocumentId).distinct().sort()
                .concatMap(id -> documents.createQuery().setParam(CorrectionService.locked())
                        .where("projectId", project).and("id", id).and("deleted", false)
                        .and("documentType", "RECEIPT").and("status", "ISSUED").fetchOne()
                        .filter(d -> !Boolean.TRUE.equals(d.getVerified()))
                        .switchIfEmpty(Mono.error(error("reversal_document", 409)))
                        .flatMap(d -> periods.assertOpen(project, LocalDateTime.parse(d.getIssuedAt()).toLocalDate())
                                .thenMany(occupations.createQuery().where("projectId", project).and("documentId", id)
                                        .and("state", "ACTIVE").and("deleted", false).fetch())
                                .concatMap(o -> {
                                    var amount = refs.get(new Ref(o.getSourceType(), o.getSourceId()));
                                    if (amount == null || amount.compareTo(o.getAmount()) < 0)
                                        return Mono.error(error("reversal_document", 409));
                                    if (!"RECEIVABLE".equals(o.getSourceType())) return Mono.just(o.getAmount());
                                    return bills.createQuery().where("projectId", project).and("id", o.getSourceId())
                                            .fetchOne().filter(b -> b.getPaidAmount().compareTo(amount) == 0)
                                            .switchIfEmpty(Mono.error(error("reversal_document", 409))).thenReturn(o.getAmount());
                                }).reduce(BigDecimal.ZERO, BigDecimal::add)
                                .filter(total -> total.compareTo(d.getAmount()) == 0)
                                .switchIfEmpty(Mono.error(error("reversal_document", 409))).thenReturn(d)))
                .collectList();
    }

    Mono<Void> release(String project, List<DocumentEntity> docs, String reason, LocalDateTime time) {
        return Flux.fromIterable(docs).concatMap(d -> reverse.reverse(project, "RECEIPT", d.getId(),
                new DocumentReverseService.Input(UUID.randomUUID().toString(), d.getVersion(), reason), time)).then();
    }
}
