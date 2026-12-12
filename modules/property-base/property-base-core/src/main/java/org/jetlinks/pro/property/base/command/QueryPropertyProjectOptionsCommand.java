package org.jetlinks.pro.property.base.command;

import org.jetlinks.core.command.AbstractCommand;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import reactor.core.publisher.Flux;

/** Lists the projects authorized for the current application and asset context. */
public class QueryPropertyProjectOptionsCommand
        extends AbstractCommand<Flux<PropertyProjectInfo>, QueryPropertyProjectOptionsCommand> {
    public static final String SERVICE_ID = QueryPropertyProjectCommand.SERVICE_ID;
}
