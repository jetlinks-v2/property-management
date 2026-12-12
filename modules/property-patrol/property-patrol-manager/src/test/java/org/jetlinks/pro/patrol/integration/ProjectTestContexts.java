package org.jetlinks.pro.patrol.integration;

import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import java.util.List;

public final class ProjectTestContexts {
    public static PatrolProjectContext project(String scope) {
        var node = new PropertyProjectInfo("project", "Project", "project-org");
        return new PatrolProjectContext(List.of(node), "project", scope);
    }
}
