package org.jetlinks.pro.patrol.integration;

import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 单次请求使用基础模块授权的空间根项目选项；选择项目只能收窄该范围。 */
public final class PatrolProjectContext {
    public static final String HEADER = "X-Patrol-Project";
    private final List<PropertyProjectInfo> options;
    private final Map<String, PropertyProjectInfo> projects = new LinkedHashMap<>();
    private final String selectedProject;
    private final String scopeKey;

    public PatrolProjectContext(List<PropertyProjectInfo> options, String selectedProject, String scopeKey) {
        this.options = List.copyOf(options);
        this.options.forEach(project -> projects.put(project.id(), project));
        this.selectedProject = selectedProject == null || selectedProject.isBlank() ? null : selectedProject;
        this.scopeKey = scopeKey;
        if (this.selectedProject != null) requireProject(this.selectedProject);
    }

    public static Mono<PatrolProjectContext> current() {
        return Mono.deferContextual(ctx -> Mono.justOrEmpty(ctx.<PatrolProjectContext>getOrEmpty(PatrolProjectContext.class)))
                .switchIfEmpty(Mono.error(new AccessDenyException.NoStackTrace()));
    }

    public List<PropertyProjectInfo> options() { return options; }
    public String scopeKey() { return scopeKey; }
    public String selectedProject() { return selectedProject; }
    public Set<String> projects() {
        return selectedProject == null ? Set.copyOf(projects.keySet()) : Set.of(selectedProject);
    }

    public String requireProject(String id) {
        if (!projects.containsKey(id) || selectedProject != null && !selectedProject.equals(id))
            throw new AccessDenyException.NoStackTrace();
        return id;
    }

    public String organizationId(String projectId) {
        return projects.get(requireProject(projectId)).organizationId();
    }

    public String projectForWrite(String requested) {
        String id = requested == null || requested.isBlank() ? selectedProject : requested;
        if (id == null) throw new BusinessException("error.patrol.project_required", 400);
        return requireProject(id);
    }

    public PatrolProjectContext forProject(String id) {
        requireProject(id);
        return new PatrolProjectContext(options, id, scopeKey);
    }

    /** 所有巡更配置及附件只允许同一项目引用；项目归属使用空间根标识。 */
    public boolean canReference(String project, String referenceProject) {
        return project != null && project.equals(referenceProject);
    }

    public String projectName(String id) { return projects.get(requireProject(id)).name(); }

    public boolean canUse(String projectId) {
        return projectId != null && projects().contains(projectId);
    }
}
