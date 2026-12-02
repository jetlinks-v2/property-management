package org.jetlinks.pro.property.facility.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.core.event.EventBus;
import org.jetlinks.core.event.Subscription;
import org.jetlinks.core.message.property.ReportPropertyMessage;
import org.jetlinks.pro.cluster.ClusterEventBus;
import org.jetlinks.pro.cluster.ClusterManagerImpl;
import org.jetlinks.pro.property.facility.entity.DeviceEntity;
import org.jetlinks.pro.property.facility.entity.MappingEntity;
import org.jetlinks.pro.property.facility.entity.ReadingEntity;
import org.jetlinks.pro.property.facility.model.MetricMapping;
import org.jetlinks.pro.test.utils.Clusters;
import org.jetlinks.sdk.server.device.DeviceProperty;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

class FacilityTelemetryReportsTest {
  private final FacilityDevices devices = mock(FacilityDevices.class);
  private final FacilityReadings readings = mock(FacilityReadings.class);
  private final FacilityExecution execution = mock(FacilityExecution.class);
  private final FacilityContext owner = new FacilityContext("tenant", "app", "operator", "Operator");
  private final MappingEntity mapping = FacilityScope.initialize(new MappingEntity(), owner);
  private final DeviceEntity device = FacilityScope.initialize(new DeviceEntity(), owner);
  private final MetricMapping metric = new MetricMapping();
  private final long time = System.currentTimeMillis() - 1000;

  FacilityTelemetryReportsTest() {
    device.setId("local-meter");
    device.setCloudDeviceId("child-meter");
    device.setProductId("meter-product");
    device.setProjectId("project");
    device.setSyncState("active");
    device.setEnergyEnabled(true);
    metric.setPropertyId("Energy");
    mapping.setDeviceId(device.getId());
    mapping.setProjectId(device.getProjectId());
    mapping.setCreateTime(time - 1000);
    mapping.setEnabled(true);
    mapping.setMetrics(List.of(metric));
    when(devices.read(device.getId())).thenReturn(Mono.just(device));
    when(devices.requireBound(device)).thenReturn(Mono.just(device));
    when(execution.asOwner(same(mapping), any())).thenAnswer(call -> {
      Supplier<Mono<?>> work = call.getArgument(1);
      return Mono.defer(work);
    });
  }

  @Test
  void subscribesToTheChildDeviceTopicAndPreservesItsPropertySampleTimeAcrossNodes() {
    var nodes = Clusters.create(2);
    var sourceNode = nodes.getNode(0);
    var propertyNode = nodes.getNode(1);
    var source = new ClusterEventBus("_default", sourceNode.getRpc(),
      new ClusterManagerImpl(sourceNode.getRpc(), sourceNode.getNode()));
    var bus = new ClusterEventBus("_default", propertyNode.getRpc(),
      new ClusterManagerImpl(propertyNode.getRpc(), propertyNode.getNode()));
    var reports = new FacilityTelemetryReports(bus, devices, readings, execution, "_default", "_default");
    var accepted = new CopyOnWriteArrayList<DeviceProperty>();
    when(readings.ingestBatch(same(mapping), same(metric), anyList())).thenAnswer(call -> {
      accepted.addAll(call.getArgument(2));
      return Flux.just(new ReadingEntity());
    });
    var sender = Sinks.<Integer>one();
    var published = sender.asMono().thenMany(Flux.interval(Duration.ofMillis(100)).take(30))
      .concatMap(ignored -> source.publish("/device/meter-product/other-meter/message/property/report", report("other-meter"))
        .then(source.publish("/device/meter-product/child-meter/message/property/report", report("child-meter"))))
      .subscribe();
    try {
      StepVerifier.create(reports.listen(mapping, device).take(1))
        .then(() -> sender.tryEmitValue(1)).expectNextCount(1).expectComplete().verify(Duration.ofSeconds(10));
      assertFalse(accepted.isEmpty());
      assertTrue(accepted.stream().allMatch(sample -> sample.getDeviceId().equals("child-meter")
        && sample.getProperty().equals("Energy") && sample.getValue().equals(744.43)
        && sample.getTimestamp() == time));
      assertNull(mapping.getLastCollectedTime());
    } finally {
      published.dispose();
      bus.shutdown();
      source.shutdown();
      nodes.shutdown();
    }
  }

  @Test
  void revokedAppBindingBlocksTheWholeBatch() {
    var bus = mock(EventBus.class);
    when(bus.subscribe(any(Subscription.class), eq(ReportPropertyMessage.class)))
      .thenReturn(Flux.just(report("child-meter"), report("child-meter")));
    when(devices.requireBound(device)).thenReturn(Mono.error(new AccessDenyException()));
    var reports = new FacilityTelemetryReports(bus, devices, readings, execution, "_default", "_default");
    StepVerifier.create(reports.listen(mapping, device)).expectError(AccessDenyException.class).verify();
    verify(execution).asOwner(same(mapping), any());
    verify(devices).requireBound(device);
    verifyNoInteractions(readings);
  }

  @Test
  void refreshDoesNotDuplicateSubscriptionsAndRemovingMappingCancelsTheStream() {
    var bus = mock(EventBus.class);
    var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
    when(bus.subscribe(any(Subscription.class), eq(ReportPropertyMessage.class)))
      .thenReturn(Flux.<ReportPropertyMessage>never().doOnCancel(() -> cancelled.set(true)));
    var reports = new FacilityTelemetryReports(bus, devices, readings, execution, "_default", "_default");
    reports.start();
    try {
      when(devices.isBound(device)).thenReturn(Mono.just(true));
      StepVerifier.create(reports.refresh(mapping)).expectNext(true).verifyComplete();
      StepVerifier.create(reports.refresh(mapping)).expectNext(true).verifyComplete();
      var subscription = ArgumentCaptor.forClass(Subscription.class);
      verify(bus).subscribe(subscription.capture(), eq(ReportPropertyMessage.class));
      assertArrayEquals(new String[] { "/device/meter-product/child-meter/message/property/report" },
        subscription.getValue().getTopics());
      assertTrue(subscription.getValue().hasFeature(Subscription.Feature.broker));
      when(devices.isBound(device)).thenReturn(Mono.just(false));
      StepVerifier.create(reports.refresh(mapping)).expectNext(false).verifyComplete();
      reports.reconcile(Set.of());
      assertTrue(cancelled.get());
      assertEquals(0, reports.activeSubscriptions());
    } finally {
      reports.stop();
    }
  }

  private ReportPropertyMessage report(String id) {
    return ReportPropertyMessage.create().deviceId(id).timestamp(time + 100)
      .properties(Map.of("Energy", 744.43, "unconfigured", 100))
      .propertySourceTimes(Map.of("Energy", time));
  }
}
