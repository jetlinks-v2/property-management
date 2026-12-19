package org.jetlinks.pro.smartpark.repair.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.defaults.record.Record;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.crud.query.QueryHelper;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 使用已注入工单权限的查询与物业可见项目的交集，单次聚合保证总数、排行和趋势来自同一快照。 */
@Service
@RequiredArgsConstructor
public class RepairOperationsService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int DAYS = 7;
    private static final String PENDING = "status in (0,6)";
    private static final String TIMEOUT = "status=1 and finish_time is null and finish_deadline < ?";
    private static final String CREATED = "create_time between ? and ?";
    private final RepairDirectory directory;
    private final QueryHelper helper;

    public Mono<RepairOperations> report(QueryParamEntity scoped, RepairOperations.Request request) {
        return Mono.defer(() -> report(scoped, request, System.currentTimeMillis()));
    }

    Mono<RepairOperations> report(QueryParamEntity scoped, RepairOperations.Request request, long now) {
        String period = request == null || request.period() == null ? "day" : request.period();
        LocalDate today = Instant.ofEpochMilli(now).atZone(ZONE).toLocalDate();
        LocalDate start = switch (period) {
            case "day" -> today;
            case "week" -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case "month" -> today.withDayOfMonth(1);
            default -> throw new BusinessException("error.repair.operations_period_invalid", 400);
        };
        Set<String> requested = request == null || request.projectIds() == null
            ? Set.of() : new HashSet<>(request.projectIds());
        RepairFlowRules.require(requested.stream().allMatch(id -> id != null && !id.isBlank() && id.length() <= 64),
            "operations_project_invalid");
        LocalDate firstDay = today.minusDays(DAYS - 1);
        return directory.projects()
            .filter(project -> requested.isEmpty() || requested.contains(project.getId()))
            .distinct(PropertyOrganizationInfo::getId)
            .collectList()
            .flatMap(projects -> {
                if (projects.isEmpty()) return Mono.just(assemble(period, now, firstDay, projects, Map.of()));
                var query = scoped.clone().toNestQuery()
                    .in("businessProjectId", projects.stream().map(PropertyOrganizationInfo::getId).toList())
                    .getParam();
                query.setPaging(false);
                query.setSorts(List.of());
                return aggregate(query, start, firstDay, now)
                    .map(rows -> assemble(period, now, firstDay, projects, rows));
            });
    }

    private Mono<Map<String, Record>> aggregate(QueryParamEntity query, LocalDate start, LocalDate firstDay, long now) {
        var sql = new StringBuilder("select business_project_id as \"projectId\"");
        var args = new ArrayList<Long>();
        // 存量不受创建日期限制。按最新截止时间判断，避免定时标记滞后或延期后仍保留旧标记。
        addCount(sql, args, "pending", PENDING);
        addCount(sql, args, "timeout", TIMEOUT, now);
        long from = midnight(start);
        addCount(sql, args, "created", CREATED, from, now);
        addCount(sql, args, "abandoned", CREATED + " and status=3", from, now);
        addCount(sql, args, "completed", CREATED + " and status<>3 and finish_time <= ?", from, now, now);
        addCount(sql, args, "reviews", CREATED + " and owner_evaluated=true", from, now);
        addCount(sql, args, "positive", CREATED + " and owner_evaluated=true and owner_satisfaction between 4 and 5", from, now);

        // 两条曲线分别按创建日、完成日统计。只拼接固定的列序号，全部时间通过绑定参数传递。
        for (int i = 0; i < DAYS; i++) {
            long dayStart = midnight(firstDay.plusDays(i));
            long dayEnd = Math.min(now, midnight(firstDay.plusDays(i + 1)) - 1);
            addCount(sql, args, "c" + i, CREATED, dayStart, dayEnd);
            addCount(sql, args, "f" + i, "finish_time between ? and ? and status<>3", dayStart, dayEnd);
        }
        sql.append(" from sp_repair_order where (").append(PENDING).append(" or (").append(TIMEOUT)
           .append(") or create_time >= ? or finish_time >= ?) group by business_project_id");
        args.addAll(List.of(now, Math.min(from, midnight(firstDay)), midnight(firstDay)));
        return helper.select(sql.toString(), args.toArray()).where(query).fetch()
            .collectMap(row -> row.getString("projectId").orElseThrow());
    }

    private static void addCount(StringBuilder sql, List<Long> args, String column, String condition, Long... times) {
        sql.append(", count(case when ").append(condition).append(" then 1 end) as \"").append(column).append('"');
        args.addAll(List.of(times));
    }

    private static long midnight(LocalDate day) {
        return day.atStartOfDay(ZONE).toInstant().toEpochMilli();
    }

    private static RepairOperations assemble(String period, long now, LocalDate firstDay,
                                             List<PropertyOrganizationInfo> projects, Map<String, Record> rows) {
        long pending = 0, timeout = 0, created = 0, abandoned = 0, completed = 0, reviews = 0, positive = 0;
        long[] dailyCreated = new long[DAYS], dailyCompleted = new long[DAYS];
        var byProject = new ArrayList<RepairOperations.Project>(projects.size());
        for (var project : projects) {
            Record row = rows.get(project.getId());
            long open = count(row, "pending"), late = count(row, "timeout");
            byProject.add(new RepairOperations.Project(project.getId(), project.getName(), open, late));
            pending += open;
            timeout += late;
            created += count(row, "created");
            abandoned += count(row, "abandoned");
            completed += count(row, "completed");
            reviews += count(row, "reviews");
            positive += count(row, "positive");
            for (int i = 0; i < DAYS; i++) {
                dailyCreated[i] += count(row, "c" + i);
                dailyCompleted[i] += count(row, "f" + i);
            }
        }
        var summary = new RepairOperations.Summary(created, pending, timeout, completed, abandoned, reviews, positive,
            created == abandoned ? null : RepairReportRow.rate(completed, created - abandoned),
            reviews == 0 ? null : RepairReportRow.rate(positive, reviews));
        var trend = new ArrayList<RepairOperations.Day>(DAYS);
        for (int i = 0; i < DAYS; i++) {
            trend.add(new RepairOperations.Day(firstDay.plusDays(i).toString(), dailyCreated[i], dailyCompleted[i]));
        }
        return new RepairOperations(period, now, summary, byProject, trend);
    }

    private static long count(Record row, String key) {
        return row == null ? 0L : row.get(key).map(value -> ((Number) value).longValue()).orElseThrow();
    }
}
