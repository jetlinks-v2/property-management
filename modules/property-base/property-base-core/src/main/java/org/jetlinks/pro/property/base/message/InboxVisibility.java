package org.jetlinks.pro.property.base.message;

import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import reactor.core.publisher.Mono;

/** 对需复核资产权限的来源，列表、未读和已读必须使用同一组条件。 */
public interface InboxVisibility {
    String module();
    Mono<QueryParamEntity> restrict(QueryParamEntity query);
}
