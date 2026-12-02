package org.jetlinks.pro.property.facility.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.*;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.jetlinks.pro.property.facility.entity.*;
import org.hswebframework.ezorm.rdb.mapping.ReactiveQuery;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.*;
import reactor.test.StepVerifier;

/** 后台流式扫描跨应用配置；单条失败不能截断后续订阅更新及规则评估。 */
class FacilityJobsTest {

  static class RulesFixture {
    final JobStore jobs = mock(JobStore.class);
    final PlanStore plans = mock(PlanStore.class);
    final MappingStore mappings = mock(MappingStore.class);
    final RuleStore rules = mock(RuleStore.class);
    final FacilityExecution execution = mock(FacilityExecution.class);
    final FacilityTelemetryReports reports = mock(FacilityTelemetryReports.class);
    final FacilityAlerts alerts = mock(FacilityAlerts.class);
    final FacilityNotifications notifications = mock(FacilityNotifications.class);
    final FacilityTaskMessages messages = mock(FacilityTaskMessages.class);
    final FacilityMeterMonths months = mock(FacilityMeterMonths.class);
    final FacilityJobs polling;
    final RuleEntity rule = new RuleEntity();
    final ReactiveQuery<RuleEntity> ruleQuery = mock(ReactiveQuery.class, RETURNS_SELF);

    RulesFixture() {
      ReactiveQuery<JobEntity> jobQuery = mock(ReactiveQuery.class, RETURNS_SELF);
      ReactiveQuery<FacilityPlanEntity> planQuery = mock(ReactiveQuery.class, RETURNS_SELF);
      ReactiveQuery<MappingEntity> mappingQuery = mock(ReactiveQuery.class, RETURNS_SELF);
      when(jobs.createQuery()).thenReturn(jobQuery); when(jobQuery.fetch()).thenReturn(Flux.empty());
      when(plans.createQuery()).thenReturn(planQuery); when(planQuery.fetch()).thenReturn(Flux.empty());
      when(mappings.createQuery()).thenReturn(mappingQuery);
      var mapping = new MappingEntity(); mapping.setId("slow-mapping");
      when(mappingQuery.fetch()).thenReturn(Flux.just(mapping));
      rule.setId("business-rule"); rule.setRuleType("plan");
      when(rules.createQuery()).thenReturn(ruleQuery); when(ruleQuery.fetch()).thenReturn(Flux.just(rule));
      when(execution.asOwner(any(), any())).thenAnswer(call -> {
        Supplier<Mono<?>> work = call.getArgument(1); return Mono.defer(work);
      });
      when(reports.isRealtimeAvailable()).thenReturn(true);
      when(reports.refresh(any())).thenReturn(Mono.never());
      when(alerts.evaluate(any())).thenReturn(Mono.empty());
      when(notifications.poll()).thenReturn(Mono.empty());
      when(messages.poll()).thenReturn(Mono.empty()); when(months.poll()).thenReturn(Mono.empty());
      polling = new FacilityJobs(jobs, plans, mappings, rules, execution, mock(FacilitySync.class),
        mock(FacilityPlans.class), reports,
        alerts, notifications, messages, months);
    }
  }

  @Test void slowSubscriptionRefreshDoesNotBlockRulesOrNotifications() {
    var fixture = new RulesFixture();
    var running = fixture.polling.poll().subscribe();
    try {
      verify(fixture.reports).refresh(any());
      verify(fixture.alerts).evaluate(fixture.rule);
      verify(fixture.ruleQuery).and("ruleType", "plan");
      verify(fixture.notifications).poll();
      StepVerifier.create(fixture.polling.pollRules()).verifyComplete();
      verify(fixture.alerts, times(2)).evaluate(fixture.rule);
      verify(fixture.notifications, times(2)).poll();
      assertTrue(fixture.polling.isPolling());
    } finally { running.dispose(); }
    assertFalse(fixture.polling.isPolling());
  }

  @Test void rulePollRejectsReentryAndCancellationReleasesTheGate() {
    var fixture = new RulesFixture();
    when(fixture.alerts.evaluate(any())).thenReturn(Mono.never());
    var running = fixture.polling.pollRules().subscribe();
    assertTrue(fixture.polling.isPolling());
    StepVerifier.create(fixture.polling.pollRules()).verifyComplete();
    verify(fixture.alerts, times(1)).evaluate(fixture.rule);
    running.dispose();
    assertFalse(fixture.polling.isPolling());
    when(fixture.alerts.evaluate(any())).thenReturn(Mono.empty());
    StepVerifier.create(fixture.polling.pollRules()).verifyComplete();
    verify(fixture.alerts, times(2)).evaluate(fixture.rule);
    assertFalse(fixture.polling.isPolling());
  }

  @Test void lifecycleSchedulesRulesIndependentlyAndStopCancelsInFlightEvaluation() {
    var fixture = new RulesFixture();
    var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
    when(fixture.alerts.evaluate(any())).thenReturn(Mono.<Void>never().doOnCancel(() -> cancelled.set(true)));
    var scheduler = mock(org.jetlinks.pro.plugin.context.ClusterPluginScheduler.class);
    var subscriptions = new ArrayList<reactor.core.Disposable>();
    when(scheduler.interval(anyString(), any(), any(java.time.Duration.class), eq(true))).thenAnswer(call -> {
      Mono<Void> operation = call.getArgument(1);
      var subscription = operation.subscribe(); subscriptions.add(subscription); return subscription;
    });
    org.springframework.test.util.ReflectionTestUtils.setField(fixture.polling, "scheduler", scheduler);
    fixture.polling.start();
    try {
      verify(scheduler).interval(eq("facility-rule-jobs"), any(), eq(java.time.Duration.ofSeconds(30)), eq(true));
      verify(scheduler).interval(eq("facility-jobs"), any(), eq(java.time.Duration.ofSeconds(30)), eq(true));
      verify(scheduler).interval(eq("facility-energy-report-subscriptions"), any(), eq(java.time.Duration.ofMinutes(5)), eq(true));
      verify(scheduler, never()).interval(eq("facility-energy-collection"), any(), any(java.time.Duration.class), anyBoolean());
      verify(fixture.alerts).evaluate(fixture.rule);
      assertTrue(fixture.polling.isRunning()); assertTrue(fixture.polling.isPolling());
    } finally { fixture.polling.stop(); }
    assertTrue(cancelled.get()); assertTrue(subscriptions.stream().allMatch(reactor.core.Disposable::isDisposed));
    assertFalse(fixture.polling.isRunning()); assertFalse(fixture.polling.isPolling());
    when(fixture.alerts.evaluate(any())).thenReturn(Mono.empty());
    StepVerifier.create(fixture.polling.pollRules()).verifyComplete();
    verify(fixture.alerts, times(2)).evaluate(fixture.rule);
  }

  @Test
  void allMappingsAndRulesBeyondFirstThousandAreProcessed() {
    var jobs = mock(JobStore.class, RETURNS_DEEP_STUBS);
    var plans = mock(PlanStore.class, RETURNS_DEEP_STUBS);
    var mappings = mock(MappingStore.class, RETURNS_DEEP_STUBS);
    var rules = mock(RuleStore.class, RETURNS_DEEP_STUBS);
    var execution = mock(FacilityExecution.class);
    var reports = mock(FacilityTelemetryReports.class);
    var alerts = mock(FacilityAlerts.class);
    var notifications = mock(FacilityNotifications.class);
    ReactiveQuery<JobEntity> jobQuery = mock(ReactiveQuery.class, RETURNS_SELF);
    ReactiveQuery<FacilityPlanEntity> planQuery = mock(ReactiveQuery.class, RETURNS_SELF);
    ReactiveQuery<MappingEntity> mappingQuery = mock(ReactiveQuery.class, RETURNS_SELF);
    ReactiveQuery<RuleEntity> ruleQuery = mock(ReactiveQuery.class, RETURNS_SELF);
    when(jobs.createQuery()).thenReturn(jobQuery);
    when(plans.createQuery()).thenReturn(planQuery);
    when(mappings.createQuery()).thenReturn(mappingQuery);
    when(rules.createQuery()).thenReturn(ruleQuery);
    when(jobQuery.fetch()).thenReturn(Flux.empty());
    when(planQuery.fetch()).thenReturn(Flux.empty());
    var mappingRows = IntStream.range(0, 1004).mapToObj(i -> {
      var row = new MappingEntity();
      row.setId("mapping-" + i);
      row.setApplicationId(i < 4 ? "existing-app" : "capacity-app");
      row.setEnabled(true);
      row.setDeleted(false);
      return row;
    }).toList();
    var ruleRows = IntStream.range(0, 1004).mapToObj(i -> {
      var row = new RuleEntity();
      row.setId("rule-" + i);
      row.setEnabled(true);
      row.setDeleted(false);
      return row;
    }).toList();
    when(mappingQuery.fetch())
      .thenReturn(Flux.fromIterable(mappingRows));
    when(ruleQuery.fetch())
      .thenReturn(Flux.fromIterable(ruleRows));
    when(execution.asOwner(any(), any())).thenAnswer(call -> {
      Supplier<Mono<?>> work = call.getArgument(1);
      return work.get();
    });
    when(reports.isRealtimeAvailable()).thenReturn(true);
    when(reports.refresh(any())).thenReturn(Mono.just(true));
    when(reports.refresh(mappingRows.get(2))).thenReturn(Mono.just(false));
    when(reports.refresh(mappingRows.get(1))).thenReturn(Mono.error(new IllegalStateException("test failure")));
    when(alerts.evaluate(any())).thenReturn(Mono.empty());
    when(notifications.poll()).thenReturn(Mono.empty());
    var polling = new FacilityJobs(jobs, plans, mappings, rules, execution,
      mock(FacilitySync.class), mock(FacilityPlans.class), reports,
      alerts, notifications, mock(FacilityTaskMessages.class, invocation -> Mono.empty()), mock(FacilityMeterMonths.class));

    StepVerifier.create(polling.poll()).verifyComplete();
    verify(reports, times(1004)).refresh(any());
    verify(alerts, times(1004)).evaluate(any());
    verify(execution, times(2008)).asOwner(any(), any());
    assertEquals(1, polling.getFailureCount());
    verify(reports).reconcile(argThat(ids -> ids.size() == 1002
      && ids.contains("mapping-1003") && !ids.contains("mapping-1") && !ids.contains("mapping-2")));
    assertFalse(polling.isPolling());
  }
  @Test
  void slowSubscriptionRefreshDoesNotBlockLaterPlanPolls() {
    var jobs = mock(JobStore.class, RETURNS_DEEP_STUBS);
    var plans = mock(PlanStore.class, RETURNS_DEEP_STUBS);
    var mappings = mock(MappingStore.class, RETURNS_DEEP_STUBS);
    var rules = mock(RuleStore.class, RETURNS_DEEP_STUBS);
    var execution = mock(FacilityExecution.class);
    var manager = mock(FacilityPlans.class);
    var reports = mock(FacilityTelemetryReports.class);
    var notifications = mock(FacilityNotifications.class);
    ReactiveQuery<JobEntity> jobQuery = mock(ReactiveQuery.class, RETURNS_SELF);
    ReactiveQuery<FacilityPlanEntity> planQuery = mock(ReactiveQuery.class, RETURNS_SELF);
    ReactiveQuery<MappingEntity> mappingQuery = mock(ReactiveQuery.class, RETURNS_SELF);
    ReactiveQuery<RuleEntity> ruleQuery = mock(ReactiveQuery.class, RETURNS_SELF);
    when(rules.createQuery()).thenReturn(ruleQuery);
    when(ruleQuery.fetch()).thenReturn(Flux.empty());
    when(jobs.createQuery()).thenReturn(jobQuery);
    when(plans.createQuery()).thenReturn(planQuery);
    when(mappings.createQuery()).thenReturn(mappingQuery);
    when(jobQuery.fetch()).thenReturn(Flux.empty());
    var plan = new FacilityPlanEntity(); plan.setId("due-plan");
    when(planQuery.fetch()).thenReturn(Flux.just(plan));
    var mapping = new MappingEntity(); mapping.setId("slow-mapping");
    when(mappingQuery.fetch()).thenReturn(Flux.just(mapping));
    when(execution.asOwner(any(), any())).thenAnswer(call -> {
      Supplier<Mono<?>> work = call.getArgument(1); return work.get();
    });
    when(manager.generate("due-plan")).thenReturn(Mono.just(List.of()));
    when(reports.isRealtimeAvailable()).thenReturn(true);
    when(reports.refresh(any())).thenReturn(Mono.never());
    when(notifications.poll()).thenReturn(Mono.empty());
    var polling = new FacilityJobs(jobs, plans, mappings, rules, execution,
      mock(FacilitySync.class), manager, reports,
      mock(FacilityAlerts.class), notifications, mock(FacilityTaskMessages.class, invocation -> Mono.empty()), mock(FacilityMeterMonths.class));
    var running = polling.poll().subscribe();
    try {
      verify(reports).refresh(any());
      assertTrue(polling.isPolling());
      StepVerifier.create(polling.pollPlans()).verifyComplete();
      verify(manager, times(2)).generate("due-plan");
    } finally { running.dispose(); }
    assertFalse(polling.isPolling());
  }

}
