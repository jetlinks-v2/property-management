package org.jetlinks.pro.property.finance.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.entity.CollectionRecordEntity;
import org.jetlinks.pro.property.finance.report.AnalysisInput;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.*;

@Service
@RequiredArgsConstructor
public class CollectionRecordService {
    private final FinanceScope scope;
    private final ReceivableBatchService batch;
    private final ReactiveRepository<CollectionRecordEntity, String> records;
    private final AnalysisSql sql;

    @Transactional
    public Mono<Void> recordPrint(String project, ReceivableBatchService.Input input) {
        return scope.project(project, CrudAssetPermission.read)
                .then(scope.authenticated())
                .flatMap(auth -> batch.selected(project, input, CrudAssetPermission.read, true)
                        .flatMapMany(rows -> {
                            ReceivableBatchService.validateNotice(rows);
                            long now = System.currentTimeMillis();
                            return Flux.fromIterable(rows).concatMap(bill -> {
                                var row = new CollectionRecordEntity();
                                row.setId(UUID.randomUUID().toString());
                                row.setVersion(1L);
                                row.setDeleted(false);
                                row.setCreateTime(now);
                                row.setModifyTime(now);
                                row.setModifierId(auth.getUser().getId());
                                row.setModifierName(FinanceScope.operatorName(auth));
                                row.setProjectId(project);
                                row.setSpaceId(bill.getSpaceId());
                                row.setReceivableId(bill.getId());
                                row.setBillNo(bill.getBillNo());
                                row.setFullName(bill.getFullName());
                                row.setCustomerName(bill.getCustomerName());
                                row.setSubjectName(bill.getSubjectName());
                                row.setAmount(bill.getArrears().toPlainString());
                                row.setMethod("PRINT");
                                row.setStatus("PRINT_STARTED");
                                return records.insert(row);
                            });
                        }).then());
    }

    public record Page(long total, List<Map<String, Object>> data) {}

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Mono<Page> query(AnalysisInput input) {
        input.validate("collections");
        return Flux.fromIterable(input.getProjectIds())
                .concatMap(id -> scope.project(id, CrudAssetPermission.read))
                .collectMap(p -> p.id(), p -> p.name())
                .flatMap(names -> sql.source(records, input, "id", "projectId", "spaceId", "receivableId",
                                "billNo", "fullName", "customerName", "subjectName", "amount", "method",
                                "status", "modifierName", "createTime", "deleted")
                        .map(source -> filter(source, input))
                        .flatMap(source -> sql.select(source, "select count(*) as total from ($SOURCE) c")
                                .single().flatMap(count -> sql.select(source,
                                        "select * from ($SOURCE) c order by \"createTime\" desc, id limit ? offset ?",
                                        input.getPageSize(), input.getPageIndex() * input.getPageSize())
                                    .map(row -> {
                                        var data = new LinkedHashMap<String, Object>(row);
                                        data.put("projectName", names.get(row.get("projectId")));
                                        return (Map<String, Object>) data;
                                    }).collectList().map(data -> new Page(((Number) count.get("total")).longValue(), data)))));
    }

    private AnalysisSql.Source filter(AnalysisSql.Source source, AnalysisInput input) {
        var params = new ArrayList<>(source.parameters());
        StringBuilder where = new StringBuilder("select * from (").append(source.sql())
                .append(") r where deleted=false and \"createTime\">=? and \"createTime\"<?");
        var zone = java.time.ZoneId.systemDefault();
        params.add(java.time.LocalDate.parse(input.getStartDate()).atStartOfDay(zone).toInstant().toEpochMilli());
        params.add(java.time.LocalDate.parse(input.getEndDate()).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli());
        if (input.getType() != null) {
            where.append(" and method=?");
            params.add(input.getType());
        }
        if (input.getOperation() != null) {
            where.append(" and status=?");
            params.add(input.getOperation());
        }
        if (input.getBillNo() != null && !input.getBillNo().isBlank()) {
            where.append(" and position(lower(?) in lower(concat_ws(' ', \"billNo\", \"fullName\", \"customerName\")))>0");
            params.add(input.getBillNo().trim());
        }
        return new AnalysisSql.Source(where.toString(), params);
    }
}
