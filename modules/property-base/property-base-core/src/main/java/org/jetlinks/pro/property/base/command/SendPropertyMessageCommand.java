package org.jetlinks.pro.property.base.command;

import org.jetlinks.core.command.AbstractCommand;
import org.jetlinks.pro.property.base.message.PropertyMessage;

import reactor.core.publisher.Mono;

/** 使用原调用人权限。相同项目中业务 ID 唯一，重复调用不能产生新投递。 */
public class SendPropertyMessageCommand
        extends AbstractCommand<Mono<PropertyMessage.Receipt>, SendPropertyMessageCommand> {
    private static final long serialVersionUID = 1L;
    public static final String SERVICE_ID = "propertyService:message";

    public PropertyMessage getRequest() {
        return getOrNull("request", PropertyMessage.class);
    }

    public void setRequest(PropertyMessage request) {
        with("request", request);
    }
}
