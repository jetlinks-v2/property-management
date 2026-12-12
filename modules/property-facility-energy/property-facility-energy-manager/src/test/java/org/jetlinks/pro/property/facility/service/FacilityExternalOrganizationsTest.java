package org.jetlinks.pro.property.facility.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.List;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.core.command.CommandSupport;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.property.base.command.QueryPropertyOrganizationTreeCommand;
import org.jetlinks.pro.property.base.organization.OrganizationType;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.property.facility.web.FacilityContextController;
import org.jetlinks.pro.property.facility.entity.FacilityPlanEntity;
import org.jetlinks.pro.property.base.user.PropertyUserInfo;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class FacilityExternalOrganizationsTest {
  private final FacilityDirectory directory = spy(new FacilityDirectory());
  private final CommandSupport support = mock(CommandSupport.class);

  private PropertyOrganizationInfo org(String id, OrganizationType type, PropertyOrganizationInfo... children) {
    var node = new PropertyOrganizationInfo();
    node.setId(id);
    node.setName(id);
    node.setOrganizationType(type);
    node.setChildren(List.of(children));
    for (var child : children) child.setParentId(id);
    return node;
  }

  private Flux<PropertyOrganizationInfo> options() {
    return new FacilityContextController(directory, null).organizations();
  }

  @Test
  void keepsAllAuthorizedOrganizationBranches() {
    var vendor = org("vendor", OrganizationType.external, org("internal-child", null));
    var branch = org("branch", null, vendor);
    var root = org("root", null, org("project", OrganizationType.project), branch);
    when(support.execute(any(QueryPropertyOrganizationTreeCommand.class))).thenReturn(Flux.just(root));
    try (var commands = mockStatic(CommandSupportManagerProviders.class)) {
      commands.when(() -> CommandSupportManagerProviders.getCommandSupport(QueryPropertyOrganizationTreeCommand.SERVICE_ID))
        .thenReturn(Mono.just(support));
      StepVerifier.create(options().collectList()).assertNext(rows -> {
        assertEquals(1, rows.size());
        assertEquals("root", rows.get(0).getId());
        var children = rows.get(0).getChildren();
        assertEquals(List.of("project", "branch"), children.stream().map(PropertyOrganizationInfo::getId).toList());
        var result = children.get(1).getChildren().get(0);
        assertEquals("vendor", result.getId());
        assertEquals("branch", result.getParentId());
        assertEquals(OrganizationType.external, result.getOrganizationType());
        assertEquals("internal-child", result.getChildren().get(0).getId());
        assertEquals(2, root.getChildren().size());
        assertEquals(1, vendor.getChildren().size());
      }).verifyComplete();
    }
  }

  @Test
  void organizationsDoNotRequireALegacyType() {
    when(support.execute(any(QueryPropertyOrganizationTreeCommand.class)))
      .thenReturn(Flux.just(org("root", null, org("project", OrganizationType.project))));
    try (var commands = mockStatic(CommandSupportManagerProviders.class)) {
      commands.when(() -> CommandSupportManagerProviders.getCommandSupport(QueryPropertyOrganizationTreeCommand.SERVICE_ID))
        .thenReturn(Mono.just(support));
      StepVerifier.create(options()).expectNextCount(1).verifyComplete();
    }
  }

  @Test
  void anAuthorizedExternalRootDoesNotLoadAnInaccessibleParent() {
    var vendor = org("vendor", OrganizationType.external);
    vendor.setParentId("outside-scope");
    vendor.setChildren(null);
    when(support.execute(any(QueryPropertyOrganizationTreeCommand.class))).thenReturn(Flux.just(vendor));
    try (var commands = mockStatic(CommandSupportManagerProviders.class)) {
      commands.when(() -> CommandSupportManagerProviders.getCommandSupport(QueryPropertyOrganizationTreeCommand.SERVICE_ID))
        .thenReturn(Mono.just(support));
      StepVerifier.create(options()).assertNext(result -> {
        assertEquals("vendor", result.getId());
        assertEquals("outside-scope", result.getParentId());
      }).verifyComplete();
    }
  }

  @Test
  void directoryFailuresArePropagatedInsteadOfReturningEmptyOptions() {
    var failure = new IllegalStateException("directory unavailable");
    when(support.execute(any(QueryPropertyOrganizationTreeCommand.class))).thenReturn(Flux.error(failure));
    try (var commands = mockStatic(CommandSupportManagerProviders.class)) {
      commands.when(() -> CommandSupportManagerProviders.getCommandSupport(QueryPropertyOrganizationTreeCommand.SERVICE_ID))
        .thenReturn(Mono.just(support));
      StepVerifier.create(options()).expectErrorMatches(error -> error == failure).verify();
    }
  }

  @Test
  void validationAcceptsRealAuthorizedOrganizationIds() {
    doReturn(Flux.just(org("project", OrganizationType.project), org("unmarked", null),
      org("vendor", OrganizationType.external))).when(directory).organizations();
    StepVerifier.create(directory.externalOrganization("vendor")).verifyComplete();
    StepVerifier.create(directory.externalOrganization("unmarked")).verifyComplete();
    StepVerifier.create(directory.externalOrganization("missing")).expectError(BusinessException.class).verify();
  }

}
