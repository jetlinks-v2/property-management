package org.jetlinks.pro.property.finance.web;

import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.annotation.*;
import org.jetlinks.pro.property.finance.service.*;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import java.util.List;

@RestController
@RequiredArgsConstructor
@Authorize
@RequestMapping("/property/finance/projects/{projectId}/receipts/books")
@Resource(id = "property-finance-allocation", name = "票据分配")
public class ReceiptBookController {
    private final ReceiptBookService books;

    @GetMapping("/_list")
    @QueryAction
    public Mono<List<ReceiptBookService.Book>> list(@PathVariable String projectId) {
        return books.query(projectId);
    }

    @PostMapping("/{action}")
    @SaveAction
    public Mono<Void> change(@PathVariable String projectId, @PathVariable String action,
                             @RequestBody ReceiptBookService.Command input) {
        if (!List.of("REGISTER", "CORRECT", "TAKE", "RETURN", "RECOVER").contains(action))
            return Mono.error(FinanceScope.error("receipt_book_input", 400));
        return books.change(projectId, action, input);
    }
}
