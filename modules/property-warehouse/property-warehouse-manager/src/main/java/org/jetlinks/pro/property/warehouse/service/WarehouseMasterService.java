package org.jetlinks.pro.property.warehouse.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.ezorm.rdb.operator.dml.query.SortOrder;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.crud.query.QueryHelper;
import org.hswebframework.web.exception.BusinessException;
import org.hswebframework.web.id.IDGenerator;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseDocumentLineEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseMasterEntity;
import org.jetlinks.pro.property.warehouse.entity.WarehouseStockEntity;
import org.jetlinks.pro.property.warehouse.model.WarehouseMasterRequests;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class WarehouseMasterService {
    private static final String SUPPLIER = "SUPPLIER";
    private static final String WAREHOUSE = "WAREHOUSE";
    private static final String CATEGORY = "CATEGORY";
    private static final String MATERIAL = "MATERIAL";
    private static final String ACTIVE_KEY = "active";
    private static final Set<String> KINDS = Set.of(SUPPLIER, WAREHOUSE, CATEGORY, MATERIAL);
    private static final Set<String> TEMPLATE_KINDS = Set.of("IN", "OUT", "COUNT", "TRANSFER", "RESTOCK", "PURCHASE", "RETURN");
    private static final Set<String> SUPPLIER_CATEGORIES = Set.of("清洁用品", "绿化养护", "维修五金", "安防耗材", "照明电气", "办公耗材");

    private final WarehouseAccess access;
    private final DatabaseClient database;
    private final ReactiveRepository<WarehouseMasterEntity, String> masters;
    private final ReactiveRepository<WarehouseDocumentEntity, String> documents;
    private final ReactiveRepository<WarehouseDocumentLineEntity, String> lines;
    private final ReactiveRepository<WarehouseStockEntity, String> stocks;

    public Mono<PagerResult<WarehouseMasterEntity>> query(String kind, String projectId, String keyword,
                                                         String status, int pageIndex, int pageSize) {
        String type = kind(kind);
        Boolean enabled = enabled(status);
        return access.projects(projectId).flatMap(projects -> {
            var query = new QueryParamEntity();
            query.setPageIndex(pageIndex);
            query.setPageSize(pageSize);
            if (projects.isEmpty()) {
                return Mono.just(PagerResult.of(0, List.of(), query));
            }
            var where = query.toQuery()
                    .in("projectId", projects).and("kind", type).and("deleted", false)
                    .orderByAsc("code").orderByAsc("id");
            if (enabled != null) {
                where.and("enabled", enabled);
            }
            if (StringUtils.hasText(keyword)) {
                String search = "%" + keyword.trim() + "%";
                var matches = where.nest().like("code", search).or("name", "like", search);
                if (SUPPLIER.equals(type)) {
                    matches.or("contact", "like", search).or("supplierCategory", "like", search);
                }
                matches.end();
            }
            return QueryHelper.queryPager(query, masters::createQuery)
                    .flatMap(page -> (SUPPLIER.equals(type)
                            ? annotateLastSupply(projects, page.getData())
                            : categoryNames(projects, page.getData())).thenReturn(page));
        });
    }

    private Mono<Void> annotateLastSupply(List<String> projects, List<WarehouseMasterEntity> suppliers) {
        if (suppliers.isEmpty()) return Mono.empty();
        var byId = suppliers.stream().collect(Collectors.toMap(WarehouseMasterEntity::getId, supplier -> supplier));
        return database.sql("""
                select supplier_id, max(completed_at) as latest
                from pm_wh_document
                where project_id in (:projects) and supplier_id in (:suppliers)
                    and kind = 'PURCHASE' and status = 'COMPLETED'
                group by supplier_id
                """).bind("projects", projects).bind("suppliers", byId.keySet())
                .map((row, metadata) -> {
                    byId.get(row.get("supplier_id", String.class)).setLastSupplyAt(row.get("latest", Long.class));
                    return true;
                }).all().then();
    }

    public Mono<Options> options(String projectId) {
        return access.project(projectId)
                .thenMany(masters.createQuery().where("projectId", projectId).and("deleted", false)
                        .orderBy(SortOrder.asc("code"), SortOrder.asc("id")).fetch())
                .collectList()
                .map(rows -> {
                    var byKind = rows.stream().collect(Collectors.groupingBy(WarehouseMasterEntity::getKind));
                    var categories = byKind.getOrDefault(CATEGORY, List.of());
                    var materials = byKind.getOrDefault(MATERIAL, List.of());
                    applyCategoryNames(materials, categories);
                    return new Options(byKind.getOrDefault(WAREHOUSE, List.of()), byKind.getOrDefault(SUPPLIER, List.of()),
                            categories, materials);
                });
    }

    public record Options(List<WarehouseMasterEntity> warehouses, List<WarehouseMasterEntity> suppliers,
                          List<WarehouseMasterEntity> categories, List<WarehouseMasterEntity> materials) {
    }

    @Transactional
    public Mono<WarehouseMasterEntity> create(String kind, WarehouseMasterRequests.Input input) {
        String projectId = required(input.projectId(), "project_required");
        var row = newRow(projectId, kind(kind), input);
        return access.writableProject(projectId)
                .then(Mono.defer(() -> validateReferences(row, null)))
                .then(Mono.defer(() -> insert(row)));
    }

    @Transactional
    public Mono<WarehouseMasterEntity> update(String kind, String id, WarehouseMasterRequests.Input input) {
        String projectId = required(input.projectId(), "project_required");
        String type = kind(kind);
        return access.writableProject(projectId).then(requireExisting(projectId, type, id)).flatMap(old -> {
            requireVersion(old, input.version());
            var row = newRow(projectId, type, input);
            row.setId(old.getId());
            row.setVersion(old.getVersion() + 1);
            if (input.enabled() == null) {
                row.setEnabled(old.getEnabled());
            }
            return validateReferences(row, old).then(Mono.defer(() -> update(old, row))).thenReturn(row);
        });
    }

    @Transactional
    public Mono<Void> delete(String kind, String id, int version) {
        String type = kind(kind);
        return access.projects(null).flatMap(projects -> {
            if (projects.isEmpty()) {
                return Mono.error(error("missing", 404));
            }
            return masters.createQuery().setParam(forUpdate()).where("id", id).and("kind", type).and("deleted", false)
                    .in("projectId", projects).fetchOne().switchIfEmpty(Mono.error(error("missing", 404)));
        }).flatMap(row -> {
            requireVersion(row, version);
            return access.writableProject(row.getProjectId()).then(referenced(row)).flatMap(used -> {
                if (used) {
                    return Mono.error(error("referenced", 409));
                }
                return masters.createUpdate().set("version", version + 1).set("deleted", true)
                        .set("enabled", false).set("activeKey", row.getId())
                        .where("id", row.getId()).and("version", version).and("deleted", false)
                        .execute().doOnNext(WarehouseMasterService::requireChanged).then();
            });
        });
    }

    @Transactional
    public Mono<List<WarehouseMasterEntity>> importRows(String kind, WarehouseMasterRequests.Import request) {
        String type = kind(kind);
        String projectId = request.projectId();
        if (!MATERIAL.equals(type) && !SUPPLIER.equals(type)) {
            return Mono.error(error("import_kind", 400));
        }
        return access.writableProject(projectId).then(Mono.defer(() -> {
            List<WarehouseMasterEntity> rows = request.items().stream().map(item -> {
                if (item.projectId() != null && !projectId.equals(item.projectId())) {
                    throw error("project_mismatch", 400);
                }
                return newRow(projectId, type, item);
            }).toList();
            // 固定加锁顺序，使并发物资导入可以安全复用同一组分类。
            List<String> categoryIds = rows.stream().map(WarehouseMasterEntity::getCategoryId)
                    .filter(Objects::nonNull).distinct().sorted().toList();
            return Flux.fromIterable(categoryIds).concatMap(id -> reserve(projectId, CATEGORY, id)).collectList()
                    .flatMap(categories -> {
                        applyCategoryNames(rows, categories);
                        return Flux.fromIterable(rows).concatMap(this::insert).collectList();
                    });
        }));
    }

    /** 内部引用检查使用调用方已授权的项目，并要求当前档案可用。 */
    public Mono<WarehouseMasterEntity> require(String projectId, String kind, String id) {
        return requireExisting(projectId, kind, id).flatMap(WarehouseMasterService::requireEnabled);
    }

    /** 历史单据可以继续读取已停用的档案。 */
    public Mono<WarehouseMasterEntity> requireExisting(String projectId, String kind, String id) {
        return find(projectId, kind, id, new QueryParamEntity());
    }

    private Mono<WarehouseMasterEntity> find(String projectId, String kind, String id, QueryParamEntity query) {
        if (!StringUtils.hasText(projectId) || !StringUtils.hasText(id)) {
            return Mono.error(error("missing", 404));
        }
        return masters.createQuery().setParam(query).where("projectId", projectId).and("kind", kind).and("id", id)
                .and("deleted", false).fetchOne().switchIfEmpty(Mono.error(error("missing", 404)));
    }

    /** 新增引用在调用方事务中锁定档案，与逻辑删除互斥。 */
    public Mono<WarehouseMasterEntity> reserve(String projectId, String kind, String id) {
        return find(projectId, kind, id, forUpdate()).flatMap(WarehouseMasterService::requireEnabled);
    }

    /** 完成既有单据时仍锁定档案，避免库存并发更新丢失。 */
    public Mono<WarehouseMasterEntity> reserveExisting(String projectId, String kind, String id) {
        return find(projectId, kind, id, forUpdate());
    }

    private static QueryParamEntity forUpdate() {
        var query = new QueryParamEntity();
        query.setForUpdate(true);
        return query;
    }

    private static Mono<WarehouseMasterEntity> requireEnabled(WarehouseMasterEntity row) {
        return Boolean.TRUE.equals(row.getEnabled()) ? Mono.just(row) : Mono.error(error("disabled", 409));
    }

    private Mono<Boolean> referenced(WarehouseMasterEntity row) {
        String id = row.getId();
        String projectId = row.getProjectId();
        return switch (row.getKind()) {
            case CATEGORY -> masters.createQuery().where("projectId", projectId)
                    .and("kind", MATERIAL).and("categoryId", id).and("deleted", false).fetchOne().hasElement();
            case SUPPLIER -> documents.createQuery().where("projectId", projectId)
                    .and("supplierId", id).fetchOne().hasElement();
            case WAREHOUSE -> documents.createQuery().where("projectId", projectId)
                    .nest().and("warehouseId", id).or("targetWarehouseId", id).end().fetchOne().hasElement()
                    .flatMap(used -> used ? Mono.just(true) : stocks.createQuery().where("projectId", projectId)
                            .and("warehouseId", id).fetchOne().hasElement());
            case MATERIAL -> lines.createQuery().where("projectId", projectId)
                    .and("materialId", id).fetchOne().hasElement()
                    .flatMap(used -> used ? Mono.just(true) : stocks.createQuery().where("projectId", projectId)
                            .and("materialId", id).fetchOne().hasElement());
            default -> Mono.error(error("kind", 400));
        };
    }

    private Mono<Void> validateReferences(WarehouseMasterEntity row, WarehouseMasterEntity old) {
        return switch (row.getKind()) {
            case MATERIAL -> {
                boolean unchanged = old != null && Objects.equals(old.getCategoryId(), row.getCategoryId());
                Mono<WarehouseMasterEntity> category = unchanged
                        ? requireExisting(row.getProjectId(), CATEGORY, row.getCategoryId())
                        : reserve(row.getProjectId(), CATEGORY, row.getCategoryId());
                yield category.doOnNext(value -> row.setCategoryName(value.getName())).then();
            }
            case WAREHOUSE -> access.employee(row.getProjectId(), row.getManagerId())
                    .doOnNext(employee -> row.setManagerName(employee.name())).then();
            default -> Mono.empty();
        };
    }

    private Mono<WarehouseMasterEntity> insert(WarehouseMasterEntity row) {
        row.setId(IDGenerator.MD5.generate());
        return masters.insert(row).thenReturn(row).onErrorMap(failure -> duplicate(failure, row.getCode()));
    }

    private Mono<Integer> update(WarehouseMasterEntity old, WarehouseMasterEntity row) {
        var update = masters.createUpdate().set(row);
        if (row.getRemark() == null) {
            update.setNull("remark");
        }
        if (SUPPLIER.equals(row.getKind()) && row.getAddress() == null) {
            update.setNull("address");
        }
        if (WAREHOUSE.equals(row.getKind()) && row.getArea() == null) {
            update.setNull("area");
        }
        return update.where("id", old.getId()).and("version", old.getVersion()).and("deleted", false)
                .execute().doOnNext(WarehouseMasterService::requireChanged)
                .onErrorMap(failure -> duplicate(failure, row.getCode()));
    }

    private Mono<Void> categoryNames(List<String> projects, List<WarehouseMasterEntity> rows) {
        var ids = rows.stream().map(WarehouseMasterEntity::getCategoryId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Mono.empty();
        }
        return masters.createQuery().in("projectId", projects).in("id", ids).and("kind", CATEGORY)
                .and("deleted", false).fetch().collectList().doOnNext(categories -> applyCategoryNames(rows, categories)).then();
    }

    private static void applyCategoryNames(List<WarehouseMasterEntity> rows, List<WarehouseMasterEntity> categories) {
        var byId = categories.stream().collect(Collectors.toMap(WarehouseMasterEntity::getId, WarehouseMasterEntity::getName));
        rows.forEach(row -> row.setCategoryName(byId.get(row.getCategoryId())));
    }

    private static WarehouseMasterEntity newRow(String projectId, String kind, WarehouseMasterRequests.Input input) {
        var row = new WarehouseMasterEntity();
        row.setProjectId(projectId);
        row.setKind(kind);
        row.setCode(required(input.code(), "code_required"));
        row.setName(required(input.name(), "name_required"));
        row.setEnabled(!Boolean.FALSE.equals(input.enabled()));
        row.setDeleted(false);
        row.setActiveKey(ACTIVE_KEY);
        row.setVersion(1);
        row.setRemark(optional(input.remark()));
        switch (kind) {
            case SUPPLIER -> {
                String category = required(input.supplierCategory(), "supplier_category_required");
                if (!SUPPLIER_CATEGORIES.contains(category)) {
                    throw error("supplier_category_invalid", 400);
                }
                row.setSupplierCategory(category);
                row.setContact(required(input.contact(), "supplier_contact_required"));
                row.setTelephone(required(input.telephone(), "supplier_telephone_required"));
                row.setAddress(optional(input.address()));
            }
            case WAREHOUSE -> {
                row.setManagerId(required(input.managerId(), "manager_required"));
                row.setArea(input.area());
                row.setTemplates(templates(input.templates()));
            }
            case MATERIAL -> {
                row.setCategoryId(required(input.categoryId(), "category_required"));
                row.setSpec(required(input.spec(), "spec_required"));
                row.setUnit(required(input.unit(), "unit_required"));
                row.setSafetyQuantity(Objects.requireNonNullElse(input.safetyQuantity(), BigDecimal.ZERO));
                row.setReferencePrice(Objects.requireNonNullElse(input.referencePrice(), BigDecimal.ZERO));
            }
            default -> {
                // 分类只需要通用字段。
            }
        }
        return row;
    }

    private static Map<String, Map<String, Object>> templates(Map<String, Map<String, Object>> templates) {
        if (templates == null || templates.isEmpty()) {
            return Map.of();
        }
        var normalized = new LinkedHashMap<String, Map<String, Object>>();
        templates.forEach((key, value) -> {
            String type = key.toUpperCase(Locale.ROOT);
            if (!TEMPLATE_KINDS.contains(type) || value == null || normalized.putIfAbsent(type, value) != null) {
                throw error("template", 400);
            }
            Object paper = value.get("paper");
            if (paper != null && !Set.of("A4", "A5").contains(paper)) {
                throw error("template", 400);
            }
        });
        return normalized;
    }

    private static String kind(String kind) {
        String type = kind.toUpperCase(Locale.ROOT);
        if (!KINDS.contains(type)) {
            throw error("kind", 400);
        }
        return type;
    }

    private static Boolean enabled(String status) {
        if (!StringUtils.hasText(status)) {
            return null;
        }
        return switch (status.toLowerCase(Locale.ROOT)) {
            case "enabled" -> true;
            case "disabled" -> false;
            default -> throw error("status", 400);
        };
    }

    private static String required(String value, String errorKey) {
        if (!StringUtils.hasText(value)) {
            throw error(errorKey, 400);
        }
        return value.trim();
    }

    private static String optional(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static void requireVersion(WarehouseMasterEntity row, Integer version) {
        if (!Objects.equals(row.getVersion(), version)) {
            throw error("version_conflict", 409);
        }
    }

    private static void requireChanged(int rows) {
        if (rows != 1) {
            throw error("version_conflict", 409);
        }
    }

    private static Throwable duplicate(Throwable failure, String code) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.springframework.dao.DuplicateKeyException
                    || cause instanceof org.hswebframework.ezorm.rdb.exception.DuplicateKeyException) {
                return new BusinessException.NoStackTrace("error.property_warehouse_master_duplicate",
                        "error.property_warehouse_master_duplicate", 409, code);
            }
        }
        return failure;
    }

    private static BusinessException error(String code, int status) {
        return new BusinessException.NoStackTrace("error.property_warehouse_master_" + code, status);
    }
}
