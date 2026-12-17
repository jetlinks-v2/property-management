package org.jetlinks.pro.smartpark.repair.web;

import lombok.Getter;
import lombok.Setter;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.pro.smartpark.repair.service.RepairReviewQueryService.Filter;

import java.util.List;

@Getter
@Setter
public class RepairReviewRequest extends QueryParamEntity {
    private Long reviewFrom;
    private Long reviewTo;
    private List<String> reviewIds;

    public Filter reviewFilter(Integer status, String kind) {
        return new Filter(status, kind, reviewFrom, reviewTo, reviewIds);
    }
}
