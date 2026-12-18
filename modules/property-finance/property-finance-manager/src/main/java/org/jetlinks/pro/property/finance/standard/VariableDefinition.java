package org.jetlinks.pro.property.finance.standard;

import org.jetlinks.pro.property.finance.entity.FormulaVariableEntity;

import java.util.Arrays;
import java.util.List;

/** 系统预置变量由标准、业务出账和变量列表共用，不写入项目变量表。 */
public record VariableDefinition(
        String id,
        String projectId,
        String variableCode,
        String variableName,
        String scopeType,
        String valueType,
        String description,
        boolean enabled,
        int sort,
        long version) {
    public static final List<VariableDefinition> SYSTEM =
            List.of(
                    system("STANDARD_PRICE", "收费标准_单价", "收费标准配置的单价", 10),
                    system("BILLING_AREA", "计费面积", "后续计费环节提供", 20),
                    system("BILLING_PERSON", "计费人数", "后续计费环节提供", 30),
                    system("PERIOD_MONTHS", "起止时间（月）", "由计费起止日期计算", 40),
                    system("CONTRACT_COUNT", "合同约定次数", "后续计费环节提供", 50),
                    system("WORKLOAD", "工程量数值", "后续计费环节提供", 60),
                    system("WATER_USAGE", "用水量", "账期实际用水量（m³），由计量数据提供", 70),
                    system("ELECTRICITY_USAGE", "用电量", "账期实际用电量（kW·h），由计量数据提供", 80),
                    system("GAS_USAGE", "用气量", "账期实际用气量（m³），由计量数据提供", 90),
                    system("PARKING_MONTHS", "办理月数", "月卡办理时购买的整月数", 100),
                    system("PARKING_MINUTES", "停车时长（分钟）", "入场至出场的实际分钟数", 110),
                    system("SHARED_TOTAL_AMOUNT", "分摊总金额", "按建筑面积分配的总金额（元）", 120),
                    system("SHARED_USAGE", "公区用量", "公摊办理时填写的公共区域用量", 130),
                    system("SHARED_HOUSE_AREA", "本户建筑面积", "参与分摊的本户建筑面积（㎡）", 140),
                    system("SHARED_TOTAL_AREA", "参与房屋总建筑面积", "本次参与分摊的房屋建筑面积合计（㎡）", 150),
                    system("SHARED_FIXED_PRICE", "每户定额", "按户定额标准的单户金额（元）", 160),
                    system("SHARED_AMOUNT", "本户分摊金额", "分配尾差后本户的实际应收金额（元）", 170),
                    system("REPAIR_QUANTITY", "数量", "报事维修的实际数量，按收费标准的计费单位填写正整数", 180),
                    system("REPAIR_HOURS", "工时", "报事维修的实际小时数，正数，最多四位小数", 190),
                    system("REPAIR_MATERIAL_AMOUNT", "材料费", "内置标准由收费端配置，按数量逐件计费，按次或工时每单计一次。自定义公式仅作单笔加项", 200));

    public enum Applicability { GENERAL, HOUSE, ENERGY, PARKING, SHARED, REPAIR }

    public Applicability getApplicability() {
        if (!"SYSTEM".equals(scopeType)) return Applicability.GENERAL;
        return switch (variableCode) {
            case "BILLING_AREA", "BILLING_PERSON", "PERIOD_MONTHS" -> Applicability.HOUSE;
            case "WATER_USAGE", "ELECTRICITY_USAGE", "GAS_USAGE" -> Applicability.ENERGY;
            case "PARKING_MONTHS", "PARKING_MINUTES" -> Applicability.PARKING;
            case "SHARED_TOTAL_AMOUNT", "SHARED_USAGE", "SHARED_HOUSE_AREA", "SHARED_TOTAL_AREA",
                    "SHARED_FIXED_PRICE", "SHARED_AMOUNT" -> Applicability.SHARED;
            case "REPAIR_QUANTITY", "REPAIR_HOURS", "REPAIR_MATERIAL_AMOUNT" -> Applicability.REPAIR;
            default -> Applicability.GENERAL;
        };
    }

    public static List<VariableDefinition> presets(String... codes) {
        return Arrays.stream(codes).map(code -> SYSTEM.stream()
                .filter(variable -> variable.variableCode().equals(code)).findFirst().orElseThrow()).toList();
    }

    private static VariableDefinition system(String code, String name, String desc, int sort) {
        return new VariableDefinition(
                "SYSTEM:" + code, null, code, name, "SYSTEM", "DECIMAL", desc, true, sort, 0);
    }

    public static VariableDefinition of(FormulaVariableEntity entity) {
        return new VariableDefinition(
                entity.getId(),
                entity.getProjectId(),
                entity.getVariableCode(),
                entity.getVariableName(),
                "PROJECT",
                "DECIMAL",
                entity.getDescription(),
                Boolean.TRUE.equals(entity.getEnabled()),
                entity.getSort(),
                entity.getVersion());
    }
}
