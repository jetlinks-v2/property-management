package org.jetlinks.pro.property.finance.service;

import org.jetlinks.pro.property.finance.calculation.ChargeFormulaParser;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.standard.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

/** 项目专属模板。档位为每个抄表月的累计用量上限，价格只作示例，项目核价后才能出账。 */
public final class ProjectFeeDefaults {
    private ProjectFeeDefaults() {}

    /** 初始模板名是既有项目的固定 ID 种子，与用户修改后的名称、价格和核价状态无关。 */
    public static boolean isBuiltinStandard(StandardEntity row) {
        if (row.getProjectId() == null || row.getId() == null) return false;
        return PRICES.stream().anyMatch(price -> price.matches(row));
    }

    private static final String HOURLY_MATERIAL = "10.00";

    public static boolean builtinRepair(StandardEntity row) {
        return row.getProjectId() != null && row.getId() != null && PRICES.stream()
                .anyMatch(price -> "REPAIR_SERVICE".equals(price.subject()) && price.matches(row));
    }

    /** 旧项目保留已核定的金额及核价状态，仅在读取当前标准时转换，历史账单快照不变。 */
    public static void resolveRepair(StandardEntity row) {
        if (row.getMaterialPrice() != null || row.getBillingMethod() == null || !RepairBillingMode.CODES.contains(row.getBillingMethod())
                || !builtinRepair(row)) return;
        var mode = RepairBillingMode.valueOf(row.getBillingMethod());
        boolean hourly = mode == RepairBillingMode.REPAIR_HOURLY;
        row.setMaterialPrice(hourly ? new java.math.BigDecimal(HOURLY_MATERIAL) : row.getPrice());
        if (!hourly) row.setPrice(java.math.BigDecimal.ZERO);
        var formula = mode.configuredFormula();
        row.setFormulaExpression(formula.formulaExpression());
        row.setFormulaDisplay(formula.formulaDisplay());
        row.setVariablesSnapshotJson(StandardSnapshots.variables(formula.variablesSnapshot()));
    }

    record Item(String directory, String key, String name, String type) {}
    record Price(String subject, String method, String name, String price, String unit, String expression) {
        String idFor(String project) {
            return id(project, "standard", name);
        }

        boolean matches(StandardEntity row) {
            var key = idFor(row.getProjectId());
            return key.equals(row.getId()) || key.equals(row.getBuiltinTemplateId());
        }
    }

    static final List<String> DIRECTORIES = List.of("物业费", "有偿报事", "生活缴费", "车位费", "公摊费", "押金");
    static final List<Item> ITEMS = List.of(
            new Item("物业费", "PROPERTY_RESIDENTIAL", "住宅物业费", "1"),
            new Item("有偿报事", "REPAIR_SERVICE", "有偿维修费", "3"),
            new Item("生活缴费", "WATER", "水费", "2"),
            new Item("生活缴费", "ELECTRICITY", "电费", "2"),
            new Item("生活缴费", "GAS", "燃气费", "2"),
            new Item("车位费", "PARKING_FEE", "车位费", "4"),
            new Item("公摊费", "SHARED_FEE", "公摊费", "5"),
            new Item("押金", "DECORATION_DEPOSIT", "装修押金", "6"));
    static final List<Price> PRICES = List.of(
            new Price("PROPERTY_RESIDENTIAL", "AREA", "住宅物业费", "2.50", null,
                    "${STANDARD_PRICE}*${BILLING_AREA}*${PERIOD_MONTHS}"),
            new Price("REPAIR_SERVICE", "REPAIR_QUANTITY", "水龙头更换", "50", "个", null),
            new Price("REPAIR_SERVICE", "REPAIR_ONCE", "下水道疏通", "80", "次", null),
            new Price("REPAIR_SERVICE", "REPAIR_QUANTITY", "门锁更换", "120", "把", null),
            new Price("REPAIR_SERVICE", "REPAIR_QUANTITY", "开关/灯具更换", "40", "个", null),
            new Price("REPAIR_SERVICE", "REPAIR_QUANTITY", "空调清洗", "100", "台", null),
            new Price("REPAIR_SERVICE", "REPAIR_HOURLY", "其他上门维修", "50", "小时", null),
            new Price("WATER", "WATER", "居民用水", "3.50", null,
                    "TIERED(${STANDARD_PRICE}*${WATER_USAGE},15,4.50,25,6.00)"),
            new Price("ELECTRICITY", "ELECTRICITY", "居民用电", "0.60", null,
                    "TIERED(${STANDARD_PRICE}*${ELECTRICITY_USAGE},200,0.65,400,0.90)"),
            new Price("GAS", "GAS", "居民用气", "2.50", null, "${STANDARD_PRICE}*${GAS_USAGE}"),
            new Price("PARKING_FEE", "PARKING_MONTHLY", "月卡车辆", "300", null, null),
            new Price("PARKING_FEE", "PARKING_OWNED", "产权车辆", "80000", null, null),
            new Price("PARKING_FEE", "PARKING_TEMPORARY", "普通车辆", "3", null, null),
            new Price("SHARED_FEE", "SHARED_TOTAL", "按面积分摊", "0", null, null));

    private static final Map<String, String> NAMES = VariableDefinition.SYSTEM.stream()
            .collect(Collectors.toMap(VariableDefinition::variableCode, VariableDefinition::variableName));

    static String id(String project, String kind, String key) {
        return UUID.nameUUIDFromBytes(("finance:" + project + ":" + kind + ":" + key)
                .getBytes(StandardCharsets.UTF_8)).toString();
    }

    static <T extends FinanceEntity> T init(T row, String id) {
        row.setId(id);
        row.setDeleted(false);
        row.setVersion(0L);
        row.setCreateTime(System.currentTimeMillis());
        row.setModifyTime(row.getCreateTime());
        row.setModifierId("system");
        row.setModifierName("系统内置");
        return row;
    }

    static StandardEntity standard(ChargeFormulaParser parser, Price price, SubjectEntity subject,
                                   ProjectSubjectEntity link) {
        var input = new StandardInput();
        input.setSubjectId(subject.getId());
        input.setStandardName(price.name());
        input.setBillingMethod(price.method());
        input.setBillingUnit(price.unit());
        input.setPrice(price.price());
        if ("REPAIR_SERVICE".equals(price.subject())) {
            boolean hourly = "REPAIR_HOURLY".equals(price.method());
            input.setMaterialPrice(hourly ? HOURLY_MATERIAL : price.price());
            if (!hourly) input.setPrice(null);
        }
        input.setChargeRoundType(2);
        input.setMantissa(0);
        input.setSettlementMethod("MONTHLY");
        input.setIsDelay(0);
        if (price.expression() != null) {
            input.setFormulaExpression(price.expression());
            input.setFormulaDisplay(StandardRules.displayFormula(price.expression(), NAMES));
        }
        var row = init(StandardRules.validate(input), price.idFor(link.getProjectId()));
        StandardRules.applyFormula(parser, row, input, VariableDefinition.SYSTEM);
        row.setProjectId(link.getProjectId());
        row.setCategoryId(link.getCategoryId());
        row.setSubjectName(subject.getName());
        row.setStandardCode("BZ" + row.getId().replace("-", "").substring(0, 16).toUpperCase(Locale.ROOT));
        row.setCodeKey(row.getStandardCode().toLowerCase(Locale.ROOT));
        row.setFormulaVersion(0L);
        row.setPendingConfirmation(true);
        return row;
    }
}
