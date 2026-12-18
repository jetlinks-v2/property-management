package org.jetlinks.pro.property.finance.service;

import lombok.RequiredArgsConstructor;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.report.AnalysisInput;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Mono;

import java.time.*;
import java.util.*;

/** 历史取当时已生效的快照，校验账务连续性；关期、发票占用等非金额版本不影响还原。 */
@Component
@RequiredArgsConstructor
class ReceivableAnalysisSource {
    private final AnalysisSql sql;
    private final ReactiveRepository<ReceivableEntity, String> bills;
    private final ReactiveRepository<ReceivableLogEntity, String> logs;
    private static final String[] COLS = {
        "id",
        "billNo",
            "createTime",
        "projectId",
        "spaceId",
        "fullName",
        "customerId",
        "customerName",
        "subjectId",
        "subjectName",
        "receivableDate",
        "dueDate",
        "calcStartDate",
        "calcEndDate",
        "actualReceivableAmount",
        "paidAmount",
        "feeReductionAmount",
        "accruedLateFeeAmount",
        "lateFeeReductionAmount",
        "deleted",
        "split",
        "reviewState",
        "version"
    };

    Mono<AnalysisSql.Source> prepare(AnalysisInput i, boolean monthly) {
        if (!monthly && i.getEndDate().equals(LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()))
            return sql.source(bills, i, COLS)
                    .map(
                            s ->
                                    s.wrap(
                                            "select"
                                                + " r.*,greatest(\"actualReceivableAmount\"-\"paidAmount\",0)"
                                                + " as debt,\"actualReceivableAmount\" as"
                                                + " net,\"paidAmount\" as paid from ($SOURCE) r"
                                                + " where \"deleted\"=false and"
                                                + " coalesce(\"split\",false)=false and"
                                                + " \"reviewState\"='APPROVED'"));
        return sql.source(bills, i, COLS)
                .flatMap(
                        b ->
                                sql.source(
                                                logs,
                                                i,
                                                "id",
                                                "projectId",
                                                "spaceId",
                                                "receivableId",
                                                "beforeJson",
                                                "afterJson",
                                                "beforeVersion",
                                                "afterVersion",
                                                "createTime",
                                                "operation")
                                        .map(
                                                l ->
                                                        l.wrap(
                                                                "select * from ($SOURCE) journal"
                                                                    + " where \"operation\" not in"
                                                                    + " ('CHANGE_REQUEST','CHANGE_APPROVE','CHANGE_REJECT','IMPORT_STAGE')"))
                                        .flatMap(
                                                l -> {
                                                    long end = atMidnight(LocalDate.parse(i.getEndDate()).plusDays(1));
                                                    long start = monthly ? atMidnight(LocalDate.parse(i.getStartDate())) : end;
                                                    var history = sql.join(historyCheck(), b, l);
                                                    long checkFrom = monthly ? start : 0L;
                                                    return sql.select(
                                                                    history,
                                                                    "select count(*) as missing"
                                                                        + " from ($SOURCE) h where"
                                                                        + " latest is null or"
                                                                        + " bad_start or broken or "
                                                                            + financial("latest")
                                                                            + "<>"
                                                                            + financial(
                                                                                    "to_jsonb(h)"),
                                                                                    checkFrom)
                                                            .single()
                                                            .flatMap(
                                                                    check -> {
                                                                        if (((Number)
                                                                                                check
                                                                                                        .get(
                                                                                                                "missing"))
                                                                                        .longValue()
                                                                                > 0)
                                                                            return Mono.error(
                                                                                    FinanceScope
                                                                                            .error(
                                                                                                    "report_history_missing",
                                                                                                    409));
                                                                        var values =
                                                                                new ArrayList<
                                                                                        Object>();
                                                                        values.addAll(
                                                                                b.parameters());
                                                                        values.addAll(
                                                                                l.parameters());

                                                                        values.add(start);
                                                                        values.add(end);
                                                                        String query =
                                                                                "with b as ("
                                                                                        + b.sql()
                                                                                        + "), l as"
                                                                                        + " ("
                                                                                        + l.sql()
                                                                                        + "), dates"
                                                                                        + " as(select"
                                                                                        + " cast(?"
                                                                                        + " as bigint)"
                                                                                        + " as start,"
                                                                                        + " cast(?"
                                                                                        + " as bigint)"
                                                                                        + " as finish),"
                                                                                                + " snapshots as materialized ("
                                                                                                + " select b.*, coalesce(o.data, '{}'::jsonb) as o,"
                                                                                                + " coalesce(c.data, '{}'::jsonb) as c from b"
                                                                                                + snapshotJoin("o", "start")
                                                                                                + snapshotJoin("c", "finish")
                                                                                                + ")"
                                                                                        + " select"
                                                                                        + " s.\"id\",s.\"projectId\",s.\"spaceId\","
                                                                                        + metadata()
                                                                                        + ", "
                                                                                        + amount(
                                                                                                "c",
                                                                                                "actualReceivableAmount")
                                                                                        + " as net,"
                                                                                        + amount(
                                                                                                "c",
                                                                                                "paidAmount")
                                                                                        + " as paid,"
                                                                                        + " greatest("
                                                                                        + amount(
                                                                                                "c",
                                                                                                "actualReceivableAmount")
                                                                                        + "-"
                                                                                        + amount(
                                                                                                "c",
                                                                                                "paidAmount")
                                                                                        + ",0) as"
                                                                                        + " debt,"
                                                                                        + " greatest("
                                                                                        + amount(
                                                                                                "o",
                                                                                                "actualReceivableAmount")
                                                                                        + "-"
                                                                                        + amount(
                                                                                                "o",
                                                                                                "paidAmount")
                                                                                        + ",0) as"
                                                                                        + " opening,"
                                                                                        + " ("
                                                                                        + amount(
                                                                                                "c",
                                                                                                "actualReceivableAmount")
                                                                                        + "-"
                                                                                        + amount(
                                                                                                "o",
                                                                                                "actualReceivableAmount")
                                                                                        + ") as accrual,"
                                                                                        + " ("
                                                                                        + amount(
                                                                                                "c",
                                                                                                "paidAmount")
                                                                                        + "-"
                                                                                        + amount(
                                                                                                "o",
                                                                                                "paidAmount")
                                                                                        + ") as settled"
                                                                                        + " from"
                                                                                        + " snapshots"
                                                                                        + " s where"
                                                                                        + " c<>'{}'::jsonb"
                                                                                        + " or o<>'{}'::jsonb";
                                                                        return Mono.just(
                                                                                new AnalysisSql
                                                                                        .Source(
                                                                                        query,
                                                                                        values));
                                                                    });
                                                }));
    }

    private static long atMidnight(LocalDate date) {
        return date.atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
    }

    // 月报以期初快照为起点。已有期初快照时，更早的缺口不影响本期变动。
    private static String historyCheck() {
        return """
                with b as ($0), l as ($1), boundary as (select cast(? as bigint) as cutoff), ordered as (
                    select "projectId", "receivableId", "createTime",
                           "beforeJson"::jsonb as before_state, "afterJson"::jsonb as after_state,
                           lag("afterJson"::jsonb) over versions as previous,
                           row_number() over versions as seq,
                           count(*) over (partition by "projectId", "receivableId") as size
                    from l
                    window versions as (partition by "projectId", "receivableId"
                                        order by "afterVersion", "createTime", "id")
                ), checks as (
                    select "projectId", "receivableId",
                           bool_or(before_state <> '{}'::jsonb) filter (where seq = 1) as existing,
                           bool_or("createTime" < cutoff) as has_opening,
                           bool_or(("createTime" >= cutoff) and previous is not null and %s <> %s) as broken,
                           (array_agg(after_state) filter (where seq = size))[1] as latest
                    from ordered cross join boundary group by "projectId", "receivableId"
                )
                select b.*, checks.latest, checks.broken,
                       (checks.existing and (cutoff = 0 or (not checks.has_opening
                        and (b."createTime" is null or b."createTime" < cutoff)))) as bad_start
                from b cross join boundary left join checks on checks."projectId" = b."projectId"
                     and checks."receivableId" = b."id"
                """.formatted(financial("before_state"), financial("previous"));
    }

    private static String snapshotJoin(String alias, String cutoff) {
        return """
                 left join (
                     select distinct on ("projectId", "receivableId")
                            "projectId", "receivableId", "afterJson"::jsonb as data
                     from l cross join dates where "createTime" < dates.%s
                     order by "projectId", "receivableId", "afterVersion" desc, "createTime" desc, "id" desc
                 ) %s on %s."projectId" = b."projectId" and %s."receivableId" = b."id"
                """.formatted(cutoff, alias, alias, alias);
    }

    private static String financial(String snapshot) {
        return "jsonb_build_array(coalesce(("
                + snapshot
                + "->>'actualReceivableAmount')::numeric,0),coalesce(("
                + snapshot
                + "->>'paidAmount')::numeric,0),"
                + snapshot
                + "->>'reviewState',coalesce(("
                + snapshot
                + "->>'deleted')::boolean,false),coalesce(("
                + snapshot
                + "->>'split')::boolean,false))";
    }

    private static String metadata() {
        return String.join(
                ",",
                List.of(
                                "billNo",
                                "fullName",
                                "customerId",
                                "customerName",
                                "subjectId",
                                "subjectName",
                                "receivableDate",
                                "dueDate",
                                "calcStartDate",
                                "calcEndDate")
                        .stream()
                        .map(k -> "coalesce(c->>'" + k + "',o->>'" + k + "') as \"" + k + "\"")
                        .toList());
    }

    private static String amount(String snapshot, String key) {
        return "case when "
                + snapshot
                + "->>'reviewState'='APPROVED' and coalesce(("
                + snapshot
                + "->>'deleted')::boolean,false)=false and coalesce(("
                + snapshot
                + "->>'split')::boolean,false)=false then coalesce(("
                + snapshot
                + "->>'"
                + key
                + "')::numeric,0) else 0 end";
    }
}
