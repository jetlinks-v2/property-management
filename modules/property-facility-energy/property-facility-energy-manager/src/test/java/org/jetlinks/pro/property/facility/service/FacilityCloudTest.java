package org.jetlinks.pro.property.facility.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.hswebframework.web.api.crud.entity.PagerResult;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.sdk.server.device.DeviceProperty;
import org.jetlinks.sdk.server.device.cmd.GetMetadataCommand;
import org.jetlinks.sdk.server.device.cmd.QueryPropertyEachCommand;
import org.jetlinks.sdk.server.commons.cmd.QueryPagerCommand;
import org.jetlinks.pro.assets.impl.terms.DimensionAssetsTerm;
import org.jetlinks.core.command.CommandSupport;
import org.jetlinks.core.annotation.command.CommandHandler;
import org.jetlinks.supports.command.JavaBeanCommandSupport;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/** Source adapter pagination is validated before ingestion and cursor advancement. */
class FacilityCloudTest {

  @Test
  void bindingLookupQueriesOnlyRequestedDevicesInTheCurrentApplication() {
    var scope = mock(FacilityScope.class);
    when(scope.current()).thenReturn(Mono.just(new FacilityContext("tenant", "app", "user", "User")));
    var cloud = spy(new FacilityCloud(scope));
    var provider = mock(CommandSupport.class);
    doReturn(Mono.just(provider)).when(cloud).support();
    var device = new org.jetlinks.sdk.server.device.DeviceInfo();
    device.setId("meter");
    when(provider.execute(any(QueryPagerCommand.class))).thenAnswer(invocation -> {
      QueryPagerCommand<?> command = invocation.getArgument(0);
      var query = command.asQueryParam();
      assertEquals(1, query.getPageSize());
      assertEquals(Set.of("meter"), query.getTerms().get(1).getValue());
      var binding = assertInstanceOf(DimensionAssetsTerm.class, query.getTerms().get(0).getValue());
      assertEquals("app", binding.getTargets().iterator().next().getId());
      return Mono.just(new PagerResult<>(1, List.of(device)));
    });
    StepVerifier.create(cloud.boundDeviceIds(Set.of("meter"))).expectNext(Set.of("meter")).verifyComplete();
    verify(provider).execute(any(QueryPagerCommand.class));
  }

  @Test
  void unassignedCatalogUsesCurrentApplicationAssetsWithoutOrganizationConstraint() {
    var scope = mock(FacilityScope.class);
    when(scope.current()).thenReturn(Mono.just(new FacilityContext("tenant", "app", "user", "User")));
    var cloud = spy(new FacilityCloud(scope));
    var provider = mock(CommandSupport.class);
    doReturn(Mono.just(provider)).when(cloud).support();
    when(provider.execute(any(QueryPagerCommand.class))).thenAnswer(invocation -> {
      QueryPagerCommand<?> command = invocation.getArgument(0);
      var query = command.asQueryParam();
      var constraint = assertInstanceOf(DimensionAssetsTerm.class, query.getTerms().get(0).getValue());
      assertEquals("device", constraint.getAssetType());
      assertEquals("business_application", constraint.getTargets().iterator().next().getType());
      assertEquals("app", constraint.getTargets().iterator().next().getId());
      // 应用没有组织闭包记录；使用 closure 会把直接授权设备错误过滤成空。
      assertEquals(Boolean.FALSE, constraint.getClosure());
      return Mono.error(new AccessDenyException());
    });
    StepVerifier.create(cloud.page(null, 0, 100)).expectError(AccessDenyException.class).verify();
  }

  @Test
  void devicePageKeepsProjectConstraintAndOwningProviderDenial() {
    var scope = mock(FacilityScope.class);
    when(scope.current()).thenReturn(Mono.just(new FacilityContext("tenant", "app", "user", "User")));
    var cloud = spy(new FacilityCloud(scope));
    var provider = mock(CommandSupport.class);
    doReturn(Mono.just(provider)).when(cloud).support();
    when(provider.execute(any(QueryPagerCommand.class))).thenAnswer(invocation -> {
      QueryPagerCommand<?> command = invocation.getArgument(0);
      var query = command.asQueryParam();
      assertEquals(2, query.getPageIndex());
      assertEquals(50, query.getPageSize());
      assertEquals(1, query.getTerms().size());
      var constraint = assertInstanceOf(DimensionAssetsTerm.class, query.getTerms().get(0).getValue());
      assertEquals("device", constraint.getAssetType());
      assertEquals("org", constraint.getTargets().iterator().next().getType());
      assertEquals("project", constraint.getTargets().iterator().next().getId());
      assertEquals(Boolean.TRUE, constraint.getClosure());
      return Mono.error(new AccessDenyException());
    });
    StepVerifier.create(cloud.page("project", 2, 50)).expectError(AccessDenyException.class).verify();
    verify(provider).execute(any(QueryPagerCommand.class));
  }

  @Test
  void historyUsesPublicCommandAndRestoresRemoteRows() {
    var cloud = spy(new FacilityCloud(mock(FacilityScope.class)));
    var deviceService = JavaBeanCommandSupport.create(new DeviceHistoryProvider());
    var proxy = mock(CommandSupport.class);
    doReturn(Mono.just(proxy)).when(cloud).support();
    when(proxy.execute(any(QueryPropertyEachCommand.class))).thenAnswer(call -> {
      QueryPropertyEachCommand command = call.getArgument(0);
      assertEquals("QueryPropertyEach", command.getCommandId());
      return deviceService.executeToFlux(command.getCommandId(), command.asMap())
        .map(row -> (DeviceProperty) command.createResponseData(row));
    });
    StepVerifier.create(cloud.history("meter", "total", 10, 100)
        .contextWrite(context -> context.put("authorized", true)))
      .assertNext(reading -> {
        assertEquals(20L, reading.getTimestamp());
        assertEquals(12, reading.getValue());
      }).verifyComplete();
    StepVerifier.create(cloud.history("meter", "total", 10, 100))
      .expectError(AccessDenyException.class).verify();
  }

  public static class DeviceHistoryProvider {
    @CommandHandler
    public Flux<DeviceProperty> queryPropertiesEach(QueryPropertyEachCommand command) {
      return Flux.deferContextual(context -> {
        if (!context.getOrDefault("authorized", false)) return Flux.error(new AccessDenyException());
        assertEquals("meter", command.getDeviceId());
        assertEquals(List.of("total"), command.getProperties());
        var query = command.asQueryParam();
        assertFalse(query.isPaging());
        assertEquals(List.of(10L, 100L), query.getTerms().stream().map(term -> term.getValue()).toList());
        assertEquals(List.of("gte", "lt"), query.getTerms().stream().map(term -> term.getTermType()).toList());
        assertEquals("timestamp", query.getSorts().get(0).getName());
        return Flux.just(sample());
      });
    }
  }

  @Test
  void metadataUsesOwningCommandAndPropagatesDenial() {
    var cloud = spy(new FacilityCloud(mock(FacilityScope.class)));
    var provider = mock(CommandSupport.class);
    doReturn(Mono.just(provider)).when(cloud).support();
    when(provider.execute(any(GetMetadataCommand.class))).thenAnswer(invocation -> {
      assertEquals("meter", ((GetMetadataCommand) invocation.getArgument(0)).getId());
      return Mono.error(new AccessDenyException());
    });
    StepVerifier.create(cloud.metadata("meter")).expectError(AccessDenyException.class).verify();
    verify(provider).execute(any(GetMetadataCommand.class));
  }

  @Test
  void incompleteHistoryNeverEmitsPartialData() {
    var cloud = spy(new FacilityCloud(mock(FacilityScope.class)));
    var provider = mock(CommandSupport.class);
    doReturn(Mono.just(provider)).when(cloud).support();
    var failure = new IllegalStateException("interrupted query");
    when(provider.execute(any(QueryPropertyEachCommand.class)))
      .thenReturn(Flux.concat(Flux.just(sample()), Flux.error(failure)));
    StepVerifier.create(cloud.history("meter", "total", 1, 1000)).expectErrorMatches(error -> error == failure).verify();
  }

  @Test
  void oversizedHistoryIsCancelledWithoutEmittingPartialData() {
    var cloud = spy(new FacilityCloud(mock(FacilityScope.class)));
    var provider = mock(CommandSupport.class);
    doReturn(Mono.just(provider)).when(cloud).support();
    var requested = new java.util.concurrent.atomic.AtomicInteger();
    when(provider.execute(any(QueryPropertyEachCommand.class)))
      .thenReturn(Flux.just(sample()).repeat().doOnNext(ignored -> requested.incrementAndGet()));
    StepVerifier.create(cloud.history("meter", "total", 1, 1000))
      .expectError(BusinessException.class).verify();
    assertEquals(50_001, requested.get());
  }

  @Test
  void emptyHistoryIsAValidResult() {
    var cloud = spy(new FacilityCloud(mock(FacilityScope.class)));
    var provider = mock(CommandSupport.class);
    doReturn(Mono.just(provider)).when(cloud).support();
    when(provider.execute(any(QueryPropertyEachCommand.class))).thenReturn(Flux.empty());
    StepVerifier.create(cloud.history("meter", "total", 1, 1000)).verifyComplete();
  }

  private static DeviceProperty sample() {
    var row = new DeviceProperty();
    row.setDeviceId("meter");
    row.setProperty("total");
    row.setTimestamp(20);
    row.setValue(12);
    return row;
  }
}
