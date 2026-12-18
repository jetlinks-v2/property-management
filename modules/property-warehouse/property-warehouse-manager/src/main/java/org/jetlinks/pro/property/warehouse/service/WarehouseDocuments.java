package org.jetlinks.pro.property.warehouse.service;

import com.alibaba.fastjson.JSON;
import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.UnAuthorizedException;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueSource;
import org.jetlinks.pro.property.warehouse.api.WarehouseIssueService.Request;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentLineEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseMasterEntity;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Complete;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Create;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Detail;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.LineInput;
import org.jetlinks.pro.property.warehouse.model.WarehouseDocumentModels.Reject;
import org.jetlinks.pro.property.warehouse.model.WarehouseKind;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class WarehouseDocuments {
    private static final String PENDING = "PENDING";
    private static final String COMPLETED = "COMPLETED";
    private static final int MAX_LINES = 200;
    private final ReactiveRepository<WarehouseDocumentEntity, String> documents;
    private final ReactiveRepository<WarehouseDocumentLineEntity, String> lines;
    private final WarehouseAccess access;
    private final WarehouseDocumentRead read;
    private final WarehouseDocumentReferences references;
    private final WarehouseInventory inventory;

    @Transactional
    public Mono<Detail> create(WarehouseKind kind, Create input) {
        return access.writableProject(input.projectId()).then(actor())
                .flatMap(user -> submit(kind, input, user, null));
    }

    // 仅公开服务接收业务关联，通用单据 HTTP 入口不能伪造来源或领用人。
    Mono<Detail> issue(Request request) {
        return access.writableProject(request.projectId()).then(actor()).flatMap(user -> {
            var items = request.lines().stream()
                    .map(line -> new LineInput(line.materialId(), line.quantity(), null)).toList();
            var remark = clean(request.remark());
            if (remark == null) {
                remark = request.businessType().label() + "领料";
                if (clean(request.businessNo()) != null) remark += " · " + request.businessNo();
            }
            var input = new Create(request.projectId(), request.warehouseId(), null, null, user.id(), null,
                    remark, items, request.clientRequestId().toString(), null, user.id(), null, null);
            return submit(WarehouseKind.OUT, input, user, request);
        });
    }

    private Mono<Detail> submit(WarehouseKind kind, Create input, Actor user, Request request) {
        var doc = createDraft(kind, input, user);
        if (kind == WarehouseKind.OUT) {
            doc.setBusinessType(request == null ? WarehouseIssueSource.MANUAL.name() : request.businessType().name());
            if (request != null) {
                doc.setBusinessId(request.businessId());
                doc.setBusinessNo(clean(request.businessNo()));
            }
        }
        return replay(doc).switchIfEmpty(Mono.defer(() -> saveNew(kind, input, user, doc)));
    }

    private Mono<Detail> saveNew(WarehouseKind kind, Create input, Actor user, WarehouseDocumentEntity doc) {
        var supplied = input.lines() == null ? List.<LineInput>of() : input.lines();
        if (supplied.isEmpty() && kind != WarehouseKind.COUNT) {
            return Mono.error(WarehouseErrors.invalid("lines_required"));
        }
        validateLines(kind, supplied);
        boolean needsHandler = kind != WarehouseKind.TRANSFER;
        return setHandler(doc, doc.getHandlerId(), needsHandler)
                .then(setParticipants(doc, kind, input))
                .then(Mono.defer(() -> supplied.isEmpty() ? countInputs(doc) : Mono.just(supplied)))
                .flatMap(items -> createLines(kind, doc, items))
                .flatMap(items -> replay(doc).switchIfEmpty(Mono.defer(() -> references.checkSource(doc, items)
                        .then(documents.insert(doc))
                        .then(Flux.fromIterable(items).concatMap(lines::insert).then())
                        .then(Mono.defer(() -> kind.isImmediate()
                                ? finish(doc, items, user) : Mono.just(new Detail(doc, items)))))));
    }

    private Mono<Detail> replay(WarehouseDocumentEntity submitted) {
        if (submitted.getRequestFingerprint() == null) return Mono.empty();
        return documents.findById(submitted.getId()).flatMap(saved -> {
            if (!Objects.equals(saved.getProjectId(), submitted.getProjectId())
                    || !Objects.equals(saved.getCreatorId(), submitted.getCreatorId())
                    || !Objects.equals(saved.getBusinessId(), submitted.getBusinessId())
                    || !Objects.equals(saved.getBusinessNo(), submitted.getBusinessNo())
                    || !Objects.equals(saved.getBusinessType(), submitted.getBusinessType())
                    || !Objects.equals(saved.getRequestFingerprint(), submitted.getRequestFingerprint())) {
                return Mono.error(WarehouseErrors.conflict("request_conflict"));
            }
            return read.readLines(saved).collectList().map(rows -> new Detail(saved, rows));
        });
    }

    @Transactional
    public Mono<Detail> complete(String id, Complete input) {
        return read.lock(id).flatMap(doc -> access.writableProject(doc.getProjectId()).then(actor()).flatMap(user -> {
            checkPending(doc, input.version());
            WarehouseKind kind = WarehouseKind.valueOf(doc.getKind());
            String warehouse = clean(input.warehouseId());
            if (warehouse != null && (kind == WarehouseKind.COUNT || kind == WarehouseKind.TRANSFER)
                    && !warehouse.equals(doc.getWarehouseId())) {
                return Mono.error(WarehouseErrors.invalid("wrong_reference"));
            }
            if (warehouse != null) doc.setWarehouseId(warehouse);
            required(doc.getWarehouseId(), "warehouse_required");
            var handler = clean(input.handlerId()) == null ? doc.getHandlerId() : clean(input.handlerId());
            return setHandler(doc, handler, true)
                    .then(read.readLines(doc).collectList())
                    .flatMap(items -> {
                        if (kind == WarehouseKind.COUNT) setCountQuantities(items, input.lines());
                        else if (input.lines() != null && !input.lines().isEmpty()) {
                            return Mono.error(WarehouseErrors.invalid("line_change"));
                        }
                        return references.reserve(doc, items.stream().map(WarehouseDocumentLineEntity::getMaterialId).toList())
                                .doOnNext(rows -> names(doc, rows))
                                .then(references.checkSource(doc, items))
                                .then(kind == WarehouseKind.COUNT ? Flux.fromIterable(items)
                                        .concatMap(line -> lines.createUpdate().set("quantity", line.getQuantity())
                                                .where("id", line.getId()).execute()).then() : Mono.empty())
                                .then(Mono.defer(() -> finish(doc, items, user)));
                    });
        }));
    }

    @Transactional
    public Mono<Detail> reject(String id, Reject input) {
        return read.lock(id).flatMap(doc -> access.writableProject(doc.getProjectId()).then(actor()).flatMap(user -> {
            checkPending(doc, input.version());
            if (!WarehouseKind.TRANSFER.name().equals(doc.getKind())) {
                return Mono.error(WarehouseErrors.invalid("invalid_action"));
            }
            doc.setStatus("REJECTED");
            doc.setRejectionReason(input.remark().trim());
            doc.setCompletedBy(user.id());
            doc.setOperatorName(user.name());
            doc.setCompletedAt(System.currentTimeMillis());
            return saveTransition(doc).then(read.readLines(doc).collectList()).map(items -> new Detail(doc, items));
        }));
    }

    private Mono<Detail> finish(WarehouseDocumentEntity doc, List<WarehouseDocumentLineEntity> items, Actor actor) {
        var kind = WarehouseKind.valueOf(doc.getKind());
        doc.setCompletedBy(actor.id());
        doc.setOperatorName(actor.name());
        doc.setCompletedAt(System.currentTimeMillis());
        doc.setStatus(COMPLETED);
        return Flux.fromIterable(items).concatMap(line -> {
            var outgoing = inventory.post(doc, line, doc.getWarehouseId(), doc.getWarehouseName(),
                    current -> WarehouseRules.delta(kind, line.getQuantity(), current, line.getExpectedQuantity()));
            if (kind != WarehouseKind.TRANSFER) return outgoing;
            return outgoing.then(inventory.post(doc, line, doc.getTargetWarehouseId(),
                    doc.getTargetWarehouseName(), ignored -> line.getQuantity()));
        }).then(saveTransition(doc)).thenReturn(new Detail(doc, items));
    }

    private Mono<Void> saveTransition(WarehouseDocumentEntity doc) {
        int previous = doc.getVersion();
        doc.setVersion(previous + 1);
        return documents.createUpdate().set(doc).where("id", doc.getId()).and("version", previous)
                .execute().flatMap(count -> count == 1
                        ? Mono.empty() : Mono.error(WarehouseErrors.conflict("version_conflict")));
    }

    private Mono<List<LineInput>> countInputs(WarehouseDocumentEntity doc) {
        return inventory.warehouseStocks(doc.getProjectId(), doc.getWarehouseId()).take(MAX_LINES + 1L)
                .map(row -> new LineInput(row.getMaterialId(), BigDecimal.ZERO, null))
                .collectList().doOnNext(items -> {
                    if (items.isEmpty()) throw WarehouseErrors.invalid("lines_required");
                    if (items.size() > MAX_LINES) throw WarehouseErrors.invalid("count_too_wide");
                });
    }

    private Mono<List<WarehouseDocumentLineEntity>> createLines(
            WarehouseKind kind, WarehouseDocumentEntity doc, List<LineInput> items) {
        return references.reserve(doc, items.stream().map(LineInput::materialId).toList())
                .flatMapMany(rows -> {
                    names(doc, rows);
                    return Flux.fromIterable(items).concatMap(item -> {
                        var line = newLine(kind, doc, item, rows.get(item.materialId()));
                        if (kind != WarehouseKind.COUNT) return Mono.just(line);
                        return inventory.quantity(doc.getProjectId(), doc.getWarehouseId(), line.getMaterialId())
                                .map(quantity -> {
                                    line.setExpectedQuantity(quantity);
                                    return line;
                                });
                    });
                }).collectList();
    }

    private static WarehouseDocumentLineEntity newLine(WarehouseKind kind, WarehouseDocumentEntity doc,
                                                        LineInput item, WarehouseMasterEntity master) {
        var row = new WarehouseDocumentLineEntity();
        row.setId(UUID.randomUUID().toString());
        row.setProjectId(doc.getProjectId());
        row.setDocumentId(doc.getId());
        row.setMaterialId(master.getId());
        row.setMaterialCode(master.getCode());
        row.setMaterialName(master.getName());
        row.setSpec(master.getSpec());
        row.setUnit(master.getUnit());
        row.setQuantity(WarehouseRules.amount(item.quantity(), kind == WarehouseKind.COUNT));
        row.setUnitPrice(item.unitPrice() == null ? master.getReferencePrice() : WarehouseRules.amount(item.unitPrice(), true));
        return row;
    }

    private static void validateLines(WarehouseKind kind, List<LineInput> items) {
        if (items.size() > MAX_LINES || items.stream().map(LineInput::materialId).distinct().count() != items.size()) {
            throw WarehouseErrors.invalid("invalid_lines");
        }
        for (var item : items) {
            WarehouseRules.amount(item.quantity(), kind == WarehouseKind.COUNT);
            if (item.unitPrice() != null) WarehouseRules.amount(item.unitPrice(), true);
        }
    }

    private static void setCountQuantities(List<WarehouseDocumentLineEntity> stored, List<LineInput> changed) {
        if (changed == null || changed.size() != stored.size()) throw WarehouseErrors.invalid("count_required");
        validateLines(WarehouseKind.COUNT, changed);
        var byId = changed.stream().collect(Collectors.toMap(LineInput::materialId, Function.identity()));
        for (var row : stored) {
            var input = byId.get(row.getMaterialId());
            if (input == null) throw WarehouseErrors.invalid("count_required");
            row.setQuantity(WarehouseRules.amount(input.quantity(), true));
        }
    }

    private Mono<Void> setHandler(WarehouseDocumentEntity doc, String userId, boolean required) {
        if (userId == null && !required) return Mono.empty();
        return access.employee(doc.getProjectId(), userId).doOnNext(person -> {
            doc.setHandlerId(person.id());
            doc.setHandlerName(person.name());
        }).then();
    }

    private Mono<Void> setParticipants(WarehouseDocumentEntity doc, WarehouseKind kind, Create input) {
        if (kind == WarehouseKind.TRANSFER) {
            var applicantId = clean(input.applicantId());
            required(applicantId, "applicant_required");
            return access.employee(doc.getProjectId(), applicantId).doOnNext(person -> {
                doc.setApplicantId(person.id());
                doc.setApplicantName(person.name());
            }).then();
        }
        if (kind != WarehouseKind.OUT && kind != WarehouseKind.RESTOCK) return Mono.empty();
        var recipientId = clean(input.recipientId());
        required(recipientId, "recipient_required");
        Mono<Void> department = Mono.empty();
        var departmentId = clean(input.departmentId());
        if (kind == WarehouseKind.OUT && departmentId != null) {
            department = access.organization(doc.getProjectId(), departmentId).doOnNext(row -> {
                doc.setDepartmentId(row.getId());
                doc.setDepartmentName(row.getName());
            }).then();
        }
        return department.then(access.employee(doc.getProjectId(), recipientId).doOnNext(person -> {
            doc.setRecipientId(person.id());
            doc.setRecipientName(person.name());
        }).then());
    }

    private static void names(WarehouseDocumentEntity doc, Map<String, WarehouseMasterEntity> entries) {
        if (doc.getWarehouseId() != null) doc.setWarehouseName(entries.get(doc.getWarehouseId()).getName());
        if (doc.getTargetWarehouseId() != null) doc.setTargetWarehouseName(entries.get(doc.getTargetWarehouseId()).getName());
        if (doc.getSupplierId() != null) doc.setSupplierName(entries.get(doc.getSupplierId()).getName());
    }

    private static WarehouseDocumentEntity createDraft(WarehouseKind kind, Create input, Actor actor) {
        var doc = new WarehouseDocumentEntity();
        String id = documentId(input, actor.id());
        if (input.clientRequestId() != null) {
            doc.setRequestFingerprint(fingerprint(kind, input));
        }
        doc.setId(id);
        doc.setNumber(kind.name() + "-" + id.replace("-", "").toUpperCase(Locale.ROOT));
        doc.setProjectId(input.projectId());
        doc.setKind(kind.name());
        doc.setStatus(PENDING);
        doc.setWarehouseId(clean(input.warehouseId()));
        doc.setTargetWarehouseId(clean(input.targetWarehouseId()));
        doc.setSupplierId(clean(input.supplierId()));
        doc.setHandlerId(clean(input.handlerId()));
        doc.setSourceDocumentId(clean(input.sourceDocumentId()));
        doc.setRemark(clean(input.remark()));
        doc.setCreatorId(actor.id());
        doc.setOperatorName(actor.name());
        doc.setCreatedAt(System.currentTimeMillis());
        doc.setVersion(0);
        required(doc.getWarehouseId(), "warehouse_required");
        if (kind == WarehouseKind.OUT || kind == WarehouseKind.RETURN || kind == WarehouseKind.RESTOCK) {
            required(doc.getRemark(), "remark_required");
        }
        if (kind == WarehouseKind.PURCHASE) {
            try {
                doc.setBusinessDate(LocalDate.parse(Objects.requireNonNullElse(input.businessDate(), "")).toString());
            } catch (DateTimeParseException error) {
                throw WarehouseErrors.invalid("business_date_required");
            }
        }
        if (kind == WarehouseKind.TRANSFER) {
            required(doc.getTargetWarehouseId(), "target_required");
            if (Objects.equals(doc.getWarehouseId(), doc.getTargetWarehouseId())) {
                throw WarehouseErrors.invalid("same_warehouse");
            }
        } else if (doc.getTargetWarehouseId() != null) {
            throw WarehouseErrors.invalid("wrong_reference");
        }
        if (kind == WarehouseKind.PURCHASE || kind == WarehouseKind.RETURN) {
            required(doc.getSupplierId(), "supplier_required");
        } else if (doc.getSupplierId() != null) {
            throw WarehouseErrors.invalid("wrong_reference");
        }
        if (kind == WarehouseKind.RESTOCK) required(doc.getSourceDocumentId(), "source_required");
        else if (kind != WarehouseKind.RETURN && doc.getSourceDocumentId() != null) {
            throw WarehouseErrors.invalid("wrong_reference");
        }
        return doc;
    }

    private static String documentId(Create input, String actor) {
        if (input.clientRequestId() == null) return UUID.randomUUID().toString();
        try {
            var requestId = UUID.fromString(input.clientRequestId());
            var key = input.projectId() + ":" + actor + ":" + requestId;
            return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
        } catch (IllegalArgumentException error) {
            throw WarehouseErrors.invalid("invalid_request");
        }
    }

    private static String fingerprint(WarehouseKind kind, Create input) {
        try {
            var lines = input.lines() == null ? List.of() : input.lines().stream()
                    .map(line -> java.util.Arrays.asList(line.materialId(), line.quantity(), line.unitPrice())).toList();
            var fields = java.util.Arrays.asList(kind.name(), input.projectId(), input.warehouseId(),
                    input.targetWarehouseId(), input.supplierId(), input.handlerId(), input.sourceDocumentId(),
                    input.remark(), lines, input.departmentId(), input.recipientId(), input.applicantId(), input.businessDate());
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(JSON.toJSONString(fields).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void checkPending(WarehouseDocumentEntity doc, Integer version) {
        if (!PENDING.equals(doc.getStatus()) || !Objects.equals(doc.getVersion(), version)) {
            throw WarehouseErrors.conflict("version_conflict");
        }
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static void required(String value, String message) {
        if (value == null) throw WarehouseErrors.invalid(message);
    }

    private static Mono<Actor> actor() {
        return Authentication.currentReactive()
                .switchIfEmpty(Mono.error(UnAuthorizedException.NoStackTrace::new))
                .map(auth -> new Actor(auth.getUser().getId(), auth.getUser().getName()));
    }

    private record Actor(String id, String name) {}
}
