package org.jetlinks.pro.property.base.service;

import static org.jetlinks.pro.property.base.excel.ArchiveExcel.*;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.bean.FastBeanCopier;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.customer.*;
import org.jetlinks.pro.property.base.entity.*;
import org.jetlinks.pro.property.base.excel.ArchiveExcel;
import org.jetlinks.pro.property.base.excel.ArchiveExcel.Document;
import org.jetlinks.pro.property.base.excel.ArchiveExcel.SheetData;
import org.jetlinks.pro.property.base.excel.ArchiveImportSchema;
import org.jetlinks.pro.property.base.service.SaasArchiveDictionary.Option;
import org.springframework.core.io.buffer.*;
import org.springframework.http.*;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Service;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** 文件接口编排：解析及转换不写库，领域服务整批预检后在一个响应式事务中写入。 */
@Service
@RequiredArgsConstructor
public class ArchiveExcelService {
    private final ArchiveScope scope;
    private final PropertyHouseService houses;
    private final PropertyCustomerService customers;
    private final SaasArchiveDictionary dictionaries;
    private static final Map<String, String> DICTIONARY_FIELDS =
            Map.of(
                    "houseType",
                    "house-type",
                    "houseState",
                    "house-state",
                    "nature",
                    "customer-nature",
                    "certificateType",
                    "certificate-type",
                    "industry", "customer-industry");
    public Mono<Document> template(String projectId, String type) {
        var columns = ArchiveImportSchema.columns(type);
        boolean customer = !"house".equals(type);
        return scope.archiveName(projectId, CrudAssetPermission.read)
                .flatMap(
                        project ->
                                Mono.zip(
                                                houses.export(
                                                        projectId, null, new QueryParamEntity()),
                                                dictionaryItems(type))
                                        .map(tuple -> templateDocument(
                                                project, type, columns, tuple.getT1(), tuple.getT2())));
    }

    private Document templateDocument(
            String project,
            String type,
            List<String> columns,
            List<PropertyHouseService.HouseView> spaces,
            List<Option> items) {
        boolean customer = !"house".equals(type);
        if (spaces.isEmpty()) throw failure("no_spaces");
        if (!customer) return houseTemplate(project, spaces, items);
        var customerOptions = new CustomerImportOptions(type, spaces);
        spaces = spaces.stream().filter(PropertyHouseService.HouseView::isRoom).toList();
        var available = spaces.stream().filter(h -> Boolean.TRUE.equals(h.getCompleted())).toList();
        if (available.isEmpty()) throw failure("no_houses");
        Map<String, List<String>> options = new LinkedHashMap<>();
        DICTIONARY_FIELDS.forEach(
                (field, code) -> {
                    if (!columns.contains(field)) return;
                    var values =
                            items.stream()
                                    .filter(item -> code.equals(item.code()))
                                    .map(Option::text)
                                    .distinct()
                                    .toList();
                    options.put(field, values);
                });
        options.put("spacePath", available.stream().map(PropertyHouseService.HouseView::getFullName)
                .filter(Objects::nonNull).map(String::trim).filter(path -> !path.isBlank()).distinct().sorted().toList());
        customerOptions.addOptions(options);
        String label = "person".equals(type) ? "个人客户" : "企业客户";
        return new Document(
                project + "-" + label + "-下载模板.xlsx",
                new SheetData("导入数据", columns, List.of(example(type, available.get(0), options))),
                List.of(), options);
    }

    private Document houseTemplate(String project, List<PropertyHouseService.HouseView> spaces, List<Option> items) {
        Map<String, List<String>> options = new LinkedHashMap<>();
        for (var sheet : ArchiveImportSchema.HOUSE_SHEETS) {
            options.put(sheet, spaces.stream()
                    .filter(h -> sheet.equals(profileLabel(h)) && !Boolean.TRUE.equals(h.getCompleted()))
                    .map(PropertyHouseService.HouseView::getFullName)
                    .filter(path -> path != null && !path.isBlank())
                    .map(String::trim).distinct().sorted().toList());
        }
        for (var field : List.of("houseType", "houseState")) {
            options.put(field, items.stream().filter(item -> DICTIONARY_FIELDS.get(field).equals(item.code()))
                    .map(Option::text).distinct().toList());
        }
        var sheets = new ArrayList<SheetData>();
        for (var name : ArchiveImportSchema.HOUSE_SHEETS) {
            var row = new LinkedHashMap<String, Object>();
            row.put("spacePath", ArchiveImportSchema.EXAMPLE + switch (name) {
                case "房间" -> "示例小区/1栋/101";
                case "公区" -> "示例小区/中心花园";
                default -> "示例小区/地下车场/A001";
            });
            if ("房间".equals(name)) {
                row.put("houseType", options.get("houseType").stream().findFirst().orElse("住宅"));
                row.put("houseState", options.get("houseState").stream().findFirst().orElse("自住"));
                row.put("buildingArea", "110");
                row.put("insideArea", "90");
                row.put("billingArea", "100");
            } else if ("公区".equals(name)) {
                row.put("commonUse", "绿化");
                row.put("billingArea", "80");
            } else {
                row.put("parkingNature", "产权");
                row.put("billingArea", "12.5");
            }
            sheets.add(new SheetData(name, ArchiveImportSchema.columns(name), List.of(row)));
        }
        return new Document(project + "-房屋资料-下载模板.xlsx", sheets.get(0), sheets.subList(1, 3), options);
    }

    static String profileLabel(PropertyHouseService.HouseView space) {
        if (space.isRoom()) return "房间";
        if ("space-parking-space".equals(space.getSpaceKind())) return "车位";
        if ("space-common-area".equals(space.getSpaceKind()) || "space-site".equals(space.getSpaceKind())) return "公区";
        return null;
    }

    private Map<String, Object> example(
            String type,
            PropertyHouseService.HouseView space,
            Map<String, List<String>> options) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("spacePath", ArchiveImportSchema.EXAMPLE + space.getFullName());
        boolean person = "person".equals(type);
        row.put(person ? "personName" : "companyName", person ? "张三（示例，请替换）" : "示例公司（请替换）");
        row.put(person ? "telephone" : "companyTelephone", "13800138000");
        row.put(person ? "address" : "businessAddress", "示例联系地址");
        row.put(person ? "personalPlates" : "plateNumbers", "渝A12345,渝B12345");
        row.put("email", "sample@example.com");
        row.put("initialPassword", ArchiveImportSchema.EXAMPLE + "请设置独立密码");
        row.put("confirmPassword", ArchiveImportSchema.EXAMPLE + "请再次填写密码");
        row.put("ownerVerification", "未绑定");
        row.put("primaryPayer", "否");
        row.put(person ? "moveInDate" : "entryDate", "2026-01-01");
        for (var field : List.of("nature", "customerStatus", "industry", "gender", "invoiceType", "certificateType")) {
            options.getOrDefault(field, List.of()).stream().findFirst().ifPresent(value -> row.put(field, value));
        }
        if (person) {
            if (row.containsKey("certificateType")) row.put("certificateNumber", "110101199001010015");
            var areas = options.get("parkingArea");
            for (int i = 0; i < areas.size(); i++) {
                var slots = options.get("_parking_" + (i + 1));
                if (!slots.isEmpty()) {
                    row.put("parkingArea", areas.get(i));
                    row.put("parkingSpace", slots.get(0));
                    break;
                }
            }
        } else {
            row.put("contactName", "张三");
            row.put("contactMobile", "13800138000");
            row.put("registeredAddress", "示例注册地址");
        }
        return row;
    }

    public Mono<PropertyHouseService.ImportResult> importHouses(String projectId, FilePart file) {
        return scope.archiveName(projectId, CrudAssetPermission.read)
                .then(readFile(file, "house"))
                .flatMap(
                        rows ->
                                Mono.zip(
                                                dictionaryItems(true, false),
                                                houses.export(
                                                        projectId, null, new QueryParamEntity()))
                                        .map(
                                                tuple ->
                                                        houseRows(
                                                                ArchiveImportMatcher.resolve(
                                                                        rows,
                                                                        "house",
                                                                        tuple.getT2()),
                                                                tuple.getT1())))
                .flatMap(rows -> houses.importRows(projectId, rows));
    }

    private List<PropertyHouseService.HouseWrite> houseRows(
            List<Map<String, Object>> rows, List<Option> items) {
        var result = new ArrayList<PropertyHouseService.HouseWrite>();
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            int line = (int) row.get("_line");
            var sheet = (String) row.get("_sheet");
            boolean room = "房间".equals(sheet);
            boolean parking = "车位".equals(sheet);
            boolean common = "公区".equals(sheet);
            result.add(new PropertyHouseService.HouseWrite(
                    0L,
                    room ? dictionary(row, "houseType", line, true, items) : null,
                    room ? dictionary(row, "houseState", line, true, items) : null,
                    decimal(row, "billingArea", line, true),
                    decimal(row, "buildingArea", line, false),
                    decimal(row, "insideArea", line, false),
                    null, text(row, "remark", line, false), text(row, "spaceId", line, true),
                    text(row, "parkingNature", line, parking), text(row, "commonUse", line, common)));
        }
        return result;
    }

    public Mono<CustomerRequests.ImportResult> importCustomers(
            String projectId, String type, FilePart file) {
        return scope.archiveName(projectId, CrudAssetPermission.read)
                .then(Mono.defer(() -> readFile(file, ArchiveImportSchema.customerType(type))))
                .flatMap(
                        rows ->
                                Mono.zip(
                                                dictionaryItems(type),
                                                houses.export(
                                                        projectId, null, new QueryParamEntity()))
                                        .map(tuple -> customerRows(
                                                ArchiveImportMatcher.resolve(rows, type, tuple.getT2()),
                                                tuple.getT1(), new CustomerImportOptions(type, tuple.getT2()))))
                .flatMap(rows -> customers.importCustomers(projectId, rows));
    }

    private List<CustomerRequests.Create> customerRows(
            List<Map<String, Object>> rows, List<Option> items, CustomerImportOptions options) {
        var result = new ArrayList<CustomerRequests.Create>();
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            int line = i + 2;
            options.convert(row, line);
            var account = CustomerImportOptions.account(row, line);
            row.remove("initialPassword");
            row.remove("confirmPassword");
            var request = FastBeanCopier.copy(row, new CustomerRequests.Create());
            request.setAccount(account);
            request.setIndustry(dictionary(row, "industry", line, false, items));
            request.setSpaceId(text(row, "spaceId", line, true));
            request.setName(text(row, "name", line, true));
            request.setTelephone(text(row, "telephone", line, true));
            request.setCertificateType(dictionary(row, "certificateType", line, false, items));
            request.setNature(
                    dictionary(
                            row,
                            "nature",
                            line,
                            "person".equals(request.getCustomerType()),
                            items));
            result.add(request);
        }
        return result;
    }

    private Mono<List<Map<String, Object>>> readFile(FilePart file, String type) {
        return readFile(file, ArchiveImportSchema.columns(type), "house".equals(type));
    }

    static Mono<List<Map<String, Object>>> readFile(FilePart file, List<String> columns) {
        return readFile(file, columns, false);
    }

    private static Mono<List<Map<String, Object>>> readFile(FilePart file, List<String> columns, boolean profiles) {
        return Mono.defer(
                () -> {
                    if (file == null
                            || !file.filename()
                                    .toLowerCase(Locale.ROOT)
                                    .matches(".*\\.(xlsx|xls)$"))
                        return Mono.error(failure("format"));
                    return DataBufferUtils.join(file.content(), MAX_BYTES)
                            .switchIfEmpty(Mono.error(failure("file")))
                            .map(
                                    buffer -> {
                                        try {
                                            byte[] bytes = new byte[buffer.readableByteCount()];
                                            buffer.read(bytes);
                                            return bytes;
                                        } finally {
                                            DataBufferUtils.release(buffer);
                                        }
                                    })
                            .onErrorMap(DataBufferLimitException.class, error -> failure("size"))
                            .flatMap(
                                    bytes ->
                                            Mono.fromCallable(
                                                            () ->
                                                                    profiles ? ArchiveExcel.readProfiles(bytes) : ArchiveExcel.read(bytes, columns))
                                                    .subscribeOn(Schedulers.boundedElastic()));
                });
    }

    public Mono<Document> exportHouses(String projectId, String spaceId, QueryParamEntity query) {
        return Mono.zip(houses.exportArchive(projectId, spaceId, query), dictionaryItems(false, false))
                .map(
                        tuple -> {
                            var rows =
                                    tuple.getT1().stream()
                                            .map(
                                                    house -> {
                                                        var row =
                                                                new LinkedHashMap<String, Object>(
                                                                        FastBeanCopier.copy(
                                                                                house,
                                                                                new HashMap<
                                                                                        String,
                                                                                        Object>()));
                                                        row.putAll(spaceRow(house));
                                                        if (house.getParkingNature() != null || house.getCommonUse() != null) {
                                                            row.remove("houseType");
                                                            row.remove("houseState");
                                                        }
                                                        display(row, tuple.getT2());
                                                        return (Map<String, Object>) row;
                                                    })
                                            .toList();
                            return new Document(
                                    "房屋资料.xlsx",
                                    new SheetData(
                                            "房屋资料",
                                            concat(columns(false), List.of("parkingNature", "commonUse", "completed")).stream()
                                                    .filter(column -> !"spaceId".equals(column)
                                                            && !"spaceName".equals(column))
                                                    .toList(),
                                            rows),
                                    List.of());
                        });
    }

    public Mono<Document> exportCustomers(
            String projectId, String spaceId, QueryParamEntity query, boolean history) {
        Mono<List<RelationshipView>> links =
                history
                        ? customers.exportHistory(projectId, spaceId, query)
                        : customers
                                .export(projectId, spaceId, query)
                                .map(
                                        list -> {
                                            var rows = new ArrayList<RelationshipView>();
                                            for (var customer : list) {
                                                if (customer.getRelationships().isEmpty()) {
                                                    var empty = new RelationshipView();
                                                    empty.setCustomer(customer);
                                                    rows.add(empty);
                                                } else
                                                    for (var link : customer.getRelationships()) {
                                                        link.setCustomer(customer);
                                                        rows.add(link);
                                                    }
                                            }
                                            if (rows.size() > 10_000)
                                                throw failure("reference_limit");
                                            return rows;
                                        });
        return Mono.zip(links, dictionaryItems(false, true))
                .map(
                        tuple -> {
                            var rows =
                                    tuple.getT1().stream()
                                            .map(
                                                    link -> {
                                                        var row =
                                                                FastBeanCopier.copy(
                                                                        link.getCustomer(),
                                                                        new HashMap<
                                                                                String, Object>());
                                                        row.putAll(
                                                                FastBeanCopier.copy(
                                                                        link,
                                                                        new HashMap<
                                                                                String, Object>()));
                                                        row.put(
                                                                "customerId",
                                                                link.getCustomer() == null
                                                                        ? null
                                                                        : link.getCustomer()
                                                                                .getId());
                                                        row.put("relationshipId", link.getId());
                                                        row.put("spaceName", link.getSpaceName());
                                                        display(row, tuple.getT2());
                                                        return (Map<String, Object>) row;
                                                    })
                                            .toList();
                            return new Document(
                                    history ? "历史客户.xlsx" : "客户资料.xlsx",
                                    new SheetData(
                                            history ? "历史客户" : "客户资料",
                                            concat(
                                                    columns(true),
                                                    List.of(
                                                            "customerId",
                                                            "relationshipId",
                                                            "endTime",
                                                            "endReason")),
                                            rows),
                                    List.of());
                        });
    }

    private Mono<List<Option>> dictionaryItems(String type) {
        if ("company".equals(type)) return dictionaries.items("customer-industry")
                .map(items -> items.stream().filter(Option::enabled).toList());
        return dictionaryItems(true, "person".equals(type));
    }

    private Mono<List<Option>> dictionaryItems(boolean active, boolean customer) {
        var codes = customer
                ? List.of("customer-nature", "certificate-type")
                : List.of("house-type", "house-state");
        return Flux.fromIterable(codes)
                .concatMap(code -> dictionaries.items(code).flatMapMany(Flux::fromIterable))
                .filter(item -> !active || item.enabled())
                .collectList();
    }

    private String dictionary(
            Map<String, Object> row,
            String field,
            int line,
            boolean required,
            List<Option> items) {
        String value = text(row, field, line, required);
        if (value == null) return null;
        var options =
                items.stream()
                        .filter(item -> DICTIONARY_FIELDS.get(field).equals(item.code()))
                        .toList();
        if (options.stream().anyMatch(item -> item.value().equals(value))) return value;
        var matches = options.stream().filter(item -> item.text().equals(value)).toList();
        if (matches.size() != 1) throw cell(line, field);
        return matches.get(0).value();
    }

    private Map<String, Object> spaceRow(PropertyHouseService.HouseView house) {
        var row = new LinkedHashMap<String, Object>();
        row.put("spaceId", house.getSpaceId());
        row.put("spaceName", house.getName());
        row.put("fullName", house.getFullName());
        row.put("spacePath", house.getFullName());
        row.put("completed", Boolean.TRUE.equals(house.getCompleted()) ? "已完善" : "待完善");
        return row;
    }

    private void display(Map<String, Object> row, List<Option> items) {
        DICTIONARY_FIELDS.forEach(
                (field, code) -> {
                    var value = row.get(field);
                    if (value != null)
                        row.put(
                                field,
                                items.stream()
                                        .filter(
                                                item ->
                                                        code.equals(item.code())
                                                                && value.equals(item.value()))
                                        .map(Option::text)
                                        .findFirst()
                                        .orElse(value.toString()));
                });
        if (row.get("customerType") != null)
            row.put("customerType", "person".equals(row.get("customerType")) ? "个人" : "企业");
        for (String field : List.of("startTime", "endTime")) {
            var time = row.get(field);
            if (time instanceof Number number)
                row.put(
                        field,
                        Instant.ofEpochMilli(number.longValue())
                                .atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        }
    }

    private static List<String> concat(List<String> first, List<String> second) {
        var columns = new ArrayList<>(first);
        columns.addAll(second);
        return columns;
    }

    public Mono<Void> write(Document document, ServerHttpResponse response) {
        response.getHeaders()
                .setContentType(
                        MediaType.parseMediaType(
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
        response.getHeaders()
                .setContentDisposition(
                        ContentDisposition.attachment()
                                .filename(document.filename(), StandardCharsets.UTF_8)
                                .build());
        response.getHeaders().setCacheControl("no-store");
        return response.writeWith(ArchiveExcel.write(document));
    }
}
