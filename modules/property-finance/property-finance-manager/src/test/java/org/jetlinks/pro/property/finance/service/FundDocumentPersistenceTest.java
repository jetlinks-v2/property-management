package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.CashierPersistenceTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.property.finance.document.*;
import org.jetlinks.pro.property.finance.entity.*;
import org.jetlinks.pro.property.finance.payment.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;

import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.*;

/** 原存入和票据在真实PG中共享额度，历史税快照与账户当前标准无关。 */
@SpringBootTest(
        classes = FundDocumentPersistenceTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FundDocumentPersistenceTest extends DocumentIssuePersistenceTest {
    @Autowired FundsService funds;
    @Autowired AggregateCollectionService aggregate;
    @Autowired ReactiveRepository<FundAccountEntity, String> accounts;
    @Autowired ReactiveRepository<FundEntryEntity, String> fundEntries;
    @Autowired ReactiveRepository<FundCreditEntity, String> credits;
    @Autowired DocumentCandidateService candidates;

    @BeforeEach
    void fundingCompany() {
        var company = companyRows.findById("company").block(WAIT);
        when(configuration.balanceCompany(anyString(), anyString(), anyBoolean()))
                .thenReturn(Mono.just(company));
    }

    FundsInput topupInput(String type, String amount) {
        var value = new FundsInput();
        value.setAction("TOPUP");
        value.setType(type);
        value.setAmount(new BigDecimal(amount));
        value.setCompanyId("company");
        value.setSpaceId("room");
        value.setRelationshipId("link");
        value.setStandardId(setting.standardId);
        value.setMethod("1");
        value.setOccurredAt("2024-02-15T12:00:00");
        value.setPayerName("龚超");
        value.setReason("柜台存入");
        if ("ADVANCE".equals(type)) {
            value.setStartDate("2024-02-01");
            value.setEndDate("2024-02-29");
        }
        return value;
    }

    FundsService.Result executeFund(FundsInput value) {
        var preview =
                funds.preview(project, value, DATE).contextWrite(fixture.allowed()).block(WAIT);
        return funds.execute(
                        project,
                        new FundsService.Submission(
                                UUID.randomUUID().toString(), preview.token(), value),
                        DATE)
                .contextWrite(fixture.allowed())
                .block(WAIT);
    }

    DocumentSourceService.Source original(FundEntryEntity entry) {
        return documents
                .load(
                        project,
                        List.of(new DocumentSourceService.Reference("FUND_TOPUP", entry.getId())),
                        false)
                .contextWrite(fixture.allowed())
                .block(WAIT)
                .get(0);
    }

    @Test
    void originalAdvanceAndDepositUseFrozenTaxAfterCurrentStandardAndCustomerChange() {
        var advance = executeFund(topupInput("ADVANCE", "100.01"));
        var deposit = executeFund(topupInput("DEPOSIT", "20.00"));
        var frozenEntry = fundEntries.findById(advance.entry().getId()).block(WAIT);
        assertNotNull(frozenEntry.getDocumentSnapshotJson());
        var frozen = com.alibaba.fastjson.JSON.parseObject(frozenEntry.getDocumentSnapshotJson());
        assertEquals("ADVANCE", frozen.getString("fundType"));
        var frozenStandard = frozen.getJSONObject("standard");
        assertEquals("tax", frozenStandard.getString("taxItemId"));
        assertNotNull(frozenStandard.getString("taxSnapshotJson"));
        assertEquals(
                "0.06",
                com.alibaba
                        .fastjson
                        .JSON
                        .parseObject(frozenStandard.getString("taxSnapshotJson"))
                        .getString("taxRate"));
        assertEquals("龚超", original(advance.entry()).customerName());
        standards
                .createUpdate()
                .set("taxSnapshotJson", "{}")
                .set("deleted", true)
                .where("id", setting.standardId)
                .execute()
                .block(WAIT);
        clearInvocations(archive);
        var first = original(advance.entry());
        var second = original(deposit.entry());
        assertEquals("FUND_TOPUP", first.canonical().type());
        assertEquals("0.06", first.tax().taxRate());
        assertEquals("原开票公司", first.tax().companyName());
        assertEquals(new BigDecimal("100.01"), first.availableAmount());
        assertEquals(new BigDecimal("20.00"), second.paidAmount());
        assertEquals("面积月费", first.standardName());
        assertEquals("龚超", first.customerName());
        verifyNoInteractions(archive);
        assertEquals(0, bills.createQuery().where("projectId", project).count().block(WAIT));
    }

    @Test
    void issueAndRedRestoreBothCountersWithoutChangingCashOrBalance() {
        var topup = executeFund(topupInput("ADVANCE", "100.01"));
        var req = submission(input(List.of(item("FUND_TOPUP", topup.entry().getId(), "80.00"))));
        var blue = issue(req);
        var again = issue(req);
        assertEquals(blue.document().getId(), again.document().getId());
        assertEquals("AFTER_PAYMENT", blue.document().getIssueScene());
        assertEquals(
                new BigDecimal("80.00"),
                credits.findById(topup.entry().getId()).block(WAIT).getInvoiceOccupiedAmount());
        var account = accounts.findById(topup.account().getId()).block(WAIT);
        assertEquals(new BigDecimal("80.00"), account.getInvoiceOccupiedAmount());
        assertEquals(new BigDecimal("100.01"), account.getBalance());
        assertEquals(new BigDecimal("20.01"), original(topup.entry()).availableAmount());
        var refund = topupInput("ADVANCE", "1.00");
        refund.setAction("REFUND");
        refund.setAccountId(account.getId());
        refund.setVersion(account.getVersion());
        fixture.rejects(funds.preview(project, refund, DATE), 409);
        var red = reverse(blue.document(), reversal(blue.document(), "重核开票资料"));
        assertEquals(new BigDecimal("-80.00"), red.document().getAmount());
        assertEquals(
                new BigDecimal("0.00"),
                credits.findById(topup.entry().getId()).block(WAIT).getInvoiceOccupiedAmount());
        account = accounts.findById(account.getId()).block(WAIT);
        assertEquals(new BigDecimal("0.00"), account.getInvoiceOccupiedAmount());
        refund.setVersion(account.getVersion());
        executeFund(refund);
        assertEquals(
                new BigDecimal("99.01"),
                accounts.findById(account.getId()).block(WAIT).getBalance());
        assertEquals(2, fundEntries.createQuery().where("projectId", project).count().block(WAIT));
    }

    @Test
    void twoOriginalsOfSameAccountShareOneAtomicAccountCounter() {
        var a = executeFund(topupInput("ADVANCE", "40.00"));
        var b = executeFund(topupInput("ADVANCE", "60.00"));
        var blue =
                issue(
                        submission(
                                input(
                                        List.of(
                                                item("FUND_TOPUP", a.entry().getId(), "40.00"),
                                                item("FUND_TOPUP", b.entry().getId(), "60.00")))));
        assertEquals(
                new BigDecimal("100.00"),
                accounts.findById(a.account().getId()).block(WAIT).getInvoiceOccupiedAmount());
        reverse(blue.document(), reversal(blue.document(), "整张红冲"));
        assertEquals(
                new BigDecimal("0.00"),
                accounts.findById(a.account().getId()).block(WAIT).getInvoiceOccupiedAmount());
        assertEquals(new BigDecimal("40.00"), original(a.entry()).availableAmount());
        assertEquals(new BigDecimal("60.00"), original(b.entry()).availableAmount());
    }

    @Test
    void consumedOriginalAndNonTopupCannotBecomeInvoiceSource() {
        var result = executeFund(topupInput("DEPOSIT", "100.00"));
        var refund = topupInput("DEPOSIT", "1.00");
        refund.setAction("REFUND");
        refund.setAccountId(result.account().getId());
        refund.setVersion(result.account().getVersion());
        var debit = executeFund(refund);
        fixture.rejects(
                documents.load(
                        project,
                        List.of(
                                new DocumentSourceService.Reference(
                                        "FUND_TOPUP", result.entry().getId())),
                        false),
                409);
        fixture.rejects(
                documents.load(
                        project,
                        List.of(
                                new DocumentSourceService.Reference(
                                        "FUND_TOPUP", debit.entry().getId())),
                        false),
                409);
        fixture.rejects(
                documents.load(
                        "other",
                        List.of(
                                new DocumentSourceService.Reference(
                                        "FUND_TOPUP", result.entry().getId())),
                        false),
                404);
    }

    @Test
    void candidatePagingUsesFrozenCustomerAndOmitsConsumedOriginals() {
        var a = executeFund(topupInput("ADVANCE", "40.00"));
        var b = executeFund(topupInput("DEPOSIT", "60.00"));
        var customer = a.account().getCustomerId();
        var q =
                new DocumentCandidateService.Input(
                        "FUND_TOPUP", "company", customer, List.of("room"), "龚超", 0, 1);
        var page =
                candidates
                        .query(project, "INVOICE", q, NOW)
                        .contextWrite(fixture.allowed())
                        .block(WAIT);
        assertEquals(1, page.getTotal());
        assertEquals(1, page.getData().size());
        assertEquals("ADVANCE", page.getData().get(0).fundType());
        assertEquals(customer, page.getData().get(0).customerId());
        var refund = topupInput("ADVANCE", "1");
        refund.setAction("REFUND");
        refund.setAccountId(a.account().getId());
        refund.setVersion(a.account().getVersion());
        executeFund(refund);
        page =
                candidates
                        .query(project, "INVOICE", q, NOW)
                        .contextWrite(fixture.allowed())
                        .block(WAIT);
        assertEquals(0, page.getTotal());
        assertTrue(page.getData().isEmpty());
        assertEquals(
                0,
                candidates
                        .query(
                                project,
                                "INVOICE",
                                new DocumentCandidateService.Input(
                                        "FUND_TOPUP", "company", "other", null, null, 0, 12),
                                NOW)
                        .contextWrite(fixture.allowed())
                        .block(WAIT)
                        .getTotal());
    }

    @Test
    void missingSnapshotAndForgedCreditAreVisibleFailuresAndPermissionsRemainRequired() {
        var a = executeFund(topupInput("ADVANCE", "40.00"));
        var refs = List.of(new DocumentSourceService.Reference("FUND_TOPUP", a.entry().getId()));
        fundEntries
                .createUpdate()
                .setNull("documentSnapshotJson")
                .where("id", a.entry().getId())
                .execute()
                .block(WAIT);
        fixture.rejects(documents.load(project, refs, false), 409);
        var b = executeFund(topupInput("DEPOSIT", "60.00"));
        credits.createUpdate()
                .set("originalAmount", new BigDecimal("100.00"))
                .where("id", b.entry().getId())
                .execute()
                .block(WAIT);
        fixture.rejects(
                documents.load(
                        project,
                        List.of(
                                new DocumentSourceService.Reference(
                                        "FUND_TOPUP", b.entry().getId())),
                        false),
                409);
        var c = executeFund(topupInput("ADVANCE", "10.00"));
        var restricted = fixture.allowed();
        var holder =
                restricted.<org.jetlinks.pro.assets.AssetsHolder>get(
                        org.jetlinks.pro.assets.AssetsHolder.class);
        when(holder.assertPermission(anyString(), anyCollection(), any()))
                .thenReturn(Mono.error(FinanceScope.error("permission_denied", 403)));
        reactor.test.StepVerifier.create(
                        documents
                                .load(
                                        project,
                                        List.of(
                                                new DocumentSourceService.Reference(
                                                        "FUND_TOPUP", c.entry().getId())),
                                        false)
                                .contextWrite(restricted))
                .expectErrorMatches(e -> TaxItemPersistenceTest.status(e, 403))
                .verify(WAIT);
    }

    @Test
    void lateAuditFailureRollsBackBothCountersAndEverySource() throws Exception {
        var a = executeFund(topupInput("ADVANCE", "40.00"));
        var b = executeFund(topupInput("ADVANCE", "60.00"));
        var req =
                submission(
                        input(
                                List.of(
                                        item("FUND_TOPUP", a.entry().getId(), "40.00"),
                                        item("FUND_TOPUP", b.entry().getId(), "60.00"))));
        var sql =
                "alter table pm_fin_doc_operation add constraint reject_fund_document check"
                        + " (project_id <> '"
                        + project
                        + "')";
        assertEquals(
                0,
                HouseSettingPersistenceTest.DB
                        .execInContainer("psql", "-U", "postgres", "-d", "setting_test", "-c", sql)
                        .getExitCode());
        try {
            reactor.test.StepVerifier.create(
                            issue.confirm(project, req, NOW).contextWrite(fixture.allowed()))
                    .expectError()
                    .verify(WAIT);
            assertEquals(
                    new BigDecimal("0.00"),
                    accounts.findById(a.account().getId()).block(WAIT).getInvoiceOccupiedAmount());
            assertEquals(new BigDecimal("40.00"), original(a.entry()).availableAmount());
            assertEquals(new BigDecimal("60.00"), original(b.entry()).availableAmount());
            assertEquals(
                    0,
                    occupationRows.createQuery().where("projectId", project).count().block(WAIT));
            assertEquals(
                    0, documentRows.createQuery().where("projectId", project).count().block(WAIT));
        } finally {
            HouseSettingPersistenceTest.DB.execInContainer(
                    "psql",
                    "-U",
                    "postgres",
                    "-d",
                    "setting_test",
                    "-c",
                    "alter table pm_fin_doc_operation drop constraint reject_fund_document");
        }
        assertEquals("100.00", issue(req).document().getAmount().toPlainString());
    }

    @Test
    void invoiceAndRefundCompeteForSameOriginalWithoutDoubleSpending() {
        var a = executeFund(topupInput("ADVANCE", "100.00"));
        var request = submission(input(List.of(item("FUND_TOPUP", a.entry().getId(), "100.00"))));
        var refund = topupInput("ADVANCE", "100.00");
        refund.setAction("REFUND");
        refund.setAccountId(a.account().getId());
        refund.setVersion(a.account().getVersion());
        var preview =
                funds.preview(project, refund, DATE).contextWrite(fixture.allowed()).block(WAIT);
        var fundRequest =
                new FundsService.Submission(UUID.randomUUID().toString(), preview.token(), refund);
        var results =
                Mono.zip(
                                issue.confirm(project, request, NOW).materialize(),
                                funds.execute(project, fundRequest, DATE).materialize())
                        .contextWrite(fixture.allowed())
                        .block(WAIT);
        assertNotEquals(results.getT1().isOnNext(), results.getT2().isOnNext());
        var failure =
                results.getT1().isOnError()
                        ? results.getT1().getThrowable()
                        : results.getT2().getThrowable();
        assertTrue(TaxItemPersistenceTest.status(failure, 409));
        var account = accounts.findById(a.account().getId()).block(WAIT);
        var credit = credits.findById(a.entry().getId()).block(WAIT);
        if (results.getT1().isOnNext()) {
            assertEquals(new BigDecimal("100.00"), account.getBalance());
            assertEquals(new BigDecimal("100.00"), account.getInvoiceOccupiedAmount());
            assertEquals(new BigDecimal("100.00"), credit.getInvoiceOccupiedAmount());
        } else {
            assertEquals(new BigDecimal("0.00"), account.getBalance());
            assertEquals(new BigDecimal("0.00"), account.getInvoiceOccupiedAmount());
            assertEquals(new BigDecimal("0.00"), credit.getRemainingAmount());
        }
    }

    @Test
    void sourceHttpUsesExactMoneyAndSeparateFundTypeWithoutExposingRawSnapshots() {
        var a = executeFund(topupInput("ADVANCE", "9007199254740993.01"));
        var client =
                org.springframework.test.web.reactive.server.WebTestClient.bindToController(
                                new org.jetlinks.pro.property.finance.web.InvoiceDocumentController(
                                        preparation,
                                        issue,
                                        reverse,
                                        null,
                                        candidates,
                                        null,
                                        new BillingJobProperties(),
                                        null))
                        .controllerAdvice(new TaxItemPersistenceTest.HttpErrors())
                        .webFilter(
                                (exchange, chain) ->
                                        chain.filter(exchange).contextWrite(fixture.allowed()))
                        .build();
        client.post()
                .uri("/property/finance/projects/" + project + "/invoices/sources/_query")
                .bodyValue(
                        new DocumentCandidateService.Input(
                                "FUND_TOPUP",
                                "company",
                                a.account().getCustomerId(),
                                null,
                                null,
                                0,
                                12))
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.total")
                .isEqualTo(1)
                .jsonPath("$.data[0].sourceType")
                .isEqualTo("FUND_TOPUP")
                .jsonPath("$.data[0].fundType")
                .isEqualTo("ADVANCE")
                .jsonPath("$.data[0].availableAmount")
                .isEqualTo("9007199254740993.01")
                .jsonPath("$.data[0].snapshotJson")
                .doesNotExist()
                .jsonPath("$.data[0].documentSnapshotJson")
                .doesNotExist();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertFalse(mapper.valueToTree(a.entry()).has("documentSnapshotJson"));
    }

    @Test
    void invoiceAndReceiptShareOriginalQuotaAndVoidingPreservesBalance() {
        var a = executeFund(topupInput("ADVANCE", "100.01"));
        var blue =
                issue(submission(input(List.of(item("FUND_TOPUP", a.entry().getId(), "80.00")))));
        var value = input(List.of(item("FUND_TOPUP", a.entry().getId(), "20.01")));
        var receiptInput =
                new DocumentIssueInput(
                        "RECEIPT", "company", value.buyer(), null, null, value.items(), activeBook());
        var receipt = issue(submission(receiptInput));
        assertEquals(
                new BigDecimal("100.01"),
                accounts.findById(a.account().getId()).block(WAIT).getInvoiceOccupiedAmount());
        fixture.rejects(
                preparation.preview(
                        project,
                        input(List.of(item("FUND_TOPUP", a.entry().getId(), "0.01"))),
                        NOW),
                409);
        assertEquals(
                "VOIDED",
                reverse(receipt.document(), reversal(receipt.document(), "作废凭证不退款"))
                        .document()
                        .getStatus());
        assertEquals(
                new BigDecimal("100.01"),
                accounts.findById(a.account().getId()).block(WAIT).getBalance());
        reverse(blue.document(), reversal(blue.document(), "红冲原发票"));
        assertEquals(
                new BigDecimal("0.00"),
                accounts.findById(a.account().getId()).block(WAIT).getInvoiceOccupiedAmount());
        assertEquals(new BigDecimal("100.01"), original(a.entry()).availableAmount());
    }

    @Test
    void depositCannotIssueInvoiceAndMixedInvoiceWritesNothing() {
        var deposit = executeFund(topupInput("DEPOSIT", "60.00"));
        var advance = executeFund(topupInput("ADVANCE", "40.00"));
        for (var type : List.of("INVOICE")) {
            var base = input(List.of(item("FUND_TOPUP", deposit.entry().getId(), "60.00")));
            var value =
                    new DocumentIssueInput(
                            type,
                            "company",
                            base.buyer(),
                            type.equals("INVOICE") ? "1" : null,
                            null,
                            base.items());
            fixture.rejects(preparation.preview(project, value, NOW), 400);
            var mixed =
                    new DocumentIssueInput(
                            type,
                            "company",
                            base.buyer(),
                            value.invoiceType(),
                            null,
                            List.of(
                                    item("FUND_TOPUP", advance.entry().getId(), "40.00"),
                                    item("FUND_TOPUP", deposit.entry().getId(), "60.00")));
            fixture.rejects(preparation.preview(project, mixed, NOW), 400);
        }
        assertEquals(0, documentRows.createQuery().where("projectId", project).count().block(WAIT));
        assertEquals(
                new BigDecimal("0.00"),
                accounts.findById(deposit.account().getId())
                        .block(WAIT)
                        .getInvoiceOccupiedAmount());
        assertEquals(
                new BigDecimal("0.00"),
                accounts.findById(advance.account().getId())
                        .block(WAIT)
                        .getInvoiceOccupiedAmount());
    }

    @Test
    void subjectDepositCanIssuePaperReceiptOnce() {
        var in = topupInput("DEPOSIT", "60.00");
        in.setStandardId(null);
        in.setSubjectId(setting.subjectId);
        var deposit = executeFund(in);
        var base = input(List.of(item("FUND_TOPUP", deposit.entry().getId(), "60.00")));
        fixture.rejects(preparation.preview(project, base, NOW), 400);
        var receipt = new DocumentIssueInput("RECEIPT", "company", base.buyer(), null, null,
                base.items(), activeBook());
        assertEquals("60.00", preview(receipt).amount());
        issue(submission(receipt));
        fixture.rejects(preparation.preview(project, receipt, NOW), 409);
    }

    @Test
    void aggregateCollectsOnceAndIssuesOneReceiptForAllSources() {
        var company = companyRows.findById("company").block(WAIT);
        doAnswer(call ->
                configuration.resolve(call.getArgument(0), call.getArgument(1), call.getArgument(2))
                        .map(value -> new CashierConfiguration.Resolved(company, value.funding())))
                .when(configuration).resolveCollection(anyString(), any(), anyBoolean());
        var items = List.of(
                new AggregateCollectionService.Item("TEMPORARY", setting.subjectId, setting.standardId,
                        "2024-02-01", "2024-02-29", new BigDecimal("346.00"), "物业费"),
                new AggregateCollectionService.Item("DEPOSIT", setting.subjectId, null,
                        null, null, new BigDecimal("1000.00"), "装修"),
                new AggregateCollectionService.Item("ADVANCE", setting.subjectId, null,
                        null, null, new BigDecimal("400.00"), null),
                new AggregateCollectionService.Item("ADVANCE", setting.subjectId, null,
                        null, null, new BigDecimal("100.00"), "补存"));
        var input = new AggregateCollectionService.Input("company", "room", "link", "龚超",
                "2024-02-15T12:00:00", "1", null, new BigDecimal("1846.00"), items);
        var quote = aggregate.preview(project, input, DATE).contextWrite(fixture.allowed()).block(WAIT);
        var req = new AggregateCollectionService.Submission(UUID.randomUUID().toString(), quote.token(), input);
        var result = aggregate.collect(project, req, DATE).contextWrite(fixture.allowed()).block(WAIT);
        assertEquals(result, aggregate.collect(project, req, DATE).contextWrite(fixture.allowed()).block(WAIT));
        assertEquals(4, result.lines().size());
        assertEquals(3, fundEntries.createQuery().where("projectId", project).count().block(WAIT));
        var advance = accounts.createQuery().where("projectId", project).and("type", "ADVANCE")
                .fetchOne().block(WAIT);
        assertEquals(new BigDecimal("500.00"), advance.getBalance());
        var filter = new DocumentCandidateService.Input("AGGREGATE", "company", "customer",
                List.of("room"), "龚超", 0, 12);
        var controller = new org.jetlinks.pro.property.finance.web.ReceiptDocumentController(
                preparation, issue, reverse, null, candidates, null, new BillingJobProperties(), null);
        var client = org.springframework.test.web.reactive.server.WebTestClient.bindToController(controller)
                .controllerAdvice(new TaxItemPersistenceTest.HttpErrors())
                .webFilter((exchange, chain) -> chain.filter(exchange).contextWrite(fixture.allowed()))
                .build();
        var url = "/property/finance/projects/" + project + "/receipts/sources/_query";
        client.post().uri(url)
                .bodyValue(Map.of("sourceType", "AGGREGATE", "keywords", "", "pageIndex", 0, "pageSize", 12))
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.total").isEqualTo(1)
                .jsonPath("$.data[0].id").isEqualTo(result.id())
                .jsonPath("$.data[0].lines.length()").isEqualTo(4)
                .jsonPath("$.data[0].lines[1].fundType").isEqualTo("DEPOSIT")
                .jsonPath("$.data[0].total").isEqualTo("1846.00");
        client.post().uri(url).bodyValue(Map.of("sourceType", "TEMP_PAYMENT"))
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.data[0].sourceType").isEqualTo("TEMP_PAYMENT");
        client.post().uri(url).bodyValue(Map.of("sourceType", "OTHER"))
                .exchange().expectStatus().isBadRequest();
        var page = candidates.aggregateReceipts(project, filter, NOW).contextWrite(fixture.allowed()).block(WAIT);
        assertEquals(1, page.getTotal());
        var row = page.getData().get(0);
        assertEquals(result.id(), row.id());
        assertEquals(4, row.lines().size());
        assertEquals("1846.00", row.total());
        assertEquals("DEPOSIT", row.lines().get(1).fundType());
        var foreign = new DocumentCandidateService.Input("AGGREGATE", null, "other", null, null, 0, 12);
        assertEquals(0, candidates.aggregateReceipts(project, foreign, NOW)
                .contextWrite(fixture.allowed()).block(WAIT).getTotal());
        var base = input(row.lines().stream().map(line -> item(line.sourceType(), line.sourceId(), line.availableAmount())).toList());
        var paper = new DocumentIssueInput("RECEIPT", "company", base.buyer(), null, null, base.items(), activeBook());
        assertEquals("1846.00", preview(paper).amount());
        issue(submission(paper));
        assertEquals(1, documentRows.createQuery().where("projectId", project).count().block(WAIT));
        assertEquals(4, documentLines.createQuery().where("projectId", project).count().block(WAIT));
        var issuedPage = candidates.aggregateReceipts(project, filter, NOW)
                .contextWrite(fixture.allowed()).block(WAIT);
        assertEquals(0, issuedPage.getTotal(), () -> issuedPage.getData().toString());
        var receipt = documentRows.createQuery().where("projectId", project).fetchOne().block(WAIT);
        reverse(receipt, reversal(receipt, "重新开具"));
        assertEquals(1, candidates.aggregateReceipts(project, filter, NOW)
                .contextWrite(fixture.allowed()).block(WAIT).getTotal());
    }

    @Configuration
    @Import({
        DocumentIssuePersistenceTest.Config.class,
        FundsPersistenceTest.Config.class,
        TemporaryPersistenceTest.Config.class,
        AggregateCollectionService.class,
        DocumentCandidateService.class,
        DocumentQueryScope.class
    })
    static class Config {}
}
