package org.jetlinks.pro.property.base.service;

import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.entity.PropertyOrganizationEntity;
import org.jetlinks.pro.property.base.excel.ArchiveExcel;
import org.jetlinks.pro.property.base.excel.ArchiveExcel.Document;
import org.jetlinks.pro.property.base.excel.ArchiveExcel.SheetData;
import org.jetlinks.pro.property.base.organization.OrganizationType;
import org.jetlinks.pro.property.base.user.UserIdentity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.stereotype.Service;
import org.springframework.transaction.ReactiveTransactionManager;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

@Service
public class PropertyMarkingImportService {
    private static final int MAX_ROWS = 10_000;
    private static final List<String> ORGANIZATION_COLUMNS = List.of(
            "organizationId", "organizationPath", "currentOrganizationType", "newOrganizationType", "version");
    private static final List<String> USER_COLUMNS = List.of(
            "identityUserId", "username", "identityUserName", "currentIdentity", "newIdentity", "version");
    private static final String BOTH = "客户和员工";
    private static final List<String> IDENTITY_OPTIONS = List.of("客户", "员工", BOTH);

    private final PropertyOrganizationService organizations;
    private final PropertyUserService users;
    private final TransactionalOperator transaction;

    public PropertyMarkingImportService(PropertyOrganizationService organizations, PropertyUserService users,
                                        ReactiveTransactionManager transactionManager) {
        this.organizations = organizations;
        this.users = users;
        this.transaction = TransactionalOperator.create(transactionManager);
    }

    public Mono<Document> organizationTemplate() {
        return organizations.tree()
                .flatMapMany(tree -> organizationRows(tree, ""))
                .transform(rows -> AssetsHolder.filterAssets(rows, PropertyOrganizationService.ORGANIZATION,
                        row -> row.get("organizationId"), CrudAssetPermission.save))
                .as(rows -> template(rows, "组织类型导入模板.xlsx", ORGANIZATION_COLUMNS,
                        "newOrganizationType", List.of("项目", "外协单位")));
    }

    private Flux<Map<String, Object>> organizationRows(List<PropertyOrganizationEntity> nodes, String parent) {
        return Flux.fromIterable(nodes).concatMap(node -> {
            String path = parent.isEmpty() ? node.getName() : parent + " / " + node.getName();
            var type = node.getOrganizationType();
            Map<String, Object> row = Map.of("organizationId", node.getId(), "organizationPath", path,
                    "currentOrganizationType", type == null ? "" : type.getText(), "version", node.getVersion());
            return Flux.concat(Mono.just(row), Flux.defer(() -> organizationRows(node.getChildren(), path)));
        });
    }

    public Mono<Document> userTemplate() {
        return AssetsHolder.filterAssets(users.identityImportCandidates(), PropertyUserService.USER,
                        user -> user.getId(), CrudAssetPermission.save)
                .map(user -> {
                    var identities = user.getIdentities();
                    return Map.<String, Object>of("identityUserId", user.getId(),
                            "username", Objects.toString(user.getUsername(), ""),
                            "identityUserName", Objects.toString(user.getName(), ""),
                            "currentIdentity", identities.size() == 2 ? BOTH
                                    : identities.isEmpty() ? "" : identities.get(0).getText(),
                            "version", user.getVersion());
                })
                .as(rows -> template(rows, "物业身份导入模板.xlsx", USER_COLUMNS, "newIdentity", IDENTITY_OPTIONS));
    }

    private Mono<Document> template(Flux<Map<String, Object>> rows, String filename, List<String> columns,
                                    String field, List<String> options) {
        return rows.take(MAX_ROWS + 1L).collectList().map(data -> {
            if (data.size() > MAX_ROWS) throw ArchiveExcel.failure("reference_limit");
            return new Document(filename, new SheetData("导入数据", columns, data), List.of(), Map.of(field, options));
        });
    }

    public Mono<ImportResult> importOrganizations(FilePart file) {
        return ArchiveExcelService.readFile(file, ORGANIZATION_COLUMNS)
                .flatMap(rows -> apply(rows, "organizationId", "newOrganizationType",
                        text -> switch (text) {
                            case "项目" -> OrganizationType.project;
                            case "外协单位" -> OrganizationType.external;
                            default -> null;
                        },
                        row -> organizations.validateTypeUpdate(row.id(), row.value(), row.version()),
                        row -> organizations.updateType(row.id(), row.value(), row.version())));
    }

    public Mono<ImportResult> importUsers(FilePart file) {
        return ArchiveExcelService.readFile(file, USER_COLUMNS)
                .flatMap(rows -> apply(rows, "identityUserId", "newIdentity",
                        text -> switch (text) {
                            case "客户" -> Set.of(UserIdentity.owner);
                            case "员工" -> Set.of(UserIdentity.employee);
                            case BOTH -> Set.of(UserIdentity.owner, UserIdentity.employee);
                            default -> null;
                        },
                        row -> users.validateIdentityUpdate(row.id(), row.version()),
                        row -> users.updateIdentities(row.id(), row.value(), row.version())));
    }

    private <T> Mono<ImportResult> apply(List<Map<String, Object>> rows, String idField, String valueField,
                                         Function<String, T> parse, Function<Marking<T>, Mono<Void>> validate,
                                         Function<Marking<T>, Mono<?>> update) {
        if (rows.size() > MAX_ROWS) return Mono.error(ArchiveExcel.failure("reference_limit"));
        var changes = new ArrayList<Marking<T>>();
        var ids = new HashSet<String>();
        for (int index = 0; index < rows.size(); index++) {
            int line = index + 2;
            var cells = rows.get(index);
            String selection = ArchiveExcel.text(cells, valueField, line, false);
            if (selection == null || selection.isBlank()) continue;
            var value = parse.apply(selection);
            if (value == null) throw ArchiveExcel.cell(line, valueField);
            String id = ArchiveExcel.text(cells, idField, line, true);
            if (!ids.add(id)) throw ArchiveExcel.cell(line, idField);
            changes.add(new Marking<>(line, id, version(cells, line), value));
        }
        if (changes.isEmpty()) return Mono.error(ArchiveExcel.failure("limit"));
        var validated = Flux.fromIterable(changes)
                .concatMap(row -> ImportValidation.at(row.line(), () -> validate.apply(row))).then();
        // 所有行通过后才进入写入阶段。复用单条保存的校验及版本条件，防止预检后数据被并发修改。
        var written = Flux.fromIterable(changes.stream().sorted(Comparator.comparing(Marking::id)).toList())
                .concatMap(row -> ImportValidation.at(row.line(), () -> update.apply(row).thenReturn(1)))
                .count().map(count -> new ImportResult(count.intValue()));
        return validated.then(transaction.transactional(written));
    }

    private long version(Map<String, Object> cells, int line) {
        try {
            long value = Long.parseLong(ArchiveExcel.text(cells, "version", line, true));
            if (value >= 0 && value < Long.MAX_VALUE) return value;
        } catch (NumberFormatException ignored) {
            // 文件中的版本必须与下载模板时一致。
        }
        throw ArchiveExcel.cell(line, "version");
    }

    private record Marking<T>(int line, String id, long version, T value) {}

    public record ImportResult(int count) {}
}
