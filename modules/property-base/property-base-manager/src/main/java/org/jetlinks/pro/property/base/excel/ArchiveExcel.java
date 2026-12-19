package org.jetlinks.pro.property.base.excel;

import org.apache.poi.ss.usermodel.*;
import org.hswebframework.reactor.excel.CellDataType;
import org.hswebframework.reactor.excel.ExcelHeader;
import org.hswebframework.reactor.excel.poi.options.WorkbookOption;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.io.excel.ExcelUtils;
import org.springframework.core.io.buffer.DataBuffer;

import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;

/** ExcelUtils 负责输出；读取使用其 POI 底层保留物理行号，房屋资料按工作表名称解析，禁止公式和静默跳行。 */
public final class ArchiveExcel {
    public static final int MAX_BYTES = 10 * 1024 * 1024;
    public static final List<String> SPACE =
            List.of("spaceId", "spaceName", "fullName");
    public static final List<String> HOUSE =
            List.of(
                    "spaceId",
                    "houseType",
                    "houseState",
                    "billingArea",
                    "buildingArea",
                    "insideArea",
                    "remark");
    public static final List<String> CUSTOMER =
            List.of(
                    "userId",
                    "customerType",
                    "name",
                    "telephone",
                    "email",
                    "address",
                    "certificateType",
                    "certificateNumber",
                    "creditCode",
                    "legalRepresentative",
                    "registeredAddress",
                    "spaceId",
                    "nature",
                    "startTime");
    private static final Map<String, String> HEADERS = new LinkedHashMap<>();
    private static final Map<String, String> GUIDES = new LinkedHashMap<>();
    private static final Set<String> NUMBERS = Set.of("billingArea", "buildingArea", "insideArea");
    private static final Set<String> CUSTOMER_DATES =
            Set.of("birthDate", "moveInDate", "entryDate", "leaseStart", "leaseEnd");
    private static final Set<String> DATES = Set.of("startTime", "endTime");

    static {
        HEADERS.put("completed", "房屋资料状态");
        HEADERS.put("spacePath", "完整房屋路径");
        HEADERS.put("personName", "客户名称");
        HEADERS.put("companyName", "企业名称");
        HEADERS.put("gender", "性别");
        HEADERS.put("birthDate", "出生日期");
        HEADERS.put("customerStatus", "客户状态");
        HEADERS.put("ownerVerification", "业主端认证状态");
        HEADERS.put("customerTags", "客户标签");
        HEADERS.put("backupPhone", "备用电话");
        HEADERS.put("emergencyPerson", "紧急联系人姓名");
        HEADERS.put("emergencyRelation", "紧急联系人关系");
        HEADERS.put("emergencyPhone", "紧急联系人电话");
        HEADERS.put("cardNumber", "门禁卡号");
        HEADERS.put("personalPlates", "名下车牌号");
        HEADERS.put("parkingArea", "车场");
        HEADERS.put("parkingSpace", "关联车位号");
        HEADERS.put("invoiceType", "发票类型偏好");
        HEADERS.put("invoiceTitle", "默认开票抬头");
        HEADERS.put("resident", "是否常住");
        HEADERS.put("ownershipNumber", "产权证号 / 购房合同号");
        HEADERS.put("primaryPayer", "是否主缴费人");
        HEADERS.put("moveInDate", "入住日期");
        HEADERS.put("leaseNumber", "租赁合同编号");
        HEADERS.put("leaseStart", "租期开始日期");
        HEADERS.put("leaseEnd", "租期结束日期");
        HEADERS.put("industry", "行业 / 经营业态");
        HEADERS.put("contactName", "经办人 / 店长姓名");
        HEADERS.put("contactTitle", "经办人职务");
        HEADERS.put("contactMobile", "经办人手机号");
        HEADERS.put("companyTelephone", "企业联系电话");
        HEADERS.put("emergencyName", "紧急联系人");
        HEADERS.put("companyEmergencyPhone", "紧急联系电话");
        HEADERS.put("businessAddress", "经营地址");
        HEADERS.put("companyInvoiceTitle", "开票抬头");
        HEADERS.put("taxNumber", "纳税人识别号");
        HEADERS.put("bankName", "开户银行");
        HEADERS.put("bankAccount", "银行账号");
        HEADERS.put("invoiceAddress", "开票地址与电话");
        HEADERS.put("plateNumbers", "登记车牌号");
        HEADERS.put("entryDate", "入驻日期");
        HEADERS.put("loginName", "登录账号");
        HEADERS.put("initialPassword", "初始密码");
        HEADERS.put("confirmPassword", "确认密码");
        HEADERS.put("username", "用户账号");
        HEADERS.put("identityUserId", "用户标识（请勿修改）");
        HEADERS.put("identityUserName", "用户姓名");
        HEADERS.put("currentIdentity", "当前物业身份");
        HEADERS.put("newIdentity", "待设置物业身份");
        HEADERS.put("spaceId", "房屋标识（请勿修改）");
        HEADERS.put("spaceName", "房屋名称（只读）");
        HEADERS.put("fullName", "完整房屋路径（只读）");
        HEADERS.put("spaceTypeName", "房屋类型（只读）");
        HEADERS.put("spaceLocation", "房屋层级（只读）");
        HEADERS.put("houseType", "房屋类型");
        HEADERS.put("houseState", "房态");
        HEADERS.put("billingArea", "计费面积（㎡）");
        HEADERS.put("buildingArea", "建筑面积（㎡）");
        HEADERS.put("insideArea", "套内面积（㎡）");
        HEADERS.put("parkingNature", "车位性质");
        HEADERS.put("commonUse", "公区用途");
        HEADERS.put("remark", "备注");
        HEADERS.put("userId", "用户标识");
        HEADERS.put("customerType", "客户类型");
        HEADERS.put("name", "姓名或企业名称");
        HEADERS.put("telephone", "联系电话");
        HEADERS.put("email", "电子邮箱");
        HEADERS.put("address", "联系地址");
        HEADERS.put("certificateType", "证件类型");
        HEADERS.put("certificateNumber", "证件号码");
        HEADERS.put("creditCode", "统一社会信用代码");
        HEADERS.put("legalRepresentative", "法定代表人");
        HEADERS.put("registeredAddress", "注册地址");
        HEADERS.put("nature", "客户性质");
        HEADERS.put("startTime", "开始时间");
        HEADERS.put("endTime", "结束时间");
        HEADERS.put("endReason", "结束原因");
        HEADERS.put("customerId", "客户标识");
        HEADERS.put("relationshipId", "关联标识");
        HEADERS.put("field", "字段");
        HEADERS.put("description", "填写说明");
        HEADERS.put("typeCode", "字典分类");
        HEADERS.put("value", "选项编码（系统使用）");
        HEADERS.put("text", "选项名称（可直接填写）");
        HEADERS.put("projectName", "所属项目");
        HEADERS.put("id", "档案标识");
        HEADERS.put("projectId", "项目标识");
        HEADERS.put("rootId", "根节点标识");
        HEADERS.put("version", "数据版本");
        HEADERS.put("deleted", "已删除");
        HEADERS.put("deletedTime", "删除时间");
        HEADERS.put("createTime", "创建时间");
        HEADERS.put("modifyTime", "修改时间");
        HEADERS.put("modifierId", "修改人标识");
        HEADERS.put("modifierName", "修改人");
        GUIDES.put("loginName", "留空使用个人联系电话或企业经办人手机号。");
        GUIDES.put("initialPassword", "仅新开账号时必填，请为每位客户设置独立的初始密码，妥善保管文件。");
        GUIDES.put("confirmPassword", "新开账号时必填，两次输入须一致。");
        GUIDES.put("contactName", "办理账号时必填，填写经办人姓名");
        GUIDES.put("contactMobile", "企业开户时必填");
        GUIDES.put("spaceId", "必填，复制房屋参考中的房屋标识");
        GUIDES.put("spacePath", "必填，从下拉列表选择本项目已完善资料的房间");
        GUIDES.put("companyTelephone", "必填，按文本填写企业联系电话");
        GUIDES.put("parkingArea", "选填，请先选择车场，再选择该车场下的车位");
        GUIDES.put("parkingSpace", "选择车场后必填，更换车场后请重新选择车位");
        for (var key : List.of("personalPlates", "plateNumbers"))
            GUIDES.put(key, "选填，多个车牌用中文或英文逗号分隔");
        for (var key : CUSTOMER_DATES) GUIDES.put(key, "选填，日期格式 yyyy-MM-dd");
        GUIDES.put("personName", "必填，与联系电话共同识别同一文件中的客户");
        GUIDES.put("companyName", "必填，与联系电话共同识别同一文件中的客户");
        GUIDES.put("houseType", "仅房间必填，从下拉列表选择房屋类型");
        GUIDES.put("houseState", "仅房间必填，从下拉列表选择房态");
        GUIDES.put("parkingNature", "仅车位必填，例如产权、租赁，最多64个字符");
        GUIDES.put("commonUse", "仅公区必填，例如绿化、公共活动，最多128个字符");
        GUIDES.put("billingArea", "必填，大于0，最多2位小数");
        GUIDES.put("buildingArea", "选填，非负，最多2位小数");
        GUIDES.put("insideArea", "选填，非负，最多2位小数");
        GUIDES.put("remark", "选填，备注");
        GUIDES.put("userId", "必填，复制用户参考中的用户标识");
        GUIDES.put("customerType", "必填，填写个人或企业");
        GUIDES.put("name", "必填，姓名或企业名称");
        GUIDES.put("telephone", "必填，联系电话按文本填写");
        GUIDES.put("email", "选填，电子邮箱");
        GUIDES.put("address", "选填，联系地址");
        GUIDES.put("certificateType", "个人选填，填写证件类型名称；企业留空");
        GUIDES.put("certificateNumber", "选择身份证时必填，企业留空");
        GUIDES.put("creditCode", "企业选填，个人留空");
        GUIDES.put("legalRepresentative", "企业选填，个人留空");
        GUIDES.put("registeredAddress", "企业选填，个人留空");
        GUIDES.put("nature", "个人必填，填写客户性质名称，例如业主、租户、家人；企业留空");
        GUIDES.put("startTime", "系统自动记录开始时间，无需填写");
    }

    private ArchiveExcel() {}

    public static List<String> columns(boolean customer) {
        var keys = new LinkedHashSet<>(SPACE);
        keys.addAll(customer ? CUSTOMER : HOUSE);
        return List.copyOf(keys);
    }

    public record SheetData(String name, List<String> columns, List<Map<String, Object>> rows) {}

    public record Document(
            String filename,
            SheetData data,
            List<SheetData> references,
            Map<String, List<String>> options) {
        public Document(String filename, SheetData data, List<SheetData> references) {
            this(filename, data, references, Map.of());
        }
    }

    public static Flux<DataBuffer> write(Document document) {
        var headers =
                document.data().columns().stream()
                        .map(
                                key ->
                                        new ExcelHeader(
                                                key,
                                                header(key),
                                                NUMBERS.contains(key)
                                                        ? CellDataType.NUMBER
                                                        : CellDataType.STRING))
                        .toList();
        return Flux.defer(
                        () ->
                                ExcelUtils.write(
                                        headers,
                                        Flux.fromIterable(document.data().rows()),
                                        "xlsx",
                                        WorkbookOption.of(
                                                book -> configureWorkbook(book, document))))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private static void configureWorkbook(Workbook book, Document document) {
        var dataSheet = book.createSheet(document.data().name());
        configure(dataSheet, document.data().columns());
        if (document.data().columns().contains("spacePath"))
            headerRow(dataSheet, document.data().columns(), true);
        for (var reference : document.references()) {
            var sheet = book.createSheet(reference.name());
            configure(sheet, reference.columns());
            headerRow(sheet, reference.columns(), "填写示例".equals(reference.name())
                    || ArchiveImportSchema.HOUSE_SHEETS.contains(reference.name()));
            for (int r = 0; r < reference.rows().size(); r++) {
                var row = sheet.createRow(r + 1);
                for (int c = 0; c < reference.columns().size(); c++) {
                    var value = reference.rows().get(r).get(reference.columns().get(c));
                    row.createCell(c, CellType.STRING)
                            .setCellValue(value == null ? "" : value.toString());
                }
            }
        }
        ArchiveDropdowns.configure(book, document);
    }

    private static void headerRow(Sheet sheet, List<String> columns, boolean markRequired) {
        var book = sheet.getWorkbook();
        var normal = book.createCellStyle();
        var normalFont = book.createFont();
        normalFont.setBold(true);
        normalFont.setColor(IndexedColors.BLACK.getIndex());
        normal.setFont(normalFont);
        var required = book.createCellStyle();
        required.cloneStyleFrom(normal);
        var requiredFont = book.createFont();
        requiredFont.setBold(true);
        requiredFont.setColor(IndexedColors.RED.getIndex());
        required.setFont(requiredFont);
        var row = sheet.createRow(0);
        for (int c = 0; c < columns.size(); c++) {
            var key = columns.get(c);
            var cell = row.createCell(c);
            cell.setCellValue(header(key));
            cell.setCellStyle(
                    markRequired && (ArchiveImportSchema.required(key)
                            || (columns.contains("companyName") && ("contactName".equals(key)
                                    || "contactMobile".equals(key)))) ? required : normal);
        }
    }

    private static void configure(Sheet sheet, List<String> columns) {
        sheet.createFreezePane(0, 1);
        var textStyle = sheet.getWorkbook().createCellStyle();
        textStyle.setDataFormat(sheet.getWorkbook().createDataFormat().getFormat("@"));
        for (int c = 0; c < columns.size(); c++) {
            String key = columns.get(c);
            sheet.setColumnWidth(
                    c,
                    ("spacePath".equals(key)
                                    ? 60
                                    : Math.min(60, Math.max(18, header(key).length() * 2 + 2)))
                            * 256);
            // 预设文本列，业务人员在Excel编辑标识、电话和证件时也不会丢前导零。
            if (!NUMBERS.contains(key)) sheet.setDefaultColumnStyle(c, textStyle);
            if ("description".equals(key)) sheet.setColumnWidth(c, 104 * 256);
        }
    }

    public static List<Map<String, Object>> read(byte[] bytes, boolean customer) {
        return read(bytes, columns(customer), customer ? CUSTOMER : HOUSE);
    }

    public static List<Map<String, Object>> read(byte[] bytes, List<String> columns) {
        return read(bytes, columns, columns);
    }

    private static List<Map<String, Object>> read(
            byte[] bytes, List<String> columns, List<String> required) {
        if (bytes.length == 0 || bytes.length > MAX_BYTES) throw failure("file");
        try (var book = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            if (book.getNumberOfSheets() == 0) throw failure("file");
            return readSheet(book.getSheetAt(0), columns, required, false);
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw failure("file");
        }
    }

    public static List<Map<String, Object>> readProfiles(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > MAX_BYTES) throw failure("file");
        try (var book = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            var result = new ArrayList<Map<String, Object>>();
            for (var name : ArchiveImportSchema.HOUSE_SHEETS) {
                var sheet = book.getSheet(name);
                if (sheet == null) throw failure("headers");
                var columns = ArchiveImportSchema.columns(name);
                result.addAll(readSheet(sheet, columns, columns, true));
            }
            if (result.isEmpty()) throw failure("profiles_empty");
            return result;
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw failure("file");
        }
    }

    private static List<Map<String, Object>> readSheet(
            Sheet sheet, List<String> columns, List<String> required, boolean profiles) {
        var title = sheet.getRow(0);
        if (title == null || title.getLastCellNum() > 80) throw failure("headers");
        Map<Integer, String> keys = new LinkedHashMap<>();
        var seen = new HashSet<String>();
        for (int c = 0; c < title.getLastCellNum(); c++) {
            var cell = title.getCell(c);
            if (cell == null || cell.getCellType() != CellType.STRING) throw failure("headers");
            String text = cell.getStringCellValue().trim();
            String key =
                    HEADERS.entrySet().stream()
                            .filter(e -> e.getValue().equals(text)
                                    || ("spacePath".equals(e.getKey()) && "完整空间路径".equals(text)))
                            .map(Map.Entry::getKey)
                            .findFirst()
                            .orElse(null);
            if (key == null || !columns.contains(key) || !seen.add(key))
                throw failure("headers");
            keys.put(c, key);
        }
        if (!seen.containsAll(required)) throw failure("headers");
        int last = sheet.getLastRowNum();
        while (last > 0 && blank(sheet.getRow(last), keys.size())) last--;
        if (!profiles && last == 0) throw failure("limit");
        var result = new ArrayList<Map<String, Object>>();
        for (int r = 1; r <= last; r++) {
            var row = sheet.getRow(r);
            if (profiles && blank(row, keys.size())) continue;
            if (blank(row, keys.size())) throw cell(r + 1, "spacePath");
            for (int c = keys.size(); c < row.getLastCellNum(); c++) {
                var extra = row.getCell(c);
                if (extra != null
                        && extra.getCellType() != CellType.BLANK
                        && (extra.getCellType() != CellType.STRING
                                || !extra.getStringCellValue().isBlank()))
                    throw failure("headers");
            }
            var values = new LinkedHashMap<String, Object>();
            for (var column : keys.entrySet()) {
                var source = row.getCell(column.getKey());
                String key = column.getValue();
                if (source == null || source.getCellType() == CellType.BLANK) continue;
                Object value;
                if (source.getCellType() == CellType.FORMULA
                        || source.getCellType() == CellType.ERROR) throw cell(r + 1, key);
                if (source.getCellType() == CellType.STRING) {
                    String raw = source.getStringCellValue();
                    value = "initialPassword".equals(key) || "confirmPassword".equals(key) ? raw : raw.trim();
                } else if (source.getCellType() == CellType.NUMERIC && NUMBERS.contains(key)) {
                    value =
                            new BigDecimal(
                                    org.apache.poi.ss.util.NumberToTextConverter.toText(
                                            source.getNumericCellValue()));
                } else if (source.getCellType() == CellType.NUMERIC
                        && CUSTOMER_DATES.contains(key)
                        && DateUtil.isCellDateFormatted(source)) {
                    value = source.getLocalDateTimeCellValue().toLocalDate().toString();
                } else if (source.getCellType() == CellType.NUMERIC
                        && DATES.contains(key)
                        && DateUtil.isCellDateFormatted(source)) {
                    value =
                            source.getLocalDateTimeCellValue()
                                    .atZone(ZoneId.systemDefault())
                                    .toInstant()
                                    .toEpochMilli();
                } else throw cell(r + 1, key);
                if (!value.toString().isBlank()) values.put(key, value);
            }
            if (profiles || columns.contains("initialPassword")) {
                if (values.values().stream().anyMatch(v -> v.toString().startsWith(ArchiveImportSchema.EXAMPLE)))
                    throw new BusinessException.NoStackTrace("error.property_excel_example", "error.property_excel_example",
                            400, sheet.getSheetName(), r + 1);
            }
            if (profiles) {
                values.put("_sheet", sheet.getSheetName());
                values.put("_line", r + 1);
            }
            result.add(values);
        }
        return result;
    }

    private static boolean blank(Row row, int width) {
        if (row == null) return true;
        for (int c = 0; c < Math.max(width, row.getLastCellNum()); c++) {
            var cell = row.getCell(c);
            if (cell != null
                    && cell.getCellType() != CellType.BLANK
                    && (cell.getCellType() != CellType.STRING
                            || !cell.getStringCellValue().isBlank())) return false;
        }
        return true;
    }

    public static String text(Map<String, Object> values, String field, int row, boolean required) {
        var value = values.get(field);
        if (value == null || value.toString().isBlank()) {
            if (required) throw cell(row, field);
            return null;
        }
        return value.toString();
    }

    public static BigDecimal decimal(
            Map<String, Object> values, String field, int row, boolean required) {
        String text = text(values, field, row, required);
        if (text == null) return null;
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException ex) {
            throw cell(row, field);
        }
    }

    public static Long date(Map<String, Object> values, String field, int row, boolean required) {
        Object value = values.get(field);
        if (value instanceof Long time) return time;
        String text = text(values, field, row, required);
        if (text == null) return null;
        try {
            if (text.length() == 10)
                return LocalDate.parse(
                                text,
                                DateTimeFormatter.ofPattern("uuuu-MM-dd")
                                        .withResolverStyle(ResolverStyle.STRICT))
                        .atStartOfDay(ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli();
            if (text.length() == 19 && text.charAt(10) == ' ')
                return LocalDateTime.parse(
                                text,
                                DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
                                        .withResolverStyle(ResolverStyle.STRICT))
                        .atZone(ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli();
            return OffsetDateTime.parse(text).toInstant().toEpochMilli();
        } catch (java.time.DateTimeException ex) {
            throw cell(row, field);
        }
    }

    public static String header(String key) {
        return HEADERS.getOrDefault(key, key);
    }

    public static String guide(String key) {
        return GUIDES.getOrDefault(key, "选填");
    }

    public static BusinessException cell(int row, String field) {
        return new BusinessException.NoStackTrace(
                "error.property_excel_cell", "error.property_excel_cell", 400, row, header(field));
    }

    public static BusinessException failure(String reason) {
        return new BusinessException.NoStackTrace("error.property_excel_" + reason, 400);
    }
}
