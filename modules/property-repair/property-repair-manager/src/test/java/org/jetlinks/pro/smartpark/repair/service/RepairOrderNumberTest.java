package org.jetlinks.pro.smartpark.repair.service;

import io.r2dbc.spi.ConnectionFactories;
import org.hswebframework.ezorm.rdb.executor.SqlRequests;
import org.hswebframework.ezorm.rdb.metadata.RDBDatabaseMetadata;
import org.hswebframework.ezorm.rdb.operator.DefaultDatabaseOperator;
import org.hswebframework.ezorm.rdb.supports.postgres.PostgresqlDialect;
import org.hswebframework.ezorm.rdb.supports.postgres.PostgresqlSchemaMetadata;
import org.hswebframework.web.crud.configuration.EasyormProperties;
import org.hswebframework.web.crud.sql.DefaultR2dbcExecutor;
import org.jetlinks.pro.smartpark.repair.entity.RepairOrderEntity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Testcontainers(disabledWithoutDocker = true)
class RepairOrderNumberTest {
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final long BEFORE_MIDNIGHT = Instant.parse("2026-12-17T15:59:59Z").toEpochMilli();

    @Container
    private static final GenericContainer<?> POSTGRES = new GenericContainer<>("postgres:16-alpine")
        .withEnv("POSTGRES_PASSWORD", "repair-test")
        .withExposedPorts(5432);

    private static DefaultDatabaseOperator database;
    private static RepairCreationService creation;
    private static TransactionalOperator transaction;

    @BeforeAll
    static void connect() {
        var connections = ConnectionFactories.get("r2dbc:postgresql://postgres:repair-test@"
            + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/postgres");
        var metadata = new RDBDatabaseMetadata(new PostgresqlDialect());
        var schema = new PostgresqlSchemaMetadata("public");
        metadata.addSchema(schema);
        metadata.setCurrentSchema(schema);
        var executor = new DefaultR2dbcExecutor();
        executor.setDefaultFactory(connections);
        executor.setBindSymbol(EasyormProperties.DialectEnum.postgres.getBindSymbol());
        executor.setBindCustomSymbol(true);
        metadata.addFeature(executor);
        database = DefaultDatabaseOperator.of(metadata);
        transaction = TransactionalOperator.create(new R2dbcTransactionManager(connections));
        creation = new RepairCreationService(null, null, null, database);
        database.sql().reactive().update(SqlRequests.of("""
            create table sp_repair_order (
                application_id varchar(64), business_project_id varchar(64),
                create_time bigint, number varchar(64)
            )
            """)).block(WAIT);
    }

    @Test
    void countsOnlyNewNumbersForTheSameApplicationProjectAndShanghaiDate() {
        var order = order("app", "first-project", BEFORE_MIDNIGHT);
        insert(order, "BS-261217235959-00000000").block(WAIT);
        assertEquals("BS-20261217-001", transaction.transactional(issue(order)).block(WAIT));
        assertEquals("BS-20261217-002", transaction.transactional(issue(order)).block(WAIT));

        insert(order, "BS-20261217-999").block(WAIT);
        assertEquals("BS-20261217-1000", transaction.transactional(issue(order)).block(WAIT));
        assertEquals("BS-20261217-1001", transaction.transactional(issue(order)).block(WAIT));

        var otherProject = order("app", "second-project", BEFORE_MIDNIGHT);
        var otherApp = order("second-app", "first-project", BEFORE_MIDNIGHT);
        var nextDay = order("app", "first-project", BEFORE_MIDNIGHT + 1000);
        assertEquals("BS-20261217-001", transaction.transactional(issue(otherProject)).block(WAIT));
        assertEquals("BS-20261217-001", transaction.transactional(issue(otherApp)).block(WAIT));
        assertEquals("BS-20261218-001", transaction.transactional(issue(nextDay)).block(WAIT));
    }

    @Test
    void concurrentTransactionsIssueDistinctNumbersAndRollbackDoesNotConsumeOne() {
        var order = order("app", "concurrent-project", BEFORE_MIDNIGHT);
        var failure = new IllegalStateException("abort after insert");
        StepVerifier.create(transaction.transactional(issue(order).then(Mono.error(failure))))
            .expectErrorMatches(error -> error == failure)
            .verify(WAIT);

        var numbers = Flux.range(1, 12)
            .flatMap(ignored -> transaction.transactional(issue(order)), 6)
            .sort()
            .collectList()
            .block(WAIT);
        assertEquals(IntStream.rangeClosed(1, 12)
            .mapToObj(number -> String.format(Locale.ROOT, "BS-20261217-%03d", number))
            .toList(), numbers);
    }

    private static RepairOrderEntity order(String application, String project, long time) {
        var order = new RepairOrderEntity();
        order.setApplicationId(application);
        order.setBusinessProjectId(project);
        order.setCreateTime(time);
        return order;
    }

    private static Mono<String> issue(RepairOrderEntity order) {
        return Mono.defer(() -> creation.nextNumber(order).flatMap(number -> insert(order, number).thenReturn(number)));
    }

    private static Mono<Integer> insert(RepairOrderEntity order, String number) {
        return database.sql().reactive().update(SqlRequests.of("""
            insert into sp_repair_order (application_id, business_project_id, create_time, number)
            values (?, ?, ?, ?)
            """, order.getApplicationId(), order.getBusinessProjectId(), order.getCreateTime(), number));
    }
}
