package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;
import static org.jetlinks.pro.property.finance.service.InvoiceCompanyService.*;
import static org.jetlinks.pro.property.finance.service.ReceiptBookRules.*;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.tenant.holder.TenantHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import reactor.core.publisher.*;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ReceiptBookService {
    private final FinanceScope scope;
    private final ReactiveRepository<ReceiptBookEntity, String> books;
    private final ReactiveRepository<ReceiptBookEventEntity, String> events;
    private final ReactiveRepository<DocumentEntity, String> documents;

    public record Command(String id, Long version, String code, String start, String end,
                          String person, String note, String reason) {}
    public record Ticket(String number, String status, String documentId, String reason, Long time) {}
    public record Book(ReceiptBookEntity book, String start, String end, String next, String status,
                       long issued, long voided, long remaining, List<Ticket> tickets,
                       List<ReceiptBookEventEntity> history) {}

    private record Stock(Book view, Set<Long> used) {}

    private Mono<List<ReceiptBookEntity>> list(String project, String tenant) {
        return books.createQuery().where("projectId", project).and("tenantId", tenant)
                .and("deleted", false).fetch().sort(Comparator.comparing(FinanceEntity::getCreateTime).reversed()).collectList();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Mono<List<Book>> query(String project) {
        return scope.project(project, CrudAssetPermission.read)
                .then(TenantHolder.currentId().defaultIfEmpty(""))
                .flatMap(tenant -> list(project, tenant))
                .flatMapMany(Flux::fromIterable)
                .concatMap(this::stock).map(Stock::view).collectList();
    }

    public record Option(String id, String code, String holder, String next, long remaining) {}

    public Mono<List<Option>> options(String project) {
        return scope.project(project, CrudAssetPermission.read)
                .then(TenantHolder.currentId().defaultIfEmpty(""))
                .flatMap(tenant -> list(project, tenant))
                .flatMapMany(Flux::fromIterable).filter(b -> "ACTIVE".equals(b.getState()))
                .concatMap(this::stock).map(Stock::view).filter(b -> b.next() != null)
                .map(b -> new Option(b.book().getId(), b.book().getCode(), b.book().getHolder(),
                        b.next(), b.remaining())).collectList();
    }

    private Mono<Stock> stock(ReceiptBookEntity book) {
        var used = new TreeMap<Long, Ticket>();
        // 票号占用不随使用者的房屋可见范围变化。明细仍由收据接口逐张授权。
        return documents.createQuery().select("id", "paperNumber", "status", "createTime")
                .where("receiptBookId", book.getId()).and("documentType", "RECEIPT")
                .and("tenantId", book.getTenantId()).and("projectId", book.getProjectId())
                .and("deleted", false).fetch()
                .doOnNext(d -> used.put(number(d.getPaperNumber()),
                        new Ticket(d.getPaperNumber(), d.getStatus(), d.getId(), null, d.getCreateTime())))
                .thenMany(events.createQuery().where("bookId", book.getId())
                        .and("tenantId", book.getTenantId()).and("projectId", book.getProjectId())
                        .and("deleted", false).fetch().sort(Comparator.comparing(FinanceEntity::getCreateTime).reversed()))
                .collectList().map(history -> {
                    for (var event : history) {
                        if (event.getBlankStart() == null) continue;
                        for (long n = event.getBlankStart(); n <= event.getBlankEnd(); n++)
                            used.put(n, new Ticket(format(book, n), "BLANK_VOID", null,
                                    event.getNote(), event.getCreateTime()));
                    }
                    var next = next(book, used.keySet());
                    long remaining = book.getLastNumber() - book.getFirstNumber() + 1 - used.size();
                    long issued = used.values().stream().filter(t -> "ISSUED".equals(t.status())).count();
                    var status = next == null && "ACTIVE".equals(book.getState()) ? "EXHAUSTED" : book.getState();
                    return new Stock(new Book(book, format(book, book.getFirstNumber()),
                            format(book, book.getLastNumber()), next == null ? null : format(book, next),
                            status, issued, used.size() - issued, remaining, List.copyOf(used.values()), history),
                            used.keySet());
                });
    }

    private Mono<ReceiptBookEntity> lock(String project, String tenant, String id) {
        var q = new QueryParamEntity();
        q.setForUpdate(true);
        q.setPaging(false);
        return books.createQuery().setParam(q).where("id", text(id, 64, true))
                .and("projectId", project).and("tenantId", tenant).and("deleted", false)
                .fetchOne().switchIfEmpty(Mono.error(error("receipt_book_changed", 409)));
    }

    // 在原收据确认事务内锁本并分号，预览、重放、打印均不占号。
    Mono<Void> allocate(DocumentEntity receipt, String id, Authentication auth) {
        if (id == null || id.isBlank()) return Mono.empty();
        if (!"RECEIPT".equals(receipt.getDocumentType())) return Mono.error(error("receipt_book_input", 400));
        return lock(receipt.getProjectId(), receipt.getTenantId(), id).flatMap(this::stock)
                .flatMap(stock -> {
                    var view = stock.view();
                    if (!"ACTIVE".equals(view.status())) return Mono.error(error("receipt_book_changed", 409));
                    receipt.setReceiptBookId(id);
                    receipt.setReceiptBookCode(view.book().getCode());
                    receipt.setPaperNumber(view.next());
                    return update(view.book(), auth);
                });
    }

    // 可串行化隔离同时保护空号段登记与跨本更正的重叠检查。
    @Transactional(isolation = Isolation.SERIALIZABLE)
    public Mono<Void> change(String project, String action, Command input) {
        return scope.project(project, CrudAssetPermission.save).then(scope.authenticated())
                .flatMap(auth -> TenantHolder.currentId().defaultIfEmpty("")
                        .flatMap(tenant -> {
                            if (input == null) return Mono.error(error("receipt_book_input", 400));
                            if ("REGISTER".equals(action)) {
                                var b = new ReceiptBookEntity();
                                b.setId(UUID.randomUUID().toString());
                                init(b, auth);
                                b.setTenantId(tenant);
                                b.setProjectId(project);
                                b.setState("STOCK");
                                b.setHolder("");
                                configure(b, input);
                                return list(project, tenant).doOnNext(rows -> checkRange(rows, b))
                                        .then(Mono.defer(() -> books.insert(b)))
                                        .then(event(b, auth, action, summary(b), null, null));
                            }
                            return lock(project, tenant, input.id())
                                    .flatMap(b -> {
                                        if (!b.getVersion().equals(input.version())) throw error("receipt_book_changed", 409);
                                        return stock(b);
                                    }).flatMap(stock -> apply(stock, auth, action, input));
                        }));
    }

    private static void configure(ReceiptBookEntity b, Command input) {
        b.setCode(text(input.code(), 80, true));
        b.setFirstNumber(number(input.start()));
        b.setLastNumber(number(input.end()));
        b.setDigits(input.start().startsWith("0") || input.end().startsWith("0")
                ? Math.max(input.start().length(), input.end().length()) : 1);
        b.setNote(text(input.note(), 240, false));
    }

    private static String summary(ReceiptBookEntity b) {
        return b.getCode() + " · " + format(b, b.getFirstNumber()) + " – " + format(b, b.getLastNumber());
    }

    private Mono<Void> apply(Stock stock, Authentication auth, String action, Command input) {
        var view = stock.view();
        var b = view.book();
        String note = text(input.note(), 240, false);
        Long first = null, last = null;
        switch (action) {
            case "CORRECT" -> {
                var before = summary(b);
                if ("STOCK".equals(view.status()) && stock.used().isEmpty()) configure(b, input);
                else b.setNote(note);
                note = before + " → " + summary(b) + " · " + text(input.reason(), 240, true);
            }
            case "TAKE" -> {
                requireState(view, "STOCK");
                b.setState("ACTIVE");
                b.setHolder(text(input.person(), 100, true));
                note = b.getHolder() + " " + note;
            }
            case "RETURN" -> {
                requireState(view, "ACTIVE");
                if (!stock.used().isEmpty()) throw error("receipt_book_changed", 409);
                b.setState("STOCK");
                b.setHolder("");
            }
            case "RECOVER" -> {
                requireState(view, "EXHAUSTED");
                b.setState("RECOVERED");
                note = text(input.person(), 100, true) + " " + note;
            }
            case "BLANK_VOID" -> {
                first = number(input.start());
                last = number(input.end());
                checkBlank(b, stock.used(), first, last);
                note = text(input.reason(), 200, true);
            }
            default -> throw error("receipt_book_input", 400);
        }
        var validate = "CORRECT".equals(action)
                ? list(b.getProjectId(), b.getTenantId()).doOnNext(rows -> checkRange(rows, b)).then()
                : Mono.<Void>empty();
        return validate.then(update(b, auth)).then(event(b, auth, action, note, first, last));
    }

    private static void requireState(Book view, String state) {
        if (!view.status().equals(state)) throw error("receipt_book_changed", 409);
    }

    private Mono<Void> update(ReceiptBookEntity b, Authentication auth) {
        return audit(books.createUpdate(), auth, b.getVersion())
                .set("tenantId", b.getTenantId()).set("code", b.getCode())
                .set("firstNumber", b.getFirstNumber()).set("lastNumber", b.getLastNumber())
                .set("digits", b.getDigits()).set("state", b.getState())
                .set("note", Objects.toString(b.getNote(), "")).set("holder", Objects.toString(b.getHolder(), ""))
                .where("id", b.getId()).and("version", b.getVersion())
                .and("deleted", false).execute().flatMap(SubjectService::changed);
    }

    private Mono<Void> event(ReceiptBookEntity b, Authentication auth, String action, String note,
                             Long first, Long last) {
        var e = new ReceiptBookEventEntity();
        e.setId(UUID.randomUUID().toString());
        init(e, auth);
        e.setTenantId(b.getTenantId());
        e.setProjectId(b.getProjectId());
        e.setBookId(b.getId());
        e.setAction(action);
        e.setNote(note);
        e.setBlankStart(first);
        e.setBlankEnd(last);
        return events.insert(e).then();
    }
}
