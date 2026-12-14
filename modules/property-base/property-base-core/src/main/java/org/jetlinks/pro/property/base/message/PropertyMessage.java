package org.jetlinks.pro.property.base.message;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

/** 项目内投递请求。relationIds 是客户房屋关系 ID，业务方不得指定手机号或覆盖财务变量。 */
public record PropertyMessage(
        String projectId,
        String businessId,
        String templateId,
        List<String> channels,
        List<String> relationIds,
        Map<String, String> variables,
        Long sendAt)
        implements Serializable {

    /** 受理结果；最终渠道结果按批次查询。 */
    public record Receipt(String batchId, String status, int recipients) implements Serializable {}
}
