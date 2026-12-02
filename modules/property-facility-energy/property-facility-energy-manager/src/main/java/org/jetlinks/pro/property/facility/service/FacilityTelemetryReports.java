package org.jetlinks.pro.property.facility.service;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;
import lombok.extern.slf4j.Slf4j;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.core.device.DeviceThingType;
import org.jetlinks.core.event.EventBus;
import org.jetlinks.core.event.Subscription;
import org.jetlinks.core.message.property.ReportPropertyMessage;
import org.jetlinks.pro.property.facility.entity.DeviceEntity;
import org.jetlinks.pro.property.facility.entity.MappingEntity;
import org.jetlinks.pro.property.facility.entity.ReadingEntity;
import org.jetlinks.pro.property.facility.model.MetricMapping;
import org.jetlinks.pro.utils.TopicUtils;
import org.jetlinks.sdk.server.device.DeviceProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** 复用平台总线接收授权设备的新读数，漏收读数由用户触发补采。 */
@Component
@Slf4j
class FacilityTelemetryReports {
  private static final long LEASE_NANOS = Duration.ofMinutes(11).toNanos();
  private final EventBus eventBus;
  private final FacilityDevices devices;
  private final FacilityReadings readings;
  private final FacilityExecution execution;
  private final boolean sameNamespace;
  private final Map<String, Watch> watches = new HashMap<>();
  private final LongAdder collected = new LongAdder();
  private boolean running;

  private record Source(String cloudId, String productId, Long mappingVersion) {}
  private record Watch(Source source, Disposable subscription, long renewedAt) {}

  FacilityTelemetryReports(EventBus eventBus, FacilityDevices devices, FacilityReadings readings, FacilityExecution execution,
    @Value("${facility.telemetry.event-namespace:_default}") String sourceNamespace,
    @Value("${jetlinks.cluster.event-namespace:_default}") String busNamespace) {
    this.eventBus = eventBus;
    this.devices = devices;
    this.readings = readings;
    this.execution = execution;
    this.sameNamespace = Objects.equals(sourceNamespace, busNamespace);
  }

  synchronized void start() {
    running = sameNamespace;
    if (!running) log.warn("Facility meter report namespace differs from the platform bus namespace");
  }

  boolean isRealtimeAvailable() {
    return sameNamespace;
  }

  Mono<Boolean> refresh(MappingEntity mapping) {
    return devices.read(mapping.getDeviceId())
      .filter(device -> eligible(mapping, device))
      .flatMap(device -> devices.isBound(device).map(bound -> bound && watch(mapping, device)))
      .defaultIfEmpty(false);
  }

  /** 只在当前身份通过本地资产与 SaaS 绑定校验后续租。 */
  private synchronized boolean watch(MappingEntity mapping, DeviceEntity device) {
    if (!running) return false;
    String id = mapping.getId();
    var source = new Source(device.getCloudDeviceId(), device.getProductId(), mapping.getVersion());
    var previous = watches.get(id);
    var subscription = previous != null && source.equals(previous.source()) ? previous.subscription() : null;
    if (subscription == null || subscription.isDisposed()) {
      if (previous != null) previous.subscription().dispose();
      subscription = listen(mapping, device).subscribe(collected::add, error ->
        log.warn("Facility meter report stream stopped: mapping={}, type={}", id, error.getClass().getSimpleName()));
    }
    watches.put(id, new Watch(source, subscription, System.nanoTime()));
    return true;
  }

  Flux<Long> listen(MappingEntity mapping, DeviceEntity device) {
    return Flux.defer(() -> {
      var cloudId = device.getCloudDeviceId();
      // 网关子设备也由 DeviceMessageConnector 转发到子设备自己的属性 Topic。
      var topic = TopicUtils.createMessageTopic(ReportPropertyMessage.create(),
        DeviceThingType.device.getTopicPrefix(device.getProductId(), cloudId));
      var subscription = Subscription.of("property-facility-meter-" + mapping.getId(), new String[] { topic },
        Subscription.Feature.local, Subscription.Feature.broker, Subscription.Feature.shared);
      var metricIds = mapping.getMetrics().stream().map(MetricMapping::getPropertyId).toList();
      return eventBus.subscribe(subscription, ReportPropertyMessage.class)
        .filter(report -> cloudId.equals(report.getDeviceId()) && report.getProperties() != null
          && metricIds.stream().anyMatch(report.getProperties()::containsKey))
        // 有界缓冲溢出时终止并记录，历史游标保留供补采。
        .onBackpressureBuffer(256)
        .bufferTimeout(200, Duration.ofSeconds(1), true)
        .concatMap(batch -> execution.asOwner(mapping, () -> devices.read(mapping.getDeviceId())
          .filter(current -> eligible(mapping, current) && cloudId.equals(current.getCloudDeviceId())
            && device.getProductId().equals(current.getProductId()))
          .switchIfEmpty(Mono.error(AccessDenyException::new))
          .flatMap(devices::requireBound)
          .flatMap(ignored -> ingest(mapping, batch).count())), 1);
    });
  }

  private Flux<ReadingEntity> ingest(MappingEntity mapping, List<ReportPropertyMessage> batch) {
    long now = System.currentTimeMillis();
    return Flux.fromIterable(mapping.getMetrics()).concatMap(metric -> {
      var samples = new ArrayList<DeviceProperty>();
      for (var report : batch) {
        var property = report.getCompletePropertyOrNull(metric.getPropertyId());
        if (property == null || property.getTimestamp() <= 0
          || property.getTimestamp() < mapping.getCreateTime() || property.getTimestamp() > now) continue;
        var sample = new DeviceProperty();
        sample.setDeviceId(report.getDeviceId());
        sample.setProperty(metric.getPropertyId());
        sample.setTimestamp(property.getTimestamp());
        sample.setValue(property.getValue());
        samples.add(sample);
      }
      // 实时与历史共用采样时间和来源键，重复上报或补采不会再次入库。
      return readings.ingestBatch(mapping, metric, samples);
    });
  }

  private static boolean eligible(MappingEntity mapping, DeviceEntity device) {
    return Boolean.TRUE.equals(mapping.getEnabled()) && !Boolean.TRUE.equals(mapping.getDeleted())
      && Boolean.TRUE.equals(device.getEnergyEnabled()) && !Boolean.TRUE.equals(device.getDeleted())
      && "active".equals(device.getSyncState()) && Objects.equals(mapping.getProjectId(), device.getProjectId())
      && isTopicSegment(device.getProductId()) && isTopicSegment(device.getCloudDeviceId());
  }

  private static boolean isTopicSegment(String value) {
    return value != null && !value.isBlank() && !value.matches(".*[/+#*{}].*");
  }

  synchronized void reconcile(Set<String> active) {
    watches.keySet().removeIf(id -> {
      if (active.contains(id)) return false;
      watches.get(id).subscription().dispose();
      return true;
    });
  }

  synchronized void expire() {
    long now = System.nanoTime();
    watches.values().removeIf(watch -> {
      if (now - watch.renewedAt() < LEASE_NANOS) return false;
      watch.subscription().dispose();
      return true;
    });
  }

  synchronized void stop() {
    running = false;
    watches.values().forEach(watch -> watch.subscription().dispose());
    watches.clear();
  }

  synchronized int activeSubscriptions() {
    return (int) watches.values().stream().filter(watch -> !watch.subscription().isDisposed()).count();
  }

  long collectedCount() {
    return collected.sum();
  }
}
