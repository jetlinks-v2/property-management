package org.jetlinks.pro.property.finance.standard;

import java.util.Arrays;
import java.util.List;

/** 维修预设按次、数量或工时计算人工，整单材料费单独相加。 */
public enum RepairBillingMode {
    REPAIR_ONCE("按次收费", "次"),
    REPAIR_QUANTITY("按数量收费", "个"),
    REPAIR_HOURLY("按工时收费", "小时");

    public static final List<String> CODES = Arrays.stream(values()).map(Enum::name).toList();
    public final String label;
    public final String unit;

    RepairBillingMode(String label, String unit) {
        this.label = label;
        this.unit = unit;
    }

    public StandardRules.FormulaResult formula() {
        var variables = switch (this) {
            case REPAIR_ONCE -> VariableDefinition.presets("STANDARD_PRICE", "REPAIR_MATERIAL_AMOUNT");
            case REPAIR_QUANTITY -> VariableDefinition.presets("STANDARD_PRICE", "REPAIR_QUANTITY", "REPAIR_MATERIAL_AMOUNT");
            case REPAIR_HOURLY -> VariableDefinition.presets("STANDARD_PRICE", "REPAIR_HOURS", "REPAIR_MATERIAL_AMOUNT");
        };
        String expression = "${STANDARD_PRICE}" + (this == REPAIR_ONCE ? "" : "*${" + variables.get(1).variableCode() + "}")
                + "+${REPAIR_MATERIAL_AMOUNT}";
        var names = variables.stream().collect(java.util.stream.Collectors.toMap(
                VariableDefinition::variableCode, VariableDefinition::variableName));
        return new StandardRules.FormulaResult(expression, StandardRules.displayFormula(expression, names), variables);
    }
}
