package org.jetlinks.pro.property.base.command;

import org.jetlinks.core.command.AbstractCommand;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;

import reactor.core.publisher.Mono;

import java.io.Serial;

/**
 * 按空间根节点 ID 读取已绑定组织且有权访问的物业项目。
 *
 * @see PropertyProjectInfo
 * @since 2.20.0
 */
public class QueryPropertyProjectCommand
        extends AbstractCommand<Mono<PropertyProjectInfo>, QueryPropertyProjectCommand> {
    @Serial private static final long serialVersionUID = 1L;

    public static final String SERVICE_ID = "propertyService:project";

    public String getProjectId() {
        var value = getOrNull("projectId", String.class);
        return value;
    }

    public void setProjectId(String value) {
        with("projectId", value);
    }
}
