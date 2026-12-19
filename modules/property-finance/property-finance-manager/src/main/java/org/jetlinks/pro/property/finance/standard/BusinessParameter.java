package org.jetlinks.pro.property.finance.standard;

import java.util.List;
import java.util.Set;
import org.jetlinks.pro.property.finance.entity.StandardEntity;

/** 有偿报事支持一次性自定义公式和维修预设。单价和房屋面积由服务端提供。 */
public record BusinessParameter(String code, String name, String type, boolean required,
                                int defaultValue, int minExclusive, int scale) {
    private static final Set<String> PROVIDED = Set.of("STANDARD_PRICE", "BILLING_AREA");

    public static boolean supports(StandardEntity standard, List<VariableDefinition> variables) {
        if (Boolean.TRUE.equals(standard.getPendingConfirmation())) return false;
        return "ONCE".equals(standard.getSettlementMethod())
                && ("CUSTOM".equals(standard.getBillingMethod()) || RepairBillingMode.CODES.contains(standard.getBillingMethod()))
                && (variables.stream().anyMatch(v -> "STANDARD_PRICE".equals(v.variableCode()))
                    || standard.getMaterialPrice() != null && RepairBillingMode.CODES.contains(standard.getBillingMethod())
                    && variables.stream().anyMatch(BusinessParameter::isMaterial))
                && variables.stream().allMatch(v -> PROVIDED.contains(v.variableCode())
                        || "BILLING_PERSON".equals(v.variableCode())
                        || v.getApplicability() == VariableDefinition.Applicability.REPAIR
                        || v.getApplicability() == VariableDefinition.Applicability.GENERAL);
    }

    public static List<BusinessParameter> inputs(StandardEntity standard, List<VariableDefinition> variables) {
        // 已保存的旧版维修标准按其历史快照继续接收 WORKLOAD。
        if (variables.stream().noneMatch(v -> "WORKLOAD".equals(v.variableCode()))) return inputs(variables);
        return switch (standard.getBillingMethod()) {
            case "REPAIR_QUANTITY" -> List.of(new BusinessParameter("WORKLOAD", "数量", "number", true, 1, 0, 0));
            case "REPAIR_HOURLY" -> List.of(new BusinessParameter("WORKLOAD", "工时", "number", true, 1, 0, 4));
            case "REPAIR_ONCE" -> List.of();
            default -> inputs(variables);
        };
    }

    public static List<BusinessParameter> inputs(List<VariableDefinition> variables) {
        return variables.stream().filter(v -> !PROVIDED.contains(v.variableCode()))
                .filter(v -> !isMaterial(v))
                .map(v -> new BusinessParameter(v.variableCode(), v.variableName(), "number", true, 1, 0,
                        Set.of("CONTRACT_COUNT", "BILLING_PERSON", "REPAIR_QUANTITY").contains(v.variableCode()) ? 0 : 4))
                .toList();
    }

    public static boolean isMaterial(VariableDefinition variable) {
        return variable.getApplicability() == VariableDefinition.Applicability.REPAIR
                && "REPAIR_MATERIAL_AMOUNT".equals(variable.variableCode());
    }
}
