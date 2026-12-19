package org.jetlinks.pro.property.facility.service;

import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.property.base.command.QueryPropertyProjectsCommand;
import org.jetlinks.pro.property.base.command.GetCurrentPropertyEmployeeCommand;
import org.jetlinks.pro.property.facility.entity.TaskEntity;
import org.jetlinks.pro.property.base.command.QueryPropertyEmployeePageCommand;
import org.jetlinks.pro.property.base.command.QueryPropertyOrganizationTreeCommand;
import org.jetlinks.pro.property.base.command.QueryPropertySpacesCommand;
import org.jetlinks.pro.property.base.command.QueryPropertyUsersCommand;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.property.base.space.PropertySpaceInfo;
import org.jetlinks.pro.property.base.user.PropertyUserInfo;
import org.jetlinks.pro.property.base.user.PropertyEmployeeInfo;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** 设施只依赖基础模块公共契约，标注及空间绑定每次从同一个服务读取，不保存第二份镜像。 */
@Service
@RequiredArgsConstructor
public class FacilityDirectory {

  public Flux<PropertyOrganizationInfo> projects() {
    return support().flatMapMany(s ->
      s.execute(new QueryPropertyProjectsCommand())
    );
  }

  public Mono<PropertyOrganizationInfo> project(String id) {
    return projects()
      .filter(p -> p.getId().equals(id))
      .next()
      .switchIfEmpty(
        Mono.error(
          new BusinessException("error.facility.project_not_enabled", 400)
        )
      );
  }

  public Flux<PropertyUserInfo> employees() {
    var command = new QueryPropertyUsersCommand();
    command.setEmployeesOnly(true);
    return support().flatMapMany(s -> s.execute(command));
  }

  /** 由基础目录在分页前按项目绑定的组织及调用者资产权限筛选有效员工。 */
  public Flux<PropertyEmployeeInfo> projectEmployees(String projectId) {
    return project(projectId).thenMany(
      projectEmployeePage(projectId, 0)
        .expand(page -> (long) (page.getPageIndex() + 1) * 200 < page.getTotal()
          ? projectEmployeePage(projectId, page.getPageIndex() + 1) : Mono.empty())
        .concatMapIterable(PagerResult::getData)
    );
  }

  public Flux<PropertyUserInfo> projectEmployeeAccounts(String projectId) {
    var command = new QueryPropertyUsersCommand();
    command.setProjectId(projectId);
    command.setEmployeesOnly(true);
    return project(projectId).thenMany(support().flatMapMany(s -> s.execute(command)));
  }

  private Mono<PagerResult<PropertyEmployeeInfo>> projectEmployeePage(String projectId, int pageIndex) {
    return Mono.defer(() -> {
      var query = QueryParamEntity.newQuery().orderByAsc("id").getParam();
      query.setPageIndex(pageIndex);
      query.setPageSize(200);
      var command = new QueryPropertyEmployeePageCommand();
      command.setProjectId(projectId);
      command.setQuery(query);
      return employeeSupport().flatMap(s -> s.execute(command))
        .doOnNext(page -> page.setPageIndex(pageIndex));
    });
  }

  public Mono<PropertyUserInfo> user(String id) {
    var command = new QueryPropertyUsersCommand();
    command.setEmployeesOnly(true);
    command.setIds(List.of(id));
    return support()
      .flatMapMany(s -> s.execute(command))
      .next();
  }

  public Mono<PropertyUserInfo> employee(String id) {
    return Authentication.currentReactive()
      .flatMap(auth -> {
        if (id == null || id.isBlank()) return Mono.<PropertyUserInfo>empty();
        if (!id.equals(org.jetlinks.pro.property.base.user.PropertyPerson.id(auth))) return user(id);
        // An employee executing their own task needs their effective identity,
        // not permission to browse the shared user directory.
        return CommandSupportManagerProviders.getCommandSupport(
            GetCurrentPropertyEmployeeCommand.SERVICE_ID)
          .flatMap(s -> s.execute(
            new GetCurrentPropertyEmployeeCommand()))
          .map(employee -> {
            var info = new PropertyUserInfo();
            info.setId(employee.id());
            info.setUserIds(employee.userIds());
            info.setName(employee.name());
            info.setTelephone(employee.telephone());
            info.setStatus((byte) 1);
            info.setIdentities(List.of("employee"));
            return info;
          });
      })
      .filter(
        p -> p.isEmployee() && p.getStatus() != null && p.getStatus() == 1
      )
      .switchIfEmpty(
        Mono.error(
          new BusinessException("error.facility.employee_required", 400)
        )
      );
  }

  public Flux<PropertyOrganizationInfo> organizations() {
    return organizationTree().expand(org ->
      Flux.fromIterable(org.getChildren() == null ? List.of() : org.getChildren())
    );
  }

  public Flux<PropertyOrganizationInfo> externalOrganizationTree() {
    return organizationTree();
  }

  private Flux<PropertyOrganizationInfo> organizationTree() {
    return CommandSupportManagerProviders.getCommandSupport(QueryPropertyOrganizationTreeCommand.SERVICE_ID)
      .switchIfEmpty(Mono.error(new BusinessException("error.facility.directory_unavailable", 503)))
      .flatMapMany(s -> s.execute(new QueryPropertyOrganizationTreeCommand()));
  }

  public Mono<Void> externalOrganization(String id) {
    return organizations()
      .filter(org -> Objects.equals(id, org.getId()))
      .next()
      .switchIfEmpty(Mono.error(new BusinessException("error.facility.external_organization_required", 400)))
      .then();
  }

  private Mono<org.jetlinks.core.command.CommandSupport> employeeSupport() {
    return CommandSupportManagerProviders.getCommandSupport(QueryPropertyEmployeePageCommand.SERVICE_ID)
      .switchIfEmpty(Mono.error(new BusinessException("error.facility.directory_unavailable", 503)));
  }

  Mono<PropertyEmployeeInfo> currentEmployee(String projectId) {
    var command = new GetCurrentPropertyEmployeeCommand();
    command.setProjectId(projectId);
    return employeeSupport().flatMap(s -> s.execute(command));
  }

  public Mono<Void> taskAssignee(TaskEntity task, String userId) {
    return projectEmployee(task.getProjectId(), userId).then();
  }

  public Mono<PropertyEmployeeInfo> projectEmployee(String projectId, String userId) {
    if (userId == null || userId.isBlank()) {
      return Mono.error(new BusinessException("error.facility.employee_required", 400));
    }
    if (projectId == null || projectId.isBlank()) {
      return Mono.error(new BusinessException("error.facility.project_employee_required", 400));
    }
    return Authentication.currentReactive().flatMap(auth -> {
      if (userId.equals(org.jetlinks.pro.property.base.user.PropertyPerson.id(auth))) return currentEmployee(projectId);
      return projectEmployeeInfo(projectId, userId);
    }).switchIfEmpty(Mono.error(new BusinessException("error.facility.project_employee_required", 400)));
  }

  Mono<PropertyEmployeeInfo> projectEmployeeInfo(String projectId, String userId) {
    var command = new QueryPropertyEmployeePageCommand();
    command.setProjectId(projectId);
    command.setQuery(QueryParamEntity.newQuery().where("id", userId).getParam());
    return employeeSupport().flatMap(s -> s.execute(command))
      .flatMapMany(page -> Flux.fromIterable(page.getData()))
      .filter(person -> userId.equals(person.id())).next();
  }

  public Flux<PropertyEmployeeInfo> taskAssignees(TaskEntity task) {
    return projectEmployees(task.getProjectId());
  }

  public Mono<Boolean> canClaim(TaskEntity task) {
    if (!"open".equals(task.getState()) || task.getProjectId() == null) return Mono.just(false);
    return currentEmployee(task.getProjectId()).hasElement();
  }

  /** Eligibility is applied before pagination and remains intersected with task AssetsHolder permissions. */
  public Mono<QueryParamEntity> claimPool(QueryParamEntity query) {
    return projects().concatMap(project -> currentEmployee(project.getId()).map(person -> project.getId()))
      .collectList().map(ids -> query.clone().toNestQuery().and("state", "open")
        .in("projectId", ids.isEmpty() ? List.of("") : ids).getParam());
  }

  public Flux<PropertySpaceInfo> spaces(String projectId) {
    var command = new QueryPropertySpacesCommand();
    command.setProjectId(projectId);
    return support().flatMapMany(s -> s.execute(command));
  }

  public Mono<PropertySpaceInfo> space(String projectId, String id) {
    return spaces(projectId)
      .filter(p -> p.getId().equals(id))
      .next()
      .switchIfEmpty(
        Mono.error(
          new BusinessException("error.facility.space_project_mismatch", 400)
        )
      );
  }

  public Flux<org.jetlinks.pro.property.base.customer.PropertyCustomerInfo> customers(
    String projectId,
    String spaceId
  ) {
    var command =
      new org.jetlinks.pro.property.base.command.QueryPropertyCustomersCommand();
    command.setProjectId(projectId);
    command.setSpaceId(spaceId);
    return CommandSupportManagerProviders.getCommandSupport(command.SERVICE_ID)
      .switchIfEmpty(
        Mono.error(
          new BusinessException("error.facility.directory_unavailable", 503)
        )
      )
      .flatMapMany(s -> s.execute(command));
  }

  private Mono<org.jetlinks.core.command.CommandSupport> support() {
    return CommandSupportManagerProviders.getCommandSupport(
      QueryPropertyUsersCommand.SERVICE_ID
    ).switchIfEmpty(
      Mono.error(
        new BusinessException("error.facility.directory_unavailable", 503)
      )
    );
  }
}
