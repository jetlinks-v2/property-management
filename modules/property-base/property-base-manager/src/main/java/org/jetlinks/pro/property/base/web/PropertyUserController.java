package org.jetlinks.pro.property.base.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.base.entity.PropertyUserEntity;
import org.jetlinks.pro.property.base.service.PropertyUserService;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;


/** 受控镜像接口，不继承通用 CRUD，避免伪造请求改 SaaS 资料或物理删除。 */
@RestController
@RequestMapping("/property/user")
@Resource(id = "property-user", name = "物业客户账号查询")
@Authorize
@Tag(name = "物业客户账号查询")
@RequiredArgsConstructor
public class PropertyUserController {
    private final PropertyUserService users;

    @PostMapping("/_query")
    @ResourceAction(id = "query", name = "查询")
    @Operation(summary = "分页查询当前用户资产范围内的物业用户")
    public Mono<PagerResult<PropertyUserEntity>> query(@RequestBody QueryParamEntity query) {
        return users.query(query);
    }

}
