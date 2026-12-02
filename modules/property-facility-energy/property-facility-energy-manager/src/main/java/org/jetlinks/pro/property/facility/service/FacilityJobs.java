package org.jetlinks.pro.property.facility.service;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.*;
import javax.management.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jetlinks.core.trace.MonoTracer;
import org.jetlinks.pro.plugin.context.ClusterPluginScheduler;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Service;
import reactor.core.Disposable;
import reactor.core.publisher.*;

/** 集群单执行轮询、持久化任务CAS、真实身份恢复；逐项失败隔离且保留来源游标。 */
@Service
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(
  name = "facility.jobs.enabled",
  havingValue = "true",
  matchIfMissing = true
)
public class FacilityJobs implements SmartLifecycle, FacilityJobsMBean {

  private final JobStore jobs;
  private final PlanStore plans;
  private final MappingStore mappings;
  private final RuleStore rules;
  private final FacilityExecution execution;
  private final FacilitySync sync;
  private final FacilityPlans planManager;
  private final FacilityTelemetryReports telemetryReports;
  private final FacilityAlerts alerts;
  private final FacilityNotifications notifications;
  private final FacilityTaskMessages taskMessages;
  private final FacilityMeterMonths meterMonths;
  private final ClusterPluginScheduler scheduler = new ClusterPluginScheduler(
    "property-facility-energy"
  );
  private final AtomicBoolean polling = new AtomicBoolean(), planning = new AtomicBoolean(), evaluatingRules = new AtomicBoolean();
  private final AtomicBoolean refreshingSubscriptions = new AtomicBoolean();
  private final AtomicLong failures = new AtomicLong(),
    synced = new AtomicLong();
  private volatile boolean running;
  private volatile long completed;
  private Disposable task, telemetrySubscriptionTask, telemetryLeaseTask, planTask, ruleTask, messageTask, meterTask;
  private ObjectName objectName;

  public Mono<Void> poll() {
    return Mono.when(pollPlans(), pollBackground(), refreshTelemetrySubscriptions(), pollRules(), taskMessages.poll());
  }

  /** 周期生单使用独立互斥，订阅更新期间仍按时检查到期计划。 */
  public Mono<Void> pollPlans() {
    return Mono.defer(() -> {
      if (!planning.compareAndSet(false, true)) return Mono.empty();
      return plans.createQuery()
        .where("enabled", true).and("deleted", false).notNull("cycleId")
        .lte("nextRunTime", System.currentTimeMillis()).fetch().take(100)
        .concatMap(row -> execution.asOwner(row, () -> planManager.generate(row.getId()))
          .onErrorResume(e -> failure("plan", row.getId(), e)))
        .then().doFinally(s -> planning.set(false))
        .as(MonoTracer.create("/property/facility-energy/jobs/plans"));
    });
  }

  /** 预警与通知使用独立互斥，保持规则轮询及时运行。 */
  public Mono<Void> pollRules() {
    return Mono.defer(() -> {
      if (!evaluatingRules.compareAndSet(false, true)) return Mono.empty();
      return Mono.defer(() -> rules.createQuery()
        .where("enabled", true).and("deleted", false).and("ruleType", "plan").fetch().limitRate(32)
        .concatMap(row -> execution.asOwner(row, () -> alerts.evaluate(row))
          .onErrorResume(e -> failure("rule", row.getId(), e)))
        .then(Mono.defer(notifications::poll)))
        .doFinally(s -> evaluatingRules.set(false))
        .as(MonoTracer.create("/property/facility-energy/jobs/rules"));
    });
  }

  private Mono<Void> pollBackground() {
    return Mono.defer(() -> {
      if (!polling.compareAndSet(false, true)) return Mono.empty();
      long now = System.currentTimeMillis();
      return jobs
        .createQuery()
        .where("kind", "sync")
        .and("enabled", true)
        .lte("nextRunTime", now)
        .lte("leaseUntil", now)
        .fetch()
        .take(20)
        .concatMap(row ->
          execution
            .asOwner(row, () -> sync.run(row))
            .doOnNext(v -> synced.incrementAndGet())
            .onErrorResume(e -> failure("sync", row.getId(), e))
        )
        .then()
        .doOnSuccess(v -> completed = System.currentTimeMillis())
        .doFinally(s -> polling.set(false))
        .as(MonoTracer.create("/property/facility-energy/jobs"));
    });
  }

  private Mono<Void> refreshTelemetrySubscriptions() {
    return Mono.defer(() -> {
      if (!telemetryReports.isRealtimeAvailable() || !refreshingSubscriptions.compareAndSet(false, true)) {
        return Mono.empty();
      }
      var subscribed = new HashSet<String>();
      // 只核对已启用仪表的订阅资格，历史读数查询由用户手动触发。
      return mappings.createQuery().where("enabled", true).and("deleted", false).fetch().limitRate(32)
        .concatMap(row ->
          execution
            .asOwner(row, () -> telemetryReports.refresh(row))
            .filter(Boolean.TRUE::equals)
            .doOnNext(v -> subscribed.add(row.getId()))
            .onErrorResume(e -> failure("telemetry-subscription", row.getId(), e))
        )
        .then()
        .doOnSuccess(ignored -> telemetryReports.reconcile(subscribed))
        .doFinally(s -> refreshingSubscriptions.set(false))
        .as(MonoTracer.create("/property/facility-energy/jobs/energy-subscriptions"));
    });
  }

  private <T> Mono<T> failure(String kind, String id, Throwable e) {
    failures.incrementAndGet();
    log.warn(
      "Facility job failed: kind={}, id={}, type={}",
      kind,
      id,
      e.getClass().getSimpleName()
    );
    return Mono.empty();
  }

  public synchronized void start() {
    if (running) return;
    telemetryReports.start();
    task = scheduler.interval(
      "facility-jobs",
      Mono.defer(this::pollBackground),
      Duration.ofSeconds(30),
      true
    );
    if (telemetryReports.isRealtimeAvailable()) {
      telemetrySubscriptionTask = scheduler.interval("facility-energy-report-subscriptions",
        Mono.defer(this::refreshTelemetrySubscriptions), Duration.ofMinutes(5), true);
      telemetryLeaseTask = scheduler.interval("facility-energy-report-lease",
        Mono.fromRunnable(telemetryReports::expire), Duration.ofMinutes(1), false);
    }
    planTask = scheduler.interval(
      "facility-plan-jobs", Mono.defer(this::pollPlans), Duration.ofSeconds(30), true
    );
    ruleTask = scheduler.interval(
      "facility-rule-jobs", Mono.defer(this::pollRules), Duration.ofSeconds(30), true
    );
    messageTask = scheduler.interval("facility-task-messages", Mono.defer(taskMessages::poll), Duration.ofSeconds(15), true);
    meterTask = scheduler.interval("facility-meter-months", Mono.defer(meterMonths::poll), Duration.ofMinutes(10), true);
    running = true;
    try {
      objectName = new ObjectName(
        "org.jetlinks:type=PropertyFacilityEnergy,name=Jobs"
      );
      ManagementFactory.getPlatformMBeanServer().registerMBean(
        new StandardMBean(this, FacilityJobsMBean.class),
        objectName
      );
    } catch (Exception e) {
      log.warn("Facility MBean unavailable", e);
    }
  }

  public synchronized void stop() {
    running = false;
    if (task != null) task.dispose();
    if (telemetrySubscriptionTask != null) telemetrySubscriptionTask.dispose();
    if (telemetryLeaseTask != null) telemetryLeaseTask.dispose();
    telemetryReports.stop();
    if (planTask != null) planTask.dispose();
    if (ruleTask != null) ruleTask.dispose();
    if (messageTask != null) messageTask.dispose();
    if (meterTask != null) meterTask.dispose();
    if (objectName != null) try {
      ManagementFactory.getPlatformMBeanServer().unregisterMBean(objectName);
    } catch (Exception e) {
      log.warn("Facility MBean unregister failed", e);
    }
    objectName = null;
  }

  public boolean isRunning() {
    return running;
  }

  public boolean isPolling() {
    return polling.get() || refreshingSubscriptions.get() || planning.get() || evaluatingRules.get();
  }

  public long getLastCompletedTime() {
    return completed;
  }

  public long getFailureCount() {
    return failures.get();
  }

  public long getSyncCount() {
    return synced.get();
  }

  public long getCollectionCount() {
    return telemetryReports.collectedCount();
  }

  public int getActiveSubscriptions() { return telemetryReports.activeSubscriptions(); }

  public boolean isMeterPreparing() { return meterMonths.isRunning(); }
  public long getMeterLastCompletedTime() { return meterMonths.getCompleted(); }
  public long getMeterPreparedCount() { return meterMonths.getPrepared(); }
  public long getMeterFailureCount() { return meterMonths.getFailures(); }
  public String getMeterLastError() { return meterMonths.getLastError(); }
}
