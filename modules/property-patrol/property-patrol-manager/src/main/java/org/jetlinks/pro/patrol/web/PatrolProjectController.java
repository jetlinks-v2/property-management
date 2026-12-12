package org.jetlinks.pro.patrol.web;

import org.hswebframework.web.authorization.annotation.Authorize;
import org.jetlinks.pro.patrol.integration.PatrolProjectContext;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import java.util.List;

/** 已授权的空间根项目选项。 */
@RestController
@Authorize
@RequestMapping("/park/patrol/projects")
public class PatrolProjectController {
    @GetMapping("/_tree")
    public Mono<List<PropertyProjectInfo>> tree() {
        return PatrolProjectContext.current().map(PatrolProjectContext::options);
    }
}
