package org.jetlinks.pro.property.finance.sharedcharge;

import java.util.Arrays;
import java.util.List;
import org.jetlinks.pro.property.finance.standard.StandardRules.FormulaResult;
import org.jetlinks.pro.property.finance.standard.VariableDefinition;

public enum SharedChargeMode {
    SHARED_TOTAL("总金额按面积分摊", "[分摊总金额] × [本户建筑面积] ÷ [参与房屋总建筑面积]"),
    SHARED_USAGE("用量计费后按面积分摊", "[公区用量] × [收费标准_单价] × [本户建筑面积] ÷ [参与房屋总建筑面积]"),
    SHARED_FIXED("按户定额", "[每户定额]");

    public static final List<String> CODES = Arrays.stream(values()).map(Enum::name).toList();
    public static final String AMOUNT_VARIABLE = "SHARED_AMOUNT";
    private final String label;
    private final String formula;

    SharedChargeMode(String label, String formula) {
        this.label = label;
        this.formula = formula;
    }

    public String label() {
        return label;
    }

    public FormulaResult formula() {
        // 按面积分摊会统一分配尾差，单户出账必须沿用该次分配结果。
        var variables = switch (this) {
            case SHARED_TOTAL -> VariableDefinition.presets("SHARED_TOTAL_AMOUNT", "SHARED_HOUSE_AREA",
                    "SHARED_TOTAL_AREA", AMOUNT_VARIABLE);
            case SHARED_USAGE -> VariableDefinition.presets("SHARED_USAGE", "STANDARD_PRICE", "SHARED_HOUSE_AREA",
                    "SHARED_TOTAL_AREA", AMOUNT_VARIABLE);
            case SHARED_FIXED -> VariableDefinition.presets("SHARED_FIXED_PRICE", AMOUNT_VARIABLE);
        };
        return new FormulaResult("${" + AMOUNT_VARIABLE + "}", "[费用_金额]=" + formula, variables);
    }
}
