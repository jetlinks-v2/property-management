package org.jetlinks.pro.property.base.command;

import org.jetlinks.core.command.AbstractCommand;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import reactor.core.publisher.Flux;

/** Queries the authorized organization and departments associated with a project space root. */
public class QueryPropertyProjectOrganizationsCommand
        extends AbstractCommand<Flux<PropertyOrganizationInfo>, QueryPropertyProjectOrganizationsCommand> {
    public static final String SERVICE_ID = QueryPropertyProjectCommand.SERVICE_ID;

    public void setProjectId(String projectId) {
        with("projectId", projectId);
    }

    public String getProjectId() {
        return getOrNull("projectId", String.class);
    }
}
