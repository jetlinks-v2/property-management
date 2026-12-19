package org.jetlinks.pro.smartpark.repair.service;

import io.r2dbc.h2.CloseableConnectionFactory;
import io.r2dbc.h2.H2ConnectionFactory;
import io.r2dbc.spi.Connection;
import org.hswebframework.ezorm.rdb.mapping.jpa.JpaEntityTableMetadataParser;
import org.hswebframework.ezorm.rdb.metadata.RDBDatabaseMetadata;
import org.hswebframework.ezorm.rdb.metadata.RDBSchemaMetadata;
import org.hswebframework.ezorm.rdb.operator.DefaultDatabaseOperator;
import org.hswebframework.ezorm.rdb.supports.h2.H2Dialect;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.simple.SimpleUser;
import org.hswebframework.web.crud.query.DefaultQueryHelper;
import org.hswebframework.web.crud.sql.DefaultR2dbcExecutor;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.impl.CreatorAssetsHolder;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.property.service.TenantAssetScope;
import org.jetlinks.pro.smartpark.repair.entity.RepairOrderEntity;
import org.jetlinks.pro.smartpark.repair.web.RepairOrderController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepairOperationsTest {
    private static final Duration WAIT = Duration.ofSeconds(10);
    // 周三，七日窗口跨月，本周从 3 月 30 日开始。
    private static final long NOW = time("2026-04-01T12:00");
    private final RepairDirectory directory = mock(RepairDirectory.class);
    private final CloseableConnectionFactory connections = H2ConnectionFactory.inMemory("repairs-" + UUID.randomUUID());
    private final DatabaseClient db = DatabaseClient.create(connections);
    private Connection keepAlive;
    private RepairOperationsService service;

    @BeforeEach
    void setup() {
        keepAlive = Mono.from(connections.create()).block(WAIT);
        var metadata = new RDBDatabaseMetadata(new H2Dialect());
        var schema = new RDBSchemaMetadata("PUBLIC");
        metadata.addSchema(schema);
        metadata.setCurrentSchema(schema);
        var executor = new DefaultR2dbcExecutor();
        executor.setDefaultFactory(connections);
        metadata.addFeature(executor);
        var operator = DefaultDatabaseOperator.of(metadata);
        var parser = new JpaEntityTableMetadataParser();
        parser.setDatabaseMetadata(metadata);
        var table = parser.parseTableMetadata(RepairOrderEntity.class).orElseThrow();
        operator.ddl().createOrAlter(table).commit().reactive().block(WAIT);
        service = new RepairOperationsService(directory, new DefaultQueryHelper(operator));
        when(directory.projects()).thenReturn(Flux.just(project("a"), project("b"), project("empty")));
    }

    @AfterEach
    void close() {
        if (keepAlive != null) Mono.from(keepAlive.close()).block(WAIT);
        connections.close().block(WAIT);
    }

    static PropertyOrganizationInfo project(String id) {
        var project = new PropertyOrganizationInfo();
        project.setId(id);
        project.setName("小区" + id);
        return project;
    }

    private static long time(String iso) {
        return LocalDateTime.parse(iso).atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
    }

    private void order(String id, String project, int status, long created, Long finished, Long deadline,
                       boolean timedOut, Integer stars) {
        var insert = db.sql("""
            insert into sp_repair_order (id, application_id, organization_id, business_project_id, status,
                create_time, finish_time, finish_deadline, timed_out, owner_evaluated, owner_satisfaction)
            values (:id, 'app', 'org', :project, :status, :created, :finished, :deadline, :late, :evaluated, :stars)
            """).bind("id", id).bind("project", project).bind("status", status).bind("created", created)
            .bind("late", timedOut).bind("evaluated", stars != null);
        insert = finished == null ? insert.bindNull("finished", Long.class) : insert.bind("finished", finished);
        insert = deadline == null ? insert.bindNull("deadline", Long.class) : insert.bind("deadline", deadline);
        insert = stars == null ? insert.bindNull("stars", Integer.class) : insert.bind("stars", stars);
        insert.then().block(WAIT);
    }

    private RepairOperations report(String period, String... projects) {
        var scope = QueryParamEntity.newQuery().where("applicationId", "app").and("organizationId", "org")
            .not("id", "forbidden").getParam();
        return service.report(scope, new RepairOperations.Request(period, List.of(projects)), NOW).block(WAIT);
    }

    @Test
    void snapshotUsesCurrentDeadlineAndAllAuthorizedProjectsEvenWithNoRecentOrders() {
        long old = time("2026-02-01T00:00");
        order("undispatched", "a", 0, old, null, null, false, null);
        order("waiting", "b", 6, old, null, null, false, null);
        order("follow", "a", 7, old, null, null, false, null);
        order("just-late", "a", 1, old, null, NOW - 1, false, null);
        order("late", "b", 1, old, null, NOW - 5, true, null);
        order("extended", "a", 1, old, null, NOW + 1, true, null);
        order("boundary", "a", 1, old, null, NOW, false, null);
        order("no-deadline", "b", 1, old, null, null, true, null);
        order("finished", "a", 5, old, NOW - 1, NOW - 10, true, null);
        order("forbidden", "a", 1, old, null, NOW - 1, true, null);
        order("invisible", "x", 1, old, null, NOW - 1, true, null);
        db.sql("""
            insert into sp_repair_order (id, application_id, organization_id, business_project_id, status, create_time)
            values ('other-app', 'other', 'org', 'a', 0, :now), ('other-org', 'app', 'other', 'a', 0, :now)
            """).bind("now", NOW).then().block(WAIT);

        var result = report("day");
        assertEquals(2, result.summary().timeout());
        assertEquals(2, result.summary().pending());
        assertEquals(0, result.summary().created());
        assertNull(result.summary().completionRate());
        assertNull(result.summary().positiveRate());
        assertEquals(List.of(new RepairOperations.Project("a", "小区a", 1, 1),
            new RepairOperations.Project("b", "小区b", 1, 1),
            new RepairOperations.Project("empty", "小区empty", 0, 0)), result.projects());
        assertEquals(result.projects(), report("month").projects());
        assertEquals(1, report("week", "b", "x", "b").summary().timeout());
        assertTrue(report("day", "x").projects().isEmpty());
    }

    @Test
    void endpointIntersectsApplicationAssetTenantAndProjectScopes() {
        db.sql("""
            insert into sp_repair_order (id, application_id, organization_id, business_project_id, status, creator_id)
            values ('visible', 'app', 'org', 'a', 0, 'me'),
                   ('other-app', 'other', 'org', 'a', 0, 'me'),
                   ('other-reader', 'app', 'org', 'a', 0, 'them'),
                   ('other-org', 'app', 'other', 'a', 0, 'me'),
                   ('unselected', 'app', 'org', 'b', 0, 'me'),
                   ('invisible', 'app', 'org', 'x', 0, 'me')
            """).then().block(WAIT);
        var contexts = mock(RepairContextProvider.class);
        when(contexts.current()).thenReturn(Mono.just(new RepairContext("tenant", "app", "me", "员工")));
        var tenants = mock(TenantAssetScope.class);
        when(tenants.injectQuery(any(), any(), eq("id"))).thenAnswer(call -> {
            QueryParamEntity query = call.getArgument(0);
            return Mono.just(query.toNestQuery().and("organizationId", "org").getParam());
        });
        var controller = new RepairOrderController(contexts, tenants, null, null, null, service, null, null, null,
            new RepairRelatedQuery(), new RepairTaskQuery(directory));
        var user = new SimpleUser();
        user.setId("me");
        var holder = new CreatorAssetsHolder(user, null);
        // 内存库不装配平台资产维度表，使用框架的创建人字段直连模式验证工单权限。
        var client = WebTestClient.bindToController(controller)
            .webFilter((exchange, chain) -> chain.filter(exchange)
                .contextWrite(CreatorAssetsHolder.createDirectContext("creatorId").put(AssetsHolder.class, holder)))
            .build();
        client.post().uri("/repair/orders/_operations").contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""
                {"period":"week","projectIds":["a","x"]}
                """)
            .exchange().expectStatus().isOk().expectBody()
            .jsonPath("$.period").isEqualTo("week")
            .jsonPath("$.summary.pending").isEqualTo(1)
            .jsonPath("$.projects.length()").isEqualTo(1)
            .jsonPath("$.projects[0].projectId").isEqualTo("a")
            .jsonPath("$.trend.length()").isEqualTo(7);
    }

    @Test
    void completionUsesFinishDayWhileRatesUseCreationCohortAndGlobalDenominators() {
        long midnight = time("2026-04-01T00:00");
        long monday = time("2026-03-30T00:00");
        long first = time("2026-03-26T00:00");
        order("carry", "a", 5, first - 1, midnight, null, false, 5);
        order("first", "a", 8, first, first, null, false, 5);
        order("previous", "a", 5, monday - 1, midnight - 1, null, false, 4);
        order("monday", "a", 9, monday, NOW, null, false, 3);
        order("abandoned", "a", 3, midnight, NOW, null, false, null);
        order("today", "a", 5, midnight, NOW, null, false, 4);
        order("rework", "b", 1, NOW - 2, null, NOW + 1000, true, null);
        order("bad", "b", 8, NOW - 1, NOW, null, false, 3);
        order("future", "b", 5, NOW + 1, NOW + 2, null, false, null);

        var day = report("day");
        assertEquals(new RepairOperations.Summary(4, 0, 0, 2, 1, 2, 1,
            new BigDecimal("66.67"), new BigDecimal("50.00")), day.summary());
        assertEquals(7, day.trend().size());
        assertEquals(new RepairOperations.Day("2026-03-26", 1, 1), day.trend().get(0));
        assertEquals(new RepairOperations.Day("2026-03-27", 0, 0), day.trend().get(1));
        assertEquals(new RepairOperations.Day("2026-03-31", 0, 1), day.trend().get(5));
        assertEquals(new RepairOperations.Day("2026-04-01", 4, 4), day.trend().get(6));
        var week = report("week");
        assertEquals(5, week.summary().created());
        assertEquals(new BigDecimal("75.00"), week.summary().completionRate());
        assertEquals(4, report("month").summary().created());
        assertEquals(day.trend(), week.trend());
        assertEquals(day.trend(), report("month").trend());
    }

    @Test
    void defaultsToTodayAndFailsClosedForAnEmptyOrUnavailableDirectory() {
        when(directory.projects()).thenReturn(Flux.empty());
        var result = service.report(new QueryParamEntity(), null).block(WAIT);
        assertEquals("day", result.period());
        assertTrue(result.projects().isEmpty());
        assertEquals(7, result.trend().size());
        assertTrue(result.trend().stream().allMatch(row -> row.created() == 0 && row.completed() == 0));
        when(directory.projects()).thenReturn(Flux.error(new IllegalStateException("directory unavailable")));
        StepVerifier.create(service.report(new QueryParamEntity(), null)).expectError(IllegalStateException.class).verify(WAIT);
    }

    @Test
    void invalidInputIsRejectedBeforeReadingTheDirectory() {
        for (var request : List.of(new RepairOperations.Request("year", null),
                new RepairOperations.Request("day", List.of(" ")))) {
            StepVerifier.create(service.report(new QueryParamEntity(), request))
                .expectErrorMatches(e -> e instanceof BusinessException bad && bad.getStatus() == 400).verify(WAIT);
        }
        verifyNoInteractions(directory);
    }
}
