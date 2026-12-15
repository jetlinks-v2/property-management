package org.jetlinks.pro.property.finance.parking;

import java.util.Arrays;
import java.util.List;
import org.jetlinks.pro.property.finance.standard.StandardRules.FormulaResult;
import org.jetlinks.pro.property.finance.standard.VariableDefinition;

/** 月卡按月、产权买断、临停按小时计价，白名单不使用标准。 */
public enum ParkingBillingMode {
    PARKING_MONTHLY("月卡车辆"),
    PARKING_OWNED("产权车辆"),
    PARKING_TEMPORARY("普通车辆");

    public static final List<String> CODES = Arrays.stream(values()).map(Enum::name).toList();
    private final String label;

    ParkingBillingMode(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean monthly() {
        return this == PARKING_MONTHLY;
    }

    public FormulaResult formula() {
        return switch (this) {
            case PARKING_MONTHLY -> new FormulaResult("${STANDARD_PRICE}*${PARKING_MONTHS}",
                    "[费用_金额]=[收费标准_单价]*[办理月数]", VariableDefinition.presets("STANDARD_PRICE", "PARKING_MONTHS"));
            case PARKING_OWNED -> new FormulaResult("${STANDARD_PRICE}", "[费用_金额]=[收费标准_单价]",
                    VariableDefinition.presets("STANDARD_PRICE"));
            case PARKING_TEMPORARY -> new FormulaResult("${STANDARD_PRICE}*${PARKING_MINUTES}/60",
                    "[费用_金额]=[收费标准_单价]*[停车时长（分钟）]/60",
                    VariableDefinition.presets("STANDARD_PRICE", "PARKING_MINUTES"));
        };
    }
}
