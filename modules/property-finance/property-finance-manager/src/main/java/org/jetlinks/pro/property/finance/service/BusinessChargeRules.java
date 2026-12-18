package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;

import com.alibaba.fastjson.JSON;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.jetlinks.pro.property.base.archive.*;
import org.jetlinks.pro.property.finance.business.BusinessReceivables.*;
import org.jetlinks.pro.property.finance.calculation.*;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.payment.PaymentRules;
import org.jetlinks.pro.property.finance.setting.SettingRules;
import org.jetlinks.pro.property.finance.standard.*;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class BusinessChargeRules {
    private final ChargeFormulaParser parser;
    private final ChargeFormulaEvaluator evaluator;

    static void id(String value) {
        if (value == null || value.isBlank() || !value.equals(value.strip()) || value.length() > 64)
            throw error("business_invalid", 400);
    }

    static void validate(Input input) {
        if (input == null) throw error("business_invalid", 400);
        id(input.spaceId());
        id(input.customerId());
        id(input.standardId());
        var material = input.materialAmount();
        if (material != null && (material.signum() < 0 || material.scale() > 2 || material.scale() < -17
                || material.precision() - material.scale() > 18)) throw error("business_invalid", 400);
        if (input.variables() != null) input.variables().forEach((code, value) -> {
            if (value == null || value.signum() <= 0 || value.scale() > 4 || value.scale() < -17
                    || value.precision() - value.scale() > 18) throw error("business_variables", 400);
        });
    }

    static String prefix(String tenant, String project, String type, String businessId) {
        if (!"REPAIR".equals(type)) throw error("business_invalid", 400);
        id(businessId);
        return "REPAIR:" + digest(tenant, project, type, businessId) + ":";
    }

    static String digest(Object... values) {
        return PaymentRules.digest(JSON.toJSONString(Arrays.asList(values)));
    }

    static String fingerprint(Submission request) {
        id(request.requestId());
        id(request.businessNo());
        if (request.remark() != null && request.remark().length() > 1000
                || request.previewToken() == null || !request.previewToken().matches("[a-f0-9]{64}"))
            throw error("business_invalid", 400);
        var vars = new TreeMap<String, BigDecimal>();
        if (request.variables() != null)
            request.variables().forEach((k, v) -> vars.put(k, v.stripTrailingZeros()));
        return digest(request.businessNo(), request.spaceId(), request.customerId(), request.standardId(),
                vars, material(request.input()), request.previewToken(), request.remark());
    }

    static BigDecimal material(Input input) {
        return Objects.requireNonNullElse(input.materialAmount(), BigDecimal.ZERO).setScale(2);
    }

    record Quote(StandardEntity standard, PropertyHouseInfo house, PropertyHouseCustomer customer,
                 Map<String, BigDecimal> values, Preview preview) {}

    Quote calculate(String tenant, String project, Input input, StandardEntity standard,
                    PropertyHouseContext context, LocalDate date) {
        var house = context.house();
        if (!project.equals(house.projectId()) || !input.spaceId().equals(house.spaceId()))
            throw error("business_invalid", 400);
        var matches = context.customers().stream().filter(c -> input.customerId().equals(c.customerId())).toList();
        if (matches.size() != 1) throw error("cashier_payer_invalid", 409);
        var customer = matches.get(0);
        ProjectFeeDefaults.resolveRepair(standard);
        var definitions = StandardSnapshots.variables(standard.getVariablesSnapshotJson());
        if (!BusinessParameter.supports(standard, definitions)
                || !"EFFECTIVE".equals(StandardRules.effectiveStatus(standard, date)))
            throw error("setting_standard_unavailable", 409);
        var supplied = input.variables() == null ? Map.<String, BigDecimal>of() : input.variables();
        var params = BusinessParameter.inputs(standard, definitions);
        if (supplied.size() != params.size()) throw error("business_variables", 400);
        var values = new TreeMap<String, BigDecimal>();
        for (var param : params) {
            var value = supplied.get(param.code());
            if (value == null || value.stripTrailingZeros().scale() > param.scale())
                throw error("business_variables", 400);
            values.put(param.code(), value.stripTrailingZeros());
        }
        boolean configured = standard.getMaterialPrice() != null;
        boolean materialOnly = configured && !"REPAIR_HOURLY".equals(standard.getBillingMethod());
        if (configured && input.materialAmount() != null) throw error("business_variables", 400);
        if (!materialOnly) values.put("STANDARD_PRICE", standard.getPrice());
        if (definitions.stream().anyMatch(v -> "BILLING_AREA".equals(v.variableCode()))) {
            if (house.billingArea() == null || house.billingArea().signum() <= 0)
                throw error("business_area", 409);
            values.put("BILLING_AREA", house.billingArea());
        }
        var material = configured ? standard.getMaterialPrice().setScale(2) : material(input);
        boolean includesMaterial = definitions.stream().anyMatch(BusinessParameter::isMaterial);
        if (includesMaterial) values.put("REPAIR_MATERIAL_AMOUNT", configured ? material : BigDecimal.ZERO);
        BigDecimal calculated;
        try {
            var expression = parser.parse(standard.getFormulaExpression(), SettingRules.names(standard));
            calculated = evaluator.evaluate(expression, values, standard.getChargeRoundType(),
                    SettingRules.rounding(standard)).setScale(2);
        } catch (ArithmeticException | IllegalArgumentException failure) {
            throw error("business_variables", 400);
        }
        if (includesMaterial && !configured) values.put("REPAIR_MATERIAL_AMOUNT", material);
        var total = SettingRules.money(configured ? calculated : calculated.add(material));
        if (materialOnly) material = total;
        var service = total.subtract(material);
        if (service.signum() < 0 || total.signum() <= 0) throw error("business_invalid", 400);
        String token = digest(tenant, project, date.toString(), house.spaceId(), house.version(),
                customer.customerId(), customer.relationshipId(), customer.relationshipVersion(),
                customer.customerVersion(), standard.getId(), standard.getVersion(), standard.getFormulaExpression(),
                standard.getCompanyId(), standard.getSubjectId(), values, service, material, total);
        return new Quote(standard, house, customer, values, new Preview(standard.getStandardName(),
                standard.getSubjectName(), materialOnly ? null : standard.getPrice().toPlainString(), service.toPlainString(),
                material.toPlainString(), total.toPlainString(), token));
    }
}
