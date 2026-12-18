package org.jetlinks.pro.property.finance.web;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.api.crud.entity.*;
import org.hswebframework.web.authorization.annotation.*;
import org.jetlinks.pro.property.finance.document.DocumentIssueInput;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.service.*;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.Mono;

import java.time.*;
import java.util.List;

/** 收据管理独立授权；预览只读，销方和税务信息从后端来源读取。 */
@RestController
@RequiredArgsConstructor
@Authorize
@RequestMapping("/property/finance/projects/{projectId}/receipts")
@Resource(id = "property-finance-receipts", name = "收据管理")
public class ReceiptDocumentController {
    private final DocumentPreparationService preparation;
    private final DocumentIssueService issue;
    private final DocumentReverseService reverse;
    private final DocumentRecordService records;
    private final DocumentCandidateService candidates;
    private final ReceiptVerificationService verification;
    private final BillingJobProperties properties;
    private final DocumentFileService files;

    @PostMapping("/_query")
    @QueryAction
    public Mono<PagerResult<org.jetlinks.pro.property.finance.document.DocumentLedgerRow>> query(
            @PathVariable String projectId, @RequestBody QueryParamEntity input) {
        return records.ledger(projectId, "RECEIPT", input);
    }

    @PostMapping("/{id}/logs/_query")
    @QueryAction
    public Mono<PagerResult<DocumentOperationEntity>> logs(
            @PathVariable String projectId,
            @PathVariable String id,
            @RequestBody QueryParamEntity input) {
        return records.logs(projectId, "RECEIPT", id, input);
    }

    @PostMapping("/sources/aggregate/_query")
    @ResourceAction(id = "create", name = "开具")
    public Mono<PagerResult<DocumentCandidateService.Batch>> aggregateSources(
            @PathVariable String projectId, @RequestBody DocumentCandidateService.Input input) {
        return candidates.aggregateReceipts(
                projectId, input, LocalDateTime.now(ZoneId.of(properties.getZone())));
    }

    @PostMapping("/sources/_query")
    @ResourceAction(id = "create", name = "开具")
    public Mono<? extends PagerResult<?>> sources(
            @PathVariable String projectId, @RequestBody DocumentCandidateService.Input input) {
        if (input != null && "AGGREGATE".equals(input.sourceType())) {
            return aggregateSources(projectId, input);
        }
        return candidates.query(
                projectId, "RECEIPT", input, LocalDateTime.now(ZoneId.of(properties.getZone())));
    }

    @PostMapping("/_preview")
    @ResourceAction(id = "create", name = "开具")
    public Mono<DocumentPreparationService.Preview> preview(
            @PathVariable String projectId, @RequestBody DocumentIssueInput input) {
        if (input == null || !"RECEIPT".equals(input.documentType()))
            return Mono.error(FinanceScope.error("document_input_invalid", 400));
        return preparation.preview(
                projectId, input, LocalDateTime.now(ZoneId.of(properties.getZone())));
    }

    @PostMapping("/_confirm")
    @ResourceAction(id = "create", name = "开具")
    public Mono<DocumentStore.Detail> confirm(
            @PathVariable String projectId, @RequestBody DocumentIssueService.Submission input) {
        if (input == null
                || input.input() == null
                || !"RECEIPT".equals(input.input().documentType()))
            return Mono.error(FinanceScope.error("document_input_invalid", 400));
        return issue.confirm(projectId, input, LocalDateTime.now(ZoneId.of(properties.getZone())));
    }

    @GetMapping("/{id}")
    @QueryAction
    public Mono<DocumentStore.Detail> detail(
            @PathVariable String projectId, @PathVariable String id) {
        return records.detail(projectId, "RECEIPT", id);
    }

    @PostMapping("/{id}/_void")
    @ResourceAction(id = "void", name = "作废")
    public Mono<DocumentStore.Detail> voidReceipt(
            @PathVariable String projectId,
            @PathVariable String id,
            @RequestBody DocumentReverseService.Input input) {
        return reverse.reverse(
                projectId,
                "RECEIPT",
                id,
                input,
                LocalDateTime.now(ZoneId.of(properties.getZone())));
    }

    @PostMapping("/_verify")
    @ResourceAction(id = "verify", name = "核销")
    public Mono<List<DocumentStore.Detail>> verify(
            @PathVariable String projectId, @RequestBody ReceiptVerificationService.Input input) {
        return verification.verify(
                projectId, input, LocalDateTime.now(ZoneId.of(properties.getZone())));
    }

    @PostMapping("/_export/excel")
    @ResourceAction(id = "export", name = "导出台账")
    public Mono<org.springframework.http.ResponseEntity<byte[]>> export(
            @PathVariable String projectId, @RequestBody QueryParamEntity input) {
        return files.excel(projectId, "RECEIPT", input)
                .map(
                        bytes ->
                                org.springframework.http.ResponseEntity.ok()
                                        .contentType(
                                                org.springframework.http.MediaType.parseMediaType(
                                                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                                        .header(
                                                "Content-Disposition",
                                                "attachment; filename=document-ledger.xlsx")
                                        .body(bytes));
    }
}
