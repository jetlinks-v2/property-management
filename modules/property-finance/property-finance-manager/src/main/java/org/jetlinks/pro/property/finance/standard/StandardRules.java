package org.jetlinks.pro.property.finance.standard;

import org.jetlinks.pro.property.finance.parking.ParkingBillingMode;
import static org.jetlinks.pro.property.finance.service.FinanceScope.error;

import org.jetlinks.pro.property.finance.calculation.ChargeFormulaParser;
import org.jetlinks.pro.property.finance.entity.StandardEntity;
import org.jetlinks.pro.property.finance.sharedcharge.SharedChargeMode;
import org.springframework.beans.BeanUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;

/** 统一保存及预校验规则；正式金额继续由迁移的安全解析器与计算核心计算。 */
public final class StandardRules {
    private static final Pattern TOKEN = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*)}");
    public static final List<String> BILLING_METHODS =
            java.util.stream.Stream.concat(
                    java.util.stream.Stream.of("AREA", "PERSON", "COUNT", "WORKLOAD", "WATER", "ELECTRICITY", "GAS", "CUSTOM"),
                    java.util.stream.Stream.concat(SharedChargeMode.CODES.stream(), java.util.stream.Stream.concat(ParkingBillingMode.CODES.stream(), RepairBillingMode.CODES.stream()))).toList();

    private StandardRules() {}

    public static String text(String value, int max, boolean required) {
        String result = value == null ? null : value.trim();
        if (result != null && result.isEmpty()) result = null;
        if ((required && result == null) || (result != null && result.length() > max))
            throw error("standard_invalid", 400);
        return result;
    }

    public static StandardEntity validate(StandardInput input) {
        if (input == null) throw error("standard_invalid", 400);
        var next = new StandardEntity();
        BeanUtils.copyProperties(input, next, "price", "materialPrice", "rateAmount", "version", "standardCode");
        next.setStandardName(text(input.getStandardName(), 30, true));
        next.setNameKey(next.getStandardName().toLowerCase(Locale.ROOT));
        next.setSubjectId(text(input.getSubjectId(), 64, true));
        next.setBillingMethod(choice(input.getBillingMethod(), BILLING_METHODS));
        boolean parking = ParkingBillingMode.CODES.contains(next.getBillingMethod());
        boolean repair = RepairBillingMode.CODES.contains(next.getBillingMethod());
        next.setBillingUnit(null);
        if (repair) {
            var mode = RepairBillingMode.valueOf(next.getBillingMethod());
            next.setBillingUnit(mode == RepairBillingMode.REPAIR_QUANTITY
                    ? text(input.getBillingUnit(), 16, true) : mode.unit);
        }
        next.setSettlementMethod(repair ? "ONCE" : parking
                ? (ParkingBillingMode.valueOf(next.getBillingMethod()).monthly() ? "MONTHLY" : "ONCE")
                : choice(input.getSettlementMethod(), "CUSTOM".equals(next.getBillingMethod())
                        ? List.of("MONTHLY", "QUARTERLY", "ONCE")
                        : List.of("MONTHLY", "QUARTERLY")));
        if (!parking && !repair && "ONCE".equals(next.getSettlementMethod())
                && Objects.toString(input.getFormulaExpression(), "").replaceAll("\\s+", "").contains("${PERIOD_MONTHS}"))
            throw error("standard_once_months_invalid", 400);
        boolean materialOnly = repair && !"REPAIR_HOURLY".equals(next.getBillingMethod()) && input.getMaterialPrice() != null;
        if (repair && input.getMaterialPrice() != null)
            next.setMaterialPrice(decimal(input.getMaterialPrice(), materialOnly));
        next.setPrice(materialOnly || "SHARED_TOTAL".equals(next.getBillingMethod()) ? BigDecimal.ZERO
                : decimal(input.getPrice(), repair || parking || SharedChargeMode.CODES.contains(next.getBillingMethod())));
        if (parking && next.getPrice().compareTo(new BigDecimal("99999999")) > 0)
            throw error("standard_invalid_amount", 400);
        if (!repair && Objects.toString(input.getFormulaExpression(), "").contains("TIERED(")
                && !List.of("WATER", "ELECTRICITY", "GAS").contains(next.getBillingMethod()))
            throw error("standard_meter_formula_invalid", 400);
        if (List.of("WATER", "ELECTRICITY", "GAS").contains(next.getBillingMethod())) {
            String usage = org.jetlinks.pro.property.finance.meter.MeterBillingModels.usageCode(next.getBillingMethod().toLowerCase(Locale.ROOT));
            String formula = Objects.toString(input.getFormulaExpression(), "");
            if (!"MONTHLY".equals(next.getSettlementMethod()) || !formula.contains("${" + usage + "}")
                    || formula.contains("${PERIOD_MONTHS}") || List.of("WATER_USAGE", "ELECTRICITY_USAGE", "GAS_USAGE").stream()
                        .anyMatch(code -> !code.equals(usage) && formula.contains("${" + code + "}")))
                throw error("standard_meter_formula_invalid", 400);
        }
        number(input.getChargeRoundType(), 2);
        number(input.getMantissa(), 2);
        if (repair || parking || SharedChargeMode.CODES.contains(next.getBillingMethod())) {
            next.setChargeRoundType(2);
            next.setMantissa(0);
        }
        number(input.getIsDelay(), 1);
        if (input.getIsDelay() == 1) {
            number(input.getDelayCalcForm(), 1);
            number(input.getDelayRoundType(), 1);
            next.setDelayBaseType(
                    choice(
                            input.getDelayBaseType(),
                            List.of("CURRENT_RECEIVABLE", "ACCUMULATED_OVERDUE")));
            next.setRateAmount(decimal(input.getRateAmount(), true));
            if (input.getDelayCalcForm() == 1
                    && next.getRateAmount().compareTo(new BigDecimal("100")) > 0)
                throw error("standard_invalid", 400);
        } else {
            next.setDelayCalcForm(null);
            next.setDelayRoundType(null);
            next.setDelayBaseType(null);
            next.setRateAmount(null);
        }
        next.setExecuteDate(date(input.getExecuteDate()));
        next.setCancelDate(date(input.getCancelDate()));
        if (next.getExecuteDate() != null
                && next.getCancelDate() != null
                && next.getExecuteDate().compareTo(next.getCancelDate()) > 0)
            throw error("standard_invalid_dates", 400);
        next.setRemark(text(input.getRemark(), 300, false));
        return next;
    }

    private static BigDecimal decimal(String value, boolean positive) {
        if (value == null || !value.matches("[0-9]{1,18}(\\.[0-9]{1,2})?"))
            throw error("standard_invalid_amount", 400);
        var amount = new BigDecimal(value);
        if (positive && amount.signum() <= 0) throw error("standard_invalid_amount", 400);
        return amount;
    }

    private static void number(Integer value, int max) {
        if (value == null || value < 0 || value > max) throw error("standard_invalid", 400);
    }

    private static String choice(String value, List<String> choices) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!choices.contains(normalized)) throw error("standard_invalid", 400);
        return normalized;
    }

    private static String date(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
                throw new DateTimeParseException("date", value, 0);
            return LocalDate.parse(value).toString();
        } catch (DateTimeParseException failure) {
            throw error("standard_invalid_dates", 400);
        }
    }

    /** 展示内容完全由已验证执行表达式推导，拒绝同名歧义或伪造的展示金额。 */
    public static List<VariableDefinition> applyFormula(ChargeFormulaParser parser, StandardEntity next, StandardInput input,
                                    List<VariableDefinition> definitions) {
        String method = next.getBillingMethod();
        FormulaResult result;
        if (RepairBillingMode.CODES.contains(method)) {
            var mode = RepairBillingMode.valueOf(method);
            result = next.getMaterialPrice() == null ? mode.formula() : mode.configuredFormula();
        }
        else if (ParkingBillingMode.CODES.contains(method)) result = ParkingBillingMode.valueOf(method).formula();
        else if (SharedChargeMode.CODES.contains(method)) result = SharedChargeMode.valueOf(method).formula();
        else result = formula(parser, input.getFormulaExpression(), input.getFormulaDisplay(), definitions);
        next.setFormulaExpression(result.formulaExpression());
        next.setFormulaDisplay(result.formulaDisplay());
        next.setVariablesSnapshotJson(StandardSnapshots.variables(result.variablesSnapshot()));
        return result.variablesSnapshot();
    }

    public static FormulaResult formula(
            ChargeFormulaParser parser,
            String expression,
            String display,
            List<VariableDefinition> definitions) {
        String executable = compact(text(expression, 4000, true));
        String visible = compact(text(display, 4000, true));
        var names = new LinkedHashMap<String, String>();
        definitions.stream()
                .filter(VariableDefinition::enabled)
                .forEach(variable -> names.put(variable.variableCode(), variable.variableName()));
        try {
            var parsed = parser.parse(executable, names);
            if (!parsed.containsVariable("STANDARD_PRICE"))
                throw error("standard_price_required", 400);
            for (String usage : List.of("WATER_USAGE", "ELECTRICITY_USAGE", "GAS_USAGE")) {
                if (parsed.containsVariable(usage) && !parsed.preservesMeterBase(usage))
                    throw error("standard_meter_formula_invalid", 400);
            }
            String derivedDisplay = displayFormula(executable, names);
            if (!compact(derivedDisplay).equals(visible))
                throw error("standard_formula_mismatch", 400);
            var used =
                    definitions.stream()
                            .filter(variable -> parsed.containsVariable(variable.variableCode()))
                            .toList();
            if (used.stream().anyMatch(BusinessParameter::isMaterial)
                    && !parsed.isSingleAddend("REPAIR_MATERIAL_AMOUNT"))
                throw error("standard_repair_material", 400);
            return new FormulaResult(executable, derivedDisplay, used);
        } catch (IllegalArgumentException failure) {
            throw error("standard_formula_invalid", 400);
        }
    }

    public static String displayFormula(String expression, Map<String, String> names) {
        var matcher = TOKEN.matcher(expression);
        var derived = new StringBuffer("[费用_金额]=");
        while (matcher.find())
            matcher.appendReplacement(
                    derived,
                    java.util.regex.Matcher.quoteReplacement(
                            "[" + names.get(matcher.group(1)) + "]"));
        matcher.appendTail(derived);
        return derived.toString().replace("TIERED(", "阶梯累加(");
    }

    private static String compact(String value) {
        return value.replaceAll("\\s+", "");
    }

    public static String effectiveStatus(StandardEntity entity, LocalDate date) {
        if (Boolean.TRUE.equals(entity.getPendingConfirmation())) return "PENDING_CONFIRMATION";
        if (entity.getExecuteDate() != null
                && date.isBefore(LocalDate.parse(entity.getExecuteDate()))) return "NOT_STARTED";
        if (entity.getCancelDate() != null && date.isAfter(LocalDate.parse(entity.getCancelDate())))
            return "EXPIRED";
        return "EFFECTIVE";
    }

    public record FormulaResult(
            String formulaExpression,
            String formulaDisplay,
            List<VariableDefinition> variablesSnapshot) {}
}
