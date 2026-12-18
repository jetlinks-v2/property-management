package org.jetlinks.pro.property.finance.standard;

import com.alibaba.fastjson.JSON;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

import lombok.Getter;
import lombok.Setter;

import org.jetlinks.pro.property.finance.calculation.ChargeFormulaParser;
import org.jetlinks.pro.property.finance.entity.StandardEntity;
import org.jetlinks.pro.property.finance.service.ProjectFeeDefaults;
import org.springframework.beans.BeanUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 平铺规则与已冻结快照；有效状态明确以调用方业务日期计算。 */
@Getter
@Setter
public class StandardView extends StandardEntity {
    // 阶梯公式支持单价乘用量和旧版用量、单价两种参数顺序。
    private static final Pattern TIER_EXPRESSION = Pattern.compile(
            "TIERED\\((?:\\$\\{STANDARD_PRICE}\\*\\$\\{([A-Z0-9_]+)}|"
                    + "\\$\\{([A-Z0-9_]+)},\\$\\{STANDARD_PRICE})(?:,[0-9.]+)*\\)");
    private static final ChargeFormulaParser FORMULAS = new ChargeFormulaParser();

    private static final Set<String> METER_METHODS = Set.of("WATER", "ELECTRICITY", "GAS");

    private String effectiveStatus;
    private boolean builtin;
    private boolean builtinRepair;
    private boolean tieredPricing;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private List<TierPrice> meterTiers;
    private List<VariableDefinition> variablesSnapshot;
    private boolean businessChargeSupported;
    private List<BusinessParameter> inputParams = List.of();
    @Override @com.fasterxml.jackson.annotation.JsonIgnore
    public String getTaxItemId() { return super.getTaxItemId(); }

    public static StandardView of(StandardEntity entity, LocalDate date) {
        var view = new StandardView();
        BeanUtils.copyProperties(entity, view);
        view.setBuiltin(ProjectFeeDefaults.isBuiltinStandard(entity));
        view.setBuiltinRepair(ProjectFeeDefaults.builtinRepair(entity));
        ProjectFeeDefaults.resolveRepair(view);
        if (view.getMaterialPrice() != null && !"REPAIR_HOURLY".equals(view.getBillingMethod())) view.setPrice(null);
        view.setEffectiveStatus(StandardRules.effectiveStatus(entity, date));
        view.setVariablesSnapshot(StandardSnapshots.variables(view.getVariablesSnapshotJson()));
        view.setBusinessChargeSupported(BusinessParameter.supports(view, view.getVariablesSnapshot()));
        if (view.isBusinessChargeSupported())
            view.setInputParams(BusinessParameter.inputs(view, view.getVariablesSnapshot()));

        return view;
    }

    @Override
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getFormulaExpression() {
        return super.getFormulaExpression();
    }

    @Override
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonSerialize(using = ToStringSerializer.class)
    public BigDecimal getPrice() {
        return super.getPrice();
    }

    public static StandardView forDisplay(StandardEntity entity, LocalDate date, boolean includeTiers) {
        var view = of(entity, date);
        view.preparePricingDisplay(includeTiers);
        return view;
    }

    /** 展示公式仅保留阶梯基础，完整档位由详情单独返回。 */
    public void preparePricingDisplay(boolean includeTiers) {
        if (!METER_METHODS.contains(Objects.toString(getBillingMethod(), ""))) return;
        var price = getPrice();
        if (price == null) return;
        var expression = Objects.toString(getFormulaExpression(), "").replaceAll("\\s+", "");
        var match = TIER_EXPRESSION.matcher(expression);
        if (!match.find()) {
            if (includeTiers) setMeterTiers(List.of(new TierPrice(null, price.toPlainString())));
            return;
        }

        String usage = match.group(1) == null ? match.group(2) : match.group(1);
        var names = new LinkedHashMap<String, String>();
        getVariablesSnapshot().forEach(variable -> names.put(variable.variableCode(), variable.variableName()));
        setTieredPricing(true);
        if (includeTiers) {
            setMeterTiers(FORMULAS.parse(expression, names)
                    .tierCharges(Map.of("STANDARD_PRICE", price, usage, BigDecimal.ZERO))
                    .stream()
                    .map(band -> new TierPrice(
                            band.to() == null ? null : band.to().toPlainString(), band.price().toPlainString()))
                    .toList());
        }
        String displayBase = "TIERED(${STANDARD_PRICE}*${" + usage + "})";
        setFormulaDisplay(StandardRules.displayFormula(
                match.replaceFirst(Matcher.quoteReplacement(displayBase)), names));
        setFormulaExpression(null);
        setPrice(null);
    }

    public record TierPrice(String upper, String price) {}

}
