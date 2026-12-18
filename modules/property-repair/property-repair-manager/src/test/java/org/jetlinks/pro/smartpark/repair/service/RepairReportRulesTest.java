package org.jetlinks.pro.smartpark.repair.service;

import org.hswebframework.ezorm.rdb.metadata.RDBDatabaseMetadata;
import org.hswebframework.ezorm.rdb.metadata.RDBSchemaMetadata;
import org.hswebframework.ezorm.rdb.metadata.dialect.Dialect;
import org.hswebframework.ezorm.rdb.operator.DefaultDatabaseOperator;
import org.hswebframework.ezorm.rdb.supports.postgres.PostgresqlSchemaMetadata;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.crud.query.DefaultQueryHelper;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.core.io.ClassPathResource;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class RepairReportRulesTest {
 @Test void ordinaryAndPaidHaveDifferentReviewThresholds(){
  RepairReportRow row=new RepairReportRow();row.setTotal(10);row.setNoDistributed(2);row.setAccepted(4);
  row.setCompleted(5);row.setAbandoned(1);row.setOwnerEvaluated(3);row.setOwnerPositive(2);row.setPaidReviews(4);row.setPaidPositive(3);
  assertEquals(new BigDecimal("40.00"),row.getOrderRate());
  assertEquals(new BigDecimal("55.56"),row.getReportCompletionRate());
  assertEquals(new BigDecimal("66.67"),row.getPositiveReviewRate());
  assertEquals(new BigDecimal("75.00"),row.getPaidPositiveRate());
  assertEquals(BigDecimal.ZERO,RepairReportRow.rate(0,0));
 }
 @Test void overdueUsesLocalCalendarDaysWithContiguousBuckets(){
  LocalDate today=LocalDate.of(2026,11,3);ZoneId zone=ZoneId.of("Asia/Shanghai");
  Object[] actual=RepairReportService.overdueBoundaries(today);
  assertEquals(today.minusDays(59).atStartOfDay(zone).toInstant().toEpochMilli(),actual[0]);
  assertEquals(today.minusDays(29).atStartOfDay(zone).toInstant().toEpochMilli(),actual[1]);
  assertEquals(today.minusDays(365).atStartOfDay(zone).toInstant().toEpochMilli(),actual[8]);
 }
 @Test void collectionRateUsesMoneyAndIsUndefinedWithoutFees(){
  RepairReportRow row=new RepairReportRow();
  assertNull(row.getCollectionRate());
  row.setTotalAmount(new BigDecimal("120.00"));
  row.setOutstandingAmount(new BigDecimal("30.00"));
  assertEquals(new BigDecimal("75.00"),row.getCollectionRate());
 }
 @Test void summaryAndExportSqlKeepBoundariesWhenRewrittenForExecution() throws Exception {
  String sql=new ClassPathResource("reports/repair-summary.sql").getContentAsString(StandardCharsets.UTF_8);
  var metadata=new RDBDatabaseMetadata(Dialect.POSTGRES);
  var schema=new PostgresqlSchemaMetadata("public");
  metadata.addSchema(schema);
  metadata.setCurrentSchema(schema);
  addTable(schema,"sp_repair_order","id","business_project_id","accept_time","create_time");
  addTable(schema,"sp_repair_process","order_id","create_time","action");
  var helper=new DefaultQueryHelper(DefaultDatabaseOperator.of(metadata));
  var scoped=new QueryParamEntity();
  scoped.setPaging(false);
  var boundaries=RepairReportService.overdueBoundaries(LocalDate.of(2026,12,17));
  var summary=helper.analysis(sql).refactor(scoped,boundaries);
  assertArrayEquals(boundaries,summary.getParameters());
  String exportSql=sql.replace("/* export-order-ids */","json_agg(id)::text as \"orderIdsJson\",");
  var export=helper.analysis(exportSql).refactor(scoped,boundaries);
  assertArrayEquals(boundaries,export.getParameters());
  assertTrue(export.getSql().contains("\"orderIdsJson\""));
 }
 private static void addTable(RDBSchemaMetadata schema,String name,String... columns) {
  var table=schema.newTable(name);
  schema.addTable(table);
  for(String nameOfColumn:columns) {
   var column=table.newColumn();
   column.setName(nameOfColumn);
   column.setJdbcType(java.sql.JDBCType.VARCHAR,String.class);
   table.addColumn(column);
  }
 }
 @Test void csvEscapesQuotesNewlinesAndSpreadsheetFormulas(){
  assertEquals("\"a,\"\"b\"\"\n第二行\"",RepairCsv.cell("a,\"b\"\n第二行"));
  assertEquals("\"'=1+1\"",RepairCsv.cell("=1+1"));
  assertEquals("\"-1.25\"",RepairCsv.cell(new BigDecimal("-1.25")));
  assertEquals("\"'@SUM(A1)\"",RepairCsv.cell("@SUM(A1)"));
 }

    @Test void groupRatesRespectDiscardAndDeadlineDenominators() {
        var row=new RepairReportRow();row.setTotal(5);row.setAbandoned(1);row.setCompleted(3);
        assertEquals("75.00",row.getGroupRate().toPlainString());assertEquals("60.00",row.getHandlerRate().toPlainString());
        assertNull(row.getOnTimeRate());row.setWithDeadline(2);row.setTimelyCompleted(1);
        assertEquals("50.00",row.getOnTimeRate().toPlainString());
        row.setAbandoned(5);row.setCompleted(0);assertNull(row.getGroupRate());
    }
}
