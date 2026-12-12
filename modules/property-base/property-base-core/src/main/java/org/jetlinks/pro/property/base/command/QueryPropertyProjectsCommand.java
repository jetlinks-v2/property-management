package org.jetlinks.pro.property.base.command;

import lombok.Getter;
import lombok.Setter;
import org.jetlinks.core.command.AbstractCommand;
import reactor.core.publisher.Flux;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;

/** 查询当前租户及资产范围内由组织关联的空间根节点，返回的 ID 为项目根节点 ID。
 * 调用方保留 Authentication、AssetsHolder、TenantHolder 上下文；不接受伪造身份参数，不触发同步。 */
@Getter @Setter
public class QueryPropertyProjectsCommand extends AbstractCommand<Flux<PropertyOrganizationInfo>, QueryPropertyProjectsCommand> {
    public static final String SERVICE_ID = "propertyService:directory";
}
