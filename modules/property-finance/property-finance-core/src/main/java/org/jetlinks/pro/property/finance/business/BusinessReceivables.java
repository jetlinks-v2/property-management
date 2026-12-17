package org.jetlinks.pro.property.finance.business;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** 业务应收的金额以十进制字符串返回，工单维度允许多次独立收费。 */
public final class BusinessReceivables {
    private BusinessReceivables() {}

    public record Input(String spaceId, String customerId, String standardId,
                        Map<String, BigDecimal> variables, BigDecimal materialAmount) {}

    public record Submission(String businessType, String businessId, String businessNo, String requestId,
                             String spaceId, String customerId, String standardId,
                             Map<String, BigDecimal> variables, BigDecimal materialAmount,
                             String previewToken, String remark) {
        public Input input() {
            return new Input(spaceId, customerId, standardId, variables, materialAmount);
        }
    }

    public record Preview(String standardName, String subjectName, String price, String serviceAmount,
                          String materialAmount, String totalAmount, String previewToken) {}

    public record Bill(String receivableId, String receivableNo, String businessId, String businessNo,
                       String requestId, String standardName, String amount, String paidAmount,
                       String arrears, String payStatus, String paidDate, String reviewState) {}

    public record Status(String businessId, String totalAmount, String paidAmount, String arrears,
                         String payStatus, List<Bill> bills) {}
}
