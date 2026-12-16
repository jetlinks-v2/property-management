package org.jetlinks.pro.property.finance.web;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.api.crud.entity.*;
import org.hswebframework.web.authorization.annotation.*;
import org.jetlinks.pro.property.finance.document.DocumentLedgerRow;
import org.jetlinks.pro.property.finance.service.*;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.Mono;

import java.util.List;

@RestController
@RequiredArgsConstructor
@Authorize
@RequestMapping("/property/finance/projects/{projectId}/receipts")
@Resource(id = "property-finance-receipts", name = "收据管理")
public class ReceiptMaintenanceController {
    private final ReceiptBookService books;
    private final ReceiptMaintenanceService maintenance;

    private final DocumentRecordService records;

    @GetMapping("/books/_options")
    @ResourceAction(id = "create", name = "开具")
    public Mono<List<ReceiptBookService.Option>> bookOptions(@PathVariable String projectId) {
        return books.options(projectId);
    }

    @PostMapping("/_blank-void")
    @ResourceAction(id = "void", name = "作废")
    public Mono<Void> blank(@PathVariable String projectId, @RequestBody ReceiptBookService.Command input) {
        return books.change(projectId, "BLANK_VOID", input);
    }

    @PostMapping("/_batch-void")
    @ResourceAction(id = "void", name = "作废")
    public Mono<Void> batchVoid(@PathVariable String projectId, @RequestBody ReceiptMaintenanceService.Batch input) {
        return maintenance.batch(projectId, input, true);
    }

    @PostMapping("/_reset-print")
    @ResourceAction(id = "print", name = "打印")
    public Mono<Void> resetPrint(@PathVariable String projectId, @RequestBody ReceiptMaintenanceService.Batch input) {
        return maintenance.batch(projectId, input, false);
    }

    @PostMapping("/_printed")
    @ResourceAction(id = "print", name = "打印")
    public Mono<Void> printed(@PathVariable String projectId, @RequestBody ReceiptMaintenanceService.Target input) {
        return maintenance.printed(projectId, input);
    }

    public record Blank(String code, String number, String reason, Long time) {}
    public record Ledger(List<DocumentLedgerRow> receipts, List<Blank> blanks) {}

    @PostMapping("/_maintenance")
    @QueryAction
    public Mono<Ledger> ledger(@PathVariable String projectId, @RequestBody QueryParamEntity input) {
        return records.receiptSnapshots(projectId, input).flatMap(rows -> blanks(projectId)
                .map(blank -> new Ledger(rows, blank)));
    }

    @GetMapping("/_blanks")
    @QueryAction
    public Mono<List<Blank>> blanks(@PathVariable String projectId) {
        return books.query(projectId).map(list -> list.stream()
                .flatMap(book -> book.tickets().stream().filter(t -> "BLANK_VOID".equals(t.status()))
                        .map(t -> new Blank(book.book().getCode(), t.number(), t.reason(), t.time())))
                .toList());
    }

    public record Totals(String amount, String issuePaidAmount) {}

    @PostMapping("/_totals")
    @QueryAction
    public Mono<Totals> totals(@PathVariable String projectId, @RequestBody QueryParamEntity input) {
        return records.receiptSnapshots(projectId, input).map(rows -> {
            var amount = java.math.BigDecimal.ZERO;
            var paid = java.math.BigDecimal.ZERO;
            for (var row : rows) {
                amount = amount.add(row.getAmount());
                if (row.getIssuePaidAmount() != null) paid = paid.add(new java.math.BigDecimal(row.getIssuePaidAmount()));
            }
            return new Totals(amount.toPlainString(), paid.toPlainString());
        });
    }
}
