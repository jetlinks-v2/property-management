package org.jetlinks.pro.property.base.service;

import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.sdk.server.auth.OrganizationInfo;
import org.jetlinks.sdk.server.auth.cmd.QueryOrganizationTreeCommand;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;

/** 复用当前调用者的认证、租户和资产上下文读取平台组织。 */
@Component
public class SaasOrganizationSource {
    public Mono<List<OrganizationInfo>> fetchAll() {
        return Mono.defer(
                        () -> {
                            var command = new QueryOrganizationTreeCommand();
                            command.withQueryParam(new QueryParamEntity().noPaging());
                            return CommandSupportManagerProviders.getCommandSupport(
                                            "authService:organization")
                                    .switchIfEmpty(
                                            Mono.error(
                                                    new BusinessException.NoStackTrace(
                                                            "error.property_org_source_unavailable",
                                                            503)))
                                    .flatMapMany(support -> support.execute(command))
                                    .take(OrganizationSnapshot.MAX_NODES + 1L)
                                    .collectList()
                                    .timeout(Duration.ofSeconds(30));
                        });
    }
}
