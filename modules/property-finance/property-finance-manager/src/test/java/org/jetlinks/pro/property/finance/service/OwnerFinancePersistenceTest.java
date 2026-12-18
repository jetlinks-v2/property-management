package org.jetlinks.pro.property.finance.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.property.base.archive.*;
import org.jetlinks.pro.property.finance.activity.ActivityCodec;
import org.jetlinks.pro.property.finance.activity.ActivityInput;
import org.jetlinks.pro.property.finance.activity.ActivitySnapshot;
import org.jetlinks.pro.property.finance.entity.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;

import reactor.core.publisher.Mono;

import java.util.*;

/** 真实PG验证业主试算与柜台同源、本人身份、复核过期/变更及不落账。 */
@SpringBootTest(
        classes = OwnerFinancePersistenceTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class OwnerFinancePersistenceTest extends PrepayQuotePersistenceTest {
    @Autowired OwnerPrepayService ownerPrepay;
    @Autowired OwnerFinanceService ownerFinance;
    @Autowired OwnerHouseSource ownerHouses;
    @Autowired OwnerEnergyService ownerEnergy;
    @Autowired ReactiveRepository<FundAccountEntity, String> accounts;

    @BeforeEach
    void ownerContext() {
        reset(ownerHouses);
        var owner =
                new PropertyOwnerHouse(
                        "项目",
                        fixture.context("room"),
                        List.of(
                                new PropertySpaceInfo(
                                        "root", null, "root", "项目", "项目", null, null, false),
                                new PropertySpaceInfo(
                                        "room", "root", "root", "101", "项目/101", null, null,
                                        false)));
        when(ownerHouses.require(anyString(), anyString()))
                .thenReturn(Mono.error(FinanceScope.error("owner_room_denied", 403)));
        when(ownerHouses.require(fixture.project, "room")).thenReturn(Mono.just(owner));
    }

    OwnerPrepayService.Request request() {
        return new OwnerPrepayService.Request(settingId, null, 6, 0);
    }

    @Test
    void depositCatalogUsesProjectBuiltinsWithoutRoomSettingsAndRechecksBeforeQuote() {
        var project = fixture.project;
        assertTrue(run(ownerEnergy.depositSubjects(project, "room")).isEmpty());
        issued.createUpdate().set("builtinCode", "PROPERTY_RESIDENTIAL").where("projectId", project)
                .and("subjectId", fixture.subjectId).execute().block(WAIT);
        settings.createUpdate().set("deleted", true).where("id", settingId).execute().block(WAIT);
        var ids = new HashMap<String, String>();
        for (var code : List.of("GAS", "PARKING_FEE", "ELECTRICITY", "WATER", "SHARED_FEE", "DECORATION_DEPOSIT", "REPAIR_SERVICE")) {
            var subject = ProjectFeeDefaults.init(new SubjectEntity(), UUID.randomUUID().toString());
            subject.setProjectId(project);
            subject.setName(code);
            subject.setNameKey(code);
            subject.setCode("KM" + subject.getId().substring(0, 16));
            subject.setBuiltinCode(code);
            subject.setEnabled(true);
            subject.setFeeType("1");
            subject.setArrearsConfigId("");
            subjects.insert(subject).block(WAIT);
            var link = ProjectFeeDefaults.init(new ProjectSubjectEntity(), UUID.randomUUID().toString());
            link.setProjectId(project);
            link.setSubjectId(subject.getId());
            issued.insert(link).block(WAIT);
            ids.put(code, subject.getId());
        }
        var catalog = run(ownerEnergy.depositSubjects(project, "room"));
        assertEquals(List.of("PROPERTY_RESIDENTIAL", "WATER", "ELECTRICITY", "GAS", "PARKING_FEE"),
                catalog.stream().map(PrepayOptionsService.DepositSubject::builtinCode).toList());
        assertEquals(fixture.subjectId, catalog.get(0).subjectId());
        for (var item : catalog) {
            var quote = run(ownerEnergy.quote(project, "room", new OwnerEnergyService.DepositInput(null, "25.5", item.subjectId())));
            assertEquals("25.50", quote.amount());
            assertEquals(item.subjectName(), quote.subjectName());
            assertNull(quote.standardName());
            assertFalse(quote.paymentAvailable());
        }
        reject(ownerEnergy.depositSubjects(project, "foreign"), 403);
        subjects.createUpdate().set("enabled", false).where("id", ids.get("WATER")).execute().block(WAIT);
        issued.createUpdate().set("deleted", true).where("subjectId", ids.get("GAS")).execute().block(WAIT);
        assertEquals(3, run(ownerEnergy.depositSubjects(project, "room")).size());
        for (var id : List.of("foreign", ids.get("DECORATION_DEPOSIT"), ids.get("GAS"), ids.get("WATER")))
            reject(ownerEnergy.quote(project, "room", new OwnerEnergyService.DepositInput(null, "20", id)), 409);
        reject(ownerEnergy.quote(project, "room", new OwnerEnergyService.DepositInput(settingId, "20", fixture.subjectId)), 400);
    }

    @Test
    void amountDepositUsesTrustedLabelsAndDoesNotPostAnyMoneyOrBill() {
        var row = settings.findById(settingId).block(WAIT);
        var snapshot = com.alibaba.fastjson.JSON.parseObject(row.getSnapshotJson());
        snapshot.getJSONObject("standard").put("billingMethod", "WATER");
        settings.createUpdate().set("snapshotJson", snapshot.toJSONString()).where("id", settingId).execute().block(WAIT);
        var beforeBills=bills.createQuery().where("projectId",fixture.project).count().block(WAIT);
        var beforeAccounts=accounts.createQuery().where("projectId",fixture.project).count().block(WAIT);
        var quote=run(ownerEnergy.quote(fixture.project,"room",new OwnerEnergyService.DepositInput(settingId,"100.10")));
        assertEquals("100.10",quote.amount()); assertEquals("龚超",quote.payerName()); assertFalse(quote.paymentAvailable());
        assertEquals(row.getSubjectName(),quote.subjectName()); assertEquals(row.getStandardName(),quote.standardName());
        assertEquals(beforeBills,bills.createQuery().where("projectId",fixture.project).count().block(WAIT));
        assertEquals(beforeAccounts,accounts.createQuery().where("projectId",fixture.project).count().block(WAIT));
        reject(ownerEnergy.quote(fixture.project,"room",new OwnerEnergyService.DepositInput("foreign-setting","100")),409);
        reject(ownerEnergy.quote(fixture.project,"someone-else",new OwnerEnergyService.DepositInput(settingId,"100")),403);
        reject(ownerPrepay.quote(fixture.project,"room",request(),DATE),409);
    }

    @Test
    void singleBillRequiresSameRoomAndCurrentPayer() {
        var bill=run(ownerFinance.bills(fixture.project,"room",false,0,20)).data().get(0);
        assertEquals(bill,run(ownerFinance.bill(fixture.project,"room",bill.id())));
        reject(ownerFinance.bill(fixture.project,"someone-else",bill.id()),403);
        reject(ownerFinance.bill(fixture.project,"room","unknown-bill"),404);
    }

    @Test
    void quoteAndReviewNeverPostMoneyAndUseOnlyCurrentPayer() {
        var beforeBills =
                bills.createQuery().where("projectId", fixture.project).count().block(WAIT);
        var beforePayments =
                payments.createQuery().where("projectId", fixture.project).count().block(WAIT);
        var quote = run(ownerPrepay.quote(fixture.project, "room", request(), DATE));
        assertEquals(6, quote.lines().size());
        assertEquals("龚超", quote.payerName());
        assertEquals(quote, run(ownerPrepay.revalidate(fixture.project, "room", quote.id(), DATE)));
        assertEquals(
                beforeBills,
                bills.createQuery().where("projectId", fixture.project).count().block(WAIT));
        assertEquals(
                beforePayments,
                payments.createQuery().where("projectId", fixture.project).count().block(WAIT));
        verifyNoInteractions(activitySource);
    }

    @Test
    void endedOrForeignRoomCannotReadQuoteAccountsOrBills() {
        reject(ownerPrepay.quote(fixture.project, "someone-else", request(), DATE), 403);
        reject(ownerFinance.accounts(fixture.project, "someone-else"), 403);
        reject(ownerFinance.bills(fixture.project, "someone-else", false, 0, 20), 403);
        var quote = run(ownerPrepay.quote(fixture.project, "room", request(), DATE));
        when(ownerHouses.require(fixture.project, "room"))
                .thenReturn(Mono.error(FinanceScope.error("owner_room_denied", 403)));
        reject(ownerPrepay.revalidate(fixture.project, "room", quote.id(), DATE), 403);
    }

    @Test
    void expiredQuoteAndChangedBillRequireNewCalculation() {
        var quote = run(ownerPrepay.quote(fixture.project, "room", request(), DATE));
        quotes.createUpdate().set("expiresAt", 1L).where("id", quote.id()).execute().block(WAIT);
        reject(ownerPrepay.revalidate(fixture.project, "room", quote.id(), DATE), 409);
        var current = run(ownerPrepay.quote(fixture.project, "room", request(), DATE));
        reject(
                ownerPrepay.revalidate(fixture.project, "room", current.id(), DATE.plusDays(1)),
                409);
    }

    @Test
    void anotherQuoteCreatorCannotRevalidate() {
        var quote = run(ownerPrepay.quote(fixture.project, "room", request(), DATE));
        quotes.createUpdate()
                .set("creatorId", "someone-else")
                .where("id", quote.id())
                .execute()
                .block(WAIT);
        reject(ownerPrepay.revalidate(fixture.project, "room", quote.id(), DATE), 404);
    }

    @Test
    void onlyConfiguredActivityCanExceedOneYear() {
        var activity = activity(false);
        var snapshot = ActivityCodec.decode(activity.getConfigJson(), ActivitySnapshot.class);
        snapshot.getInput().setTiers(List.of(new ActivityInput.Tier(18, 2)));
        activities.createUpdate().set("configJson", ActivityCodec.encode(snapshot))
                .where("id", activity.getId()).execute().block(WAIT);
        var request = new OwnerPrepayService.Request(settingId, activity.getId(), 18, 2);
        var quote = run(ownerPrepay.quote(fixture.project, "room", request, DATE));
        assertEquals(20, quote.lines().size());
        assertEquals(quote, run(ownerPrepay.revalidate(fixture.project, "room", quote.id(), DATE)));
        reject(ownerPrepay.quote(fixture.project, "room",
                new OwnerPrepayService.Request(settingId, null, 13, 0), DATE), 400);
        reject(ownerPrepay.quote(fixture.project, "room",
                new OwnerPrepayService.Request(settingId, activity.getId(), 18, 3), DATE), 409);
    }

    @Test
    void ownerOptionsUseOwnPayerAndTrustedAncestors() {
        var activity = activity(false);
        var result = run(ownerPrepay.options(fixture.project, "room", DATE));
        var row = settings.findById(settingId).block(WAIT);
        assertEquals(row.getSubjectId(), result.get(0).subjectId());
        assertEquals(row.getSubjectName(), result.get(0).subjectName());
        assertEquals(row.getStandardName(), result.get(0).standardName());
        var input = new OwnerPrepayService.Request(settingId, activity.getId(), 2, 1);
        var quote = run(ownerPrepay.quote(fixture.project, "room", input, DATE));
        assertEquals(3, quote.lines().size());
        assertEquals(quote, run(ownerPrepay.revalidate(fixture.project, "room", quote.id(), DATE)));
        assertEquals(
                List.of("link"),
                result.get(0).payers().stream()
                        .map(PrepayOptionsService.Payer::relationshipId)
                        .toList());
        assertEquals(
                List.of(activity.getId()),
                result.get(0).activities().stream()
                        .map(PrepayOptionsService.Activity::id)
                        .toList());
        verifyNoInteractions(activitySource);
    }

    @Test
    void currentUserDoesNotSeeAnUnselectedBill() {
        var result = run(ownerFinance.bills(fixture.project, "room", false, 0, 20));
        assertTrue(result.total() > 0);
        var original =
                bills.createQuery().where("projectId", fixture.project).fetchOne().block(WAIT);
        var foreign = new ReceivableEntity();
        org.springframework.beans.BeanUtils.copyProperties(original, foreign);
        foreign.setId(UUID.randomUUID().toString());
        foreign.setBillKey(UUID.randomUUID().toString());
        foreign.setBillNo(
                org.jetlinks.pro.property.finance.payment.FinanceDocumentNumbers.next("YS"));
        foreign.setProjectId("foreign-project");
        foreign.setSpaceId("foreign-room");
        bills.insert(foreign).block(WAIT);
        assertEquals(
                result.total(),
                run(ownerFinance.bills(fixture.project, "room", false, 0, 20)).total());
        for (var bill : result.data()) {
            assertNotNull(bill.id());
            assertEquals(original.getSubjectName(), bill.subjectName());
        }
        var count =
                bills.createUpdate()
                        .set("customerId", "stranger")
                        .set("snapshotJson", "{}")
                        .where("projectId", fixture.project)
                        .execute()
                        .block(WAIT);
        assertTrue(count > 0);
        var changed =
                bills.createQuery().where("projectId", fixture.project).fetchOne().block(WAIT);
        assertEquals("stranger", changed.getCustomerId());
        assertEquals("{}", changed.getSnapshotJson());
        assertEquals(0, run(ownerFinance.bills(fixture.project, "room", false, 0, 20)).total());
    }

    @Test
    void ownerBillsKeepSubjectsForSamePeriodInBothUnpaidAndPaidLists() {
        var original =
                bills.createQuery().where("projectId", fixture.project).fetchOne().block(WAIT);
        var other = new ReceivableEntity();
        org.springframework.beans.BeanUtils.copyProperties(original, other);
        other.setId(UUID.randomUUID().toString());
        other.setBillKey(UUID.randomUUID().toString());
        other.setBillNo(null);
        org.jetlinks.pro.property.finance.payment.FinanceDocumentNumbers.assign(other);
        other.setSubjectName("停车费");
        bills.insert(other).block(WAIT);
        var unpaid = run(ownerFinance.bills(fixture.project, "room", false, 0, 50));
        assertTrue(unpaid.data().stream().anyMatch(b -> "停车费".equals(b.subjectName())));
        assertTrue(
                unpaid.data().stream()
                        .anyMatch(b -> original.getSubjectName().equals(b.subjectName())));
        bills.createUpdate()
                .set("paidAmount", other.getActualReceivableAmount())
                .set("arrears", java.math.BigDecimal.ZERO)
                .where("id", other.getId())
                .execute()
                .block(WAIT);
        var paid = run(ownerFinance.bills(fixture.project, "room", true, 0, 50));
        assertTrue(
                paid.data().stream()
                        .anyMatch(
                                b ->
                                        b.id().equals(other.getId())
                                                && "停车费".equals(b.subjectName())));
    }

    @Autowired ReactiveRepository<FundEntryEntity, String> fundEntries;

    @Test
    void roomEntriesMergeOwnAccountsWithStablePaginationAndExcludeOthers() {
        var customer = fixture.context("room").customers().get(0).customerId();
        var a = ownerFund(customer, "room", "ADVANCE", "2026-01-01T10:00:00");
        var b = ownerFund(customer, "room", "ADVANCE", "2026-01-02T10:00:00");
        ownerFund("other", "room", "ADVANCE", "2026-01-03T10:00:00");
        ownerFund(customer, "other-room", "ADVANCE", "2026-01-04T10:00:00");
        ownerFund(customer, "room", "DEPOSIT", "2026-01-05T10:00:00");
        var first = run(ownerFinance.roomEntries(fixture.project, "room", 0, 1));
        var second = run(ownerFinance.roomEntries(fixture.project, "room", 1, 1));
        assertEquals(2, first.total());
        assertEquals(List.of(b), first.data().stream().map(OwnerFinanceService.Entry::id).toList());
        assertEquals(
                List.of(a), second.data().stream().map(OwnerFinanceService.Entry::id).toList());
        reject(ownerFinance.roomEntries(fixture.project, "other-room", 0, 20), 403);
        accounts.createUpdate()
                .set("deleted", true)
                .where("projectId", fixture.project)
                .execute()
                .block(WAIT);
        assertEquals(0, run(ownerFinance.roomEntries(fixture.project, "room", 0, 20)).total());
    }

    String ownerFund(String customer, String room, String type, String date) {
        var a = new FundAccountEntity();
        a.setId(UUID.randomUUID().toString());
        a.setProjectId(fixture.project);
        a.setCompanyId("company");
        a.setCompanyName("公司");
        a.setType(type);
        a.setSpaceId(room);
        a.setFullName("项目/" + room);
        a.setCustomerId(customer);
        a.setRelationshipId("relation");
        a.setCustomerName("客户");
        a.setSubjectId(UUID.randomUUID().toString());
        a.setSubjectName("内部科目");
        a.setStandardId("standard");
        a.setStandardName("内部标准");
        a.setBalance(new java.math.BigDecimal("100"));
        a.setInvoiceOccupiedAmount(java.math.BigDecimal.ZERO);
        StandardPersistenceTest.initialize(a);
        accounts.insert(a).block(WAIT);
        var e = new FundEntryEntity();
        e.setId(UUID.randomUUID().toString());
        e.setProjectId(fixture.project);
        e.setSpaceId(room);
        e.setAccountId(a.getId());
        e.setTransactionId(UUID.randomUUID().toString());
        e.setAction("DEPOSIT");
        e.setCompanyId("company");
        e.setCompanyName("公司");
        e.setFullName("项目/" + room);
        e.setCustomerName("客户");
        e.setSubjectName("内部科目");
        e.setStandardName("内部标准");
        e.setOccurredAt(date);
        e.setPayerName("客户");
        e.setMethod("1");
        e.setMethodText("现金");
        e.setReason("测试存入");
        e.setRequestFingerprint("fixture");
        e.setInputSnapshotJson("{}");
        e.setAmount(new java.math.BigDecimal("100"));
        e.setCashAmount(e.getAmount());
        e.setBeforeBalance(java.math.BigDecimal.ZERO);
        e.setAfterBalance(e.getAmount());
        StandardPersistenceTest.initialize(e);
        fundEntries.insert(e).block(WAIT);
        return e.getId();
    }

    @Configuration
    @Import({
        PrepayQuotePersistenceTest.Config.class,
        PrepayOptionsService.class,
        OwnerPrepayService.class,
        OwnerFinanceService.class,
        OwnerEnergyService.class
    })
    static class Config {
        @Bean
        OwnerHouseSource ownerHouses() {
            return mock(OwnerHouseSource.class);
        }
    }
}
