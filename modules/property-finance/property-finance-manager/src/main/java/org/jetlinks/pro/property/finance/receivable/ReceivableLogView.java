package org.jetlinks.pro.property.finance.receivable;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import lombok.Getter;
import lombok.Setter;

import org.jetlinks.pro.property.finance.entity.ReceivableLogEntity;
import org.springframework.beans.BeanUtils;

import java.util.Map;

/** 操作记录按结构化前后值展示，不把序列化存储字符串交给页面。 */
@Getter
@Setter
public class ReceivableLogView extends ReceivableLogEntity {
    private Map<String, Object> before;
    private Map<String, Object> after;
    private Map<String, Object> detail;

    public static ReceivableLogView of(ReceivableLogEntity row) {
        var view = new ReceivableLogView();
        BeanUtils.copyProperties(row, view);
        view.setBefore(removeInternalAmounts(JSON.parseObject(row.getBeforeJson())));
        view.setAfter(removeInternalAmounts(JSON.parseObject(row.getAfterJson())));
        var detail = JSON.parseObject(row.getDetailJson());
        var preview = detail == null ? null : detail.getJSONObject("preview");
        if (preview != null)
            for (var key : java.util.List.of("referenceBefore", "referenceAfter", "effectiveBefore", "effectiveAfter"))
                removeInternalAmounts(preview.getJSONObject(key));
        view.setDetail(detail == null ? Map.of() : detail);
        return view;
    }

    public static JSONObject removeInternalAmounts(JSONObject amounts) {
        if (amounts != null) {
            amounts.remove("contractReceivableAmount");
            amounts.remove("periodPrincipalAmount");
        }
        return amounts;
    }
}
