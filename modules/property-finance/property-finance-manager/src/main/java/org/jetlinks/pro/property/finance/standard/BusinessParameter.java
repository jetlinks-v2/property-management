package org.jetlinks.pro.property.finance.standard;

import java.util.List;
import java.util.Set;
import org.jetlinks.pro.property.finance.entity.StandardEntity;

/** 有偿报事只接受一次性自定义公式。单价和房屋面积由服务端提供。 */
public record BusinessParameter(String code, String name, String type, boolean required,
                                int defaultValue, int minExclusive, int scale) {
    private static final Set<String> PROVIDED = Set.of("STANDARD_PRICE", "BILLING_AREA");

    public static boolean supports(StandardEntity standard, List<VariableDefinition> variables) {
        return "ONCE".equals(standard.getSettlementMethod())
                && "CUSTOM".equals(standard.getBillingMethod())
                && variables.stream().anyMatch(v -> "STANDARD_PRICE".equals(v.variableCode()))
                && variables.stream().allMatch(v -> PROVIDED.contains(v.variableCode())
                        || "BILLING_PERSON".equals(v.variableCode())
                        || v.getApplicability() == VariableDefinition.Applicability.GENERAL);
    }

    public static List<BusinessParameter> inputs(List<VariableDefinition> variables) {
        return variables.stream().filter(v -> !PROVIDED.contains(v.variableCode()))
                .map(v -> new BusinessParameter(v.variableCode(), v.variableName(), "number", true, 1, 0,
                        Set.of("CONTRACT_COUNT", "BILLING_PERSON").contains(v.variableCode()) ? 0 : 4))
                .toList();
    }
}
