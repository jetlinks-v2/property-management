package org.jetlinks.pro.property.oa;

import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.hswebframework.web.crud.annotation.EnableEasyormRepository;
import org.hswebframework.web.crud.configuration.EasyormConfiguration;
import org.hswebframework.web.crud.configuration.EntityFactoryConfiguration;
import org.hswebframework.web.crud.configuration.R2dbcSqlExecutorConfiguration;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.jetlinks.pro.property.oa.api.OfficeOperations;
import org.junit.jupiter.api.Test;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.OfficeAccess.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.r2dbc.R2dbcAutoConfiguration;
import org.springframework.boot.autoconfigure.r2dbc.R2dbcTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.GenericContainer;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;

@SpringBootTest(classes = OfficePersistenceTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class OfficePersistenceTest {
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final GenericContainer<?> POSTGRES = new GenericContainer<>("postgres:16-alpine")
            .withEnv("POSTGRES_PASSWORD", "test-password")
            .withEnv("POSTGRES_DB", "office_test")
            .withExposedPorts(5432);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://127.0.0.1:" + POSTGRES.getMappedPort(5432)
                + "/office_test");
        registry.add("spring.r2dbc.username", () -> "postgres");
        registry.add("spring.r2dbc.password", () -> "test-password");
        registry.add("easyorm.dialect", () -> "postgres");
        registry.add("easyorm.default-schema", () -> "public");
    }

    @Autowired OfficeStore store;
    @Autowired OfficeApprovals approvals;
    @Autowired OfficeSchedule schedule;
    @Autowired OfficeDirectory directory;
    @Autowired OfficeAccess access;
    @Autowired OfficeSelfService self;

    // 测试账号仅存在于本测试上下文。人员、排班、审批和变更记录均经真实事务落库。
    private <T> T as(String user, Mono<T> action) {
        return as(user,projects,action);
    }
    private <T> T as(String user, List<String> allowed, Mono<T> action) {
        var assets = mock(AssetsHolder.class);
        when(assets.assertPermission(eq("space"), anyCollection(), eq(CrudAssetPermission.save)))
            .thenAnswer(call -> {
                java.util.Collection<?> ids = call.getArgument(1);
                return allowed.containsAll(ids) ? Mono.empty() : Mono.error(new AccessDenyException.NoStackTrace());
            });
        return action.contextWrite(ctx -> ctx.put("actor", user).put("allowedProjects",allowed).put(AssetsHolder.class, assets))
            .block(WAIT);
    }

    private final String company = id();
    private final OfficeStore.Scope scope = new OfficeStore.Scope("tenant", company);
    private final String day = "2025-04-07";
    private final List<String> projects = List.of("west");
    private final Shift normal = new Shift("normal","日班","09:00","18:00",5,5);

    private void setupCompany() {
        as("hr", store.put(scope.directory(), "company", company, new Company(company,company,projects)));
        for (var person : Map.of("worker","客服", "boss","直属主管", "hr","人事专员", "lead","项目经理").entrySet()) {
            String account = company + person.getKey();
            as(account, directory.saveStaff(company, List.of(new Staff(null,person.getKey(),person.getKey(),
                null,"物业部",person.getValue(),"2025-01-01",account,projects,null,null))));
        }
        as("hr", schedule.shift(company, normal));
    }
    private Staff worker() {
        return as("hr",store.list(scope,"staff",Staff.class).filter(s -> "worker".equals(s.code())).single());
    }
    private void plan(String date) {
        as("hr",schedule.plan(company,List.of(new Plan(worker().id(),"west",date,normal.id(),null))));
    }
    private Attendance.Result result() {
        return as("hr",access.context(company).flatMap(c -> schedule.records(c,"west",day,day).single()));
    }
    private Ticket submit(String kind, Map<String,String> values) {
        return as(company+"worker",approvals.apply(company,new Form(null,kind,1,"west",values,"联调",null),false));
    }
    private Ticket decide(Ticket ticket, String role, String decision, String note) {
        return as(company+role,approvals.decide(company,new Action(ticket.id(),ticket.step(),decision,note)));
    }

    @Test void workforceReadsOnlyTodaysDutiesInTheCurrentTenant() {
        var auth = mock(SimpleAuthentication.class);
        when(auth.hasPermission("property-oa", "reports")).thenReturn(true);
        var reader = new Actor(id(), auth, List.of(new PropertyProjectInfo("west", "West")));
        var visible = new OfficeStore.Scope(reader.tenant(), company);
        var person = new Staff("e", "e", "e", null, null, null, day, null, projects, null, null);
        var shift = new Duty("e", "west", day, normal, null, null, null, null);
        var other = new Duty("e", "west", "2025-04-08", normal, "2025-04-08T09:01", null, null, null);
        var owner = new Company(company, company, projects);
        var setup = store.put(visible.directory(), "company", company, owner)
            .then(store.put(visible, "staff", person.id(), person))
            .then(store.put(visible, "duty", shift.key(), shift))
            .then(store.put(visible, "duty", other.key(), other));
        var at = java.time.LocalDateTime.parse(day + "T10:00");
        StepVerifier.create(setup.then(WorkforceReport.read(store, reader, at)))
            .expectNext(new WorkforceReport(day, 1, 1, 0)).verifyComplete();
        StepVerifier.create(WorkforceReport.read(store, reader, at.plusDays(1)))
            .expectNext(new WorkforceReport(other.day(), 1, 1, 1)).verifyComplete();
        StepVerifier.create(WorkforceReport.read(store, new Actor(id(), auth, reader.projects()), at))
            .expectNext(new WorkforceReport(day, 0, 0, 0)).verifyComplete();
    }

    @Test void rosterRestOverridesAutomaticShiftWithoutGeneratingAbsence() {
        setupCompany();
        var person = worker().id();
        var policy = new TeamPolicy("fixed",java.util.Collections.nCopies(7,normal.id()),false,List.of(),
            List.of(new TeamPolicy.Place("前台",100)),List.of(),5,5,"05:00",0,0);
        as("hr",schedule.team(company,new Team(null,"测试","west",List.of(person),normal.id(),policy,null,false)));
        var rest = new Plan(person,"west",today(),TeamCalendar.REST.id(),"轮休");
        var preview = as("hr",schedule.preview(company,List.of(rest)));
        assertEquals("日班",preview.get(0).before().name());
        assertEquals(1,as("hr",schedule.confirm(company,preview)));
        assertEquals(7,as("hr",schedule.week(company,"west",today())).size());
        assertTrue(as("hr",access.context(company).flatMap(c -> schedule.records(c,"west",today(),today()).collectList())).isEmpty());
        assertTrue(as("hr",schedule.preview(company,List.of(rest))).isEmpty());
        var resume = new Plan(person,"west",today(),normal.id(),"恢复");
        var confirmed = as("hr",schedule.preview(company,List.of(resume)));
        assertEquals("休息",confirmed.get(0).before().name());
        as("hr",schedule.confirm(company,confirmed));
        long count = as("hr",access.context(company).flatMap(c -> schedule.records(c,"west",today(),today()).count()));
        assertEquals(1L,count);
    }

    @Test void rosterChecksFinalAdjacentDaysAndRejectsStaleOrPunchedChanges() {
        setupCompany();
        String person = worker().id(), next = date(day).plusDays(1).toString();
        as("hr",schedule.shift(company,new Shift("night","夜班","22:00","10:00",0,0)));
        plan(next);
        var night = new Plan(person,"west",day,"night","新增");
        var rest = new Plan(person,"west",next,TeamCalendar.REST.id(),"休息");
        assertThrows(BusinessException.class, () -> as("hr",schedule.preview(company,List.of(night))));
        var preview = as("hr",schedule.preview(company,List.of(night,rest)));
        assertEquals(2,preview.size());
        plan(day);
        assertThrows(BusinessException.class, () -> as("hr",schedule.confirm(company,preview)));
        assertEquals(2,as("hr",schedule.week(company,"west",day)).stream().filter(d -> normal.id().equals(d.shift().id())).count());
        as("hr",schedule.punch(company,new Punch(person,day,"in",day+"T09:00","签到")));
        assertThrows(BusinessException.class, () -> as("hr",schedule.preview(company,List.of(night,rest))));
    }

    @Test void punchRegisterRollsBackBothSidesAndCorrectionTargetsEmployee() {
        setupCompany();
        plan(day);
        var person = worker().id();
        assertTrue(as("hr",controller().punches(company,"west",day,day)).isEmpty());
        var invalid = new PunchBook.Entry("west",person,day,"normal",day+"T09:20",day+"T08:10");
        assertThrows(BusinessException.class,() -> as("hr",controller().register(company,invalid)));
        assertTrue(as("hr",controller().punches(company,"west",day,day)).isEmpty());
        var entry = new PunchBook.Entry("west",person,day,"normal",day+"T09:20",day+"T18:00");
        as("hr",controller().register(company,entry));
        assertThrows(BusinessException.class,() -> as("hr",controller().register(company,entry)));
        var form = new Form(null,"correct",1,"west",Map.of("day",day,"side","上班","at",day+"T09:00"),"签到簿核实",null);
        var ticket = as("hr",controller().correct(company,person,form));
        assertEquals(person,ticket.employee());
        assertEquals("hr",ticket.applicant());
        assertThrows(BusinessException.class,() -> as("hr",controller().correct(company,person,form)));
        var waiting = as("hr",controller().punches(company,"west",day,day)).get(0);
        assertTrue(waiting.pending());
        assertEquals("late",waiting.result().inStatus());
        assertTrue(as("other",controller().punches(company,"west",day,day)).get(0).linked().isEmpty());
        decide(ticket,"boss","approved","核实");
        var fixed = as("hr",controller().punches(company,"west",day,day)).get(0);
        assertEquals("normal",fixed.result().inStatus());
        assertEquals("late",fixed.rawIn());
        assertEquals(4,fixed.changes().size());
        assertEquals(day+"T09:20",fixed.result().duty().inAt());
        assertEquals(day+"T09:00",fixed.result().duty().correctedIn());
        assertThrows(AccessDenyException.class,() -> as("hr",controller().punches(company,"east",day,day)));
    }

    @Test void exceptionsIncludeUnpunchedSchedulesAndTrackBothCorrections() {
        setupCompany();
        plan(day);
        var person = worker().id();
        var missing = as("hr",controller().exceptions(company,"west",day,day)).get(0);
        assertEquals("absent",missing.result().inStatus());
        assertFalse(missing.pending());
        assertTrue(as("hr",controller().punches(company,"west",day,day)).isEmpty());
        assertThrows(AccessDenyException.class,() -> as("hr",controller().exceptions(company,"east",day,day)));
        for (boolean in : List.of(true,false)) {
            var form = new Form(null,"correct",1,"west",Map.of("day",day,"side",in ? "上班" : "下班",
                "at",day+(in ? "T09:00" : "T18:00")),"核对签到表",null);
            var ticket = as("hr",controller().correct(company,person,form));
            var pending = as("hr",controller().exceptions(company,"west",day,day)).get(0);
            assertTrue(pending.pending());
            assertTrue(as("other",controller().exceptions(company,"west",day,day)).get(0).linked().isEmpty());
            decide(ticket,"boss","approved","核实");
            var line = as("hr",controller().exceptions(company,"west",day,day)).get(0);
            assertFalse(line.pending());
            assertEquals("absent",line.rawIn());
            assertEquals("normal",line.result().inStatus());
            assertEquals(in ? "missing" : "normal",line.result().outStatus());
        }
    }

    @Test void punchOvernightBelongsToOpeningDayAndAllowsOneSide() {
        setupCompany();
        var person = worker().id();
        as("hr",schedule.shift(company,new Shift("night","夜班","20:00","06:00",0,0)));
        as("hr",schedule.plan(company,List.of(new Plan(person,"west",day,"night",null))));
        var entry = new PunchBook.Entry("west",person,day,"night",null,"2025-04-08T06:00");
        as("hr",controller().register(company,entry));
        var rows = as("hr",controller().punches(company,"west",day,day));
        assertEquals("missing",rows.get(0).result().inStatus());
        assertEquals("normal",rows.get(0).result().outStatus());
        assertTrue(as("hr",controller().punches(company,"west","2025-04-08","2025-04-08")).isEmpty());
    }

    @Test void personalCorrectionRequiresAnIssueAndMustResolveThatSide() {
        setupCompany();
        plan(day);
        var employee = worker().id();
        as("hr",schedule.punch(company,new Punch(employee,day,"in",day+"T09:12",null)));
        as("hr",schedule.punch(company,new Punch(employee,day,"out",day+"T18:00",null)));
        assertThrows(BusinessException.class, () ->
            submit("correct",Map.of("day",day,"side","下班","at",day+"T18:02")));
        assertThrows(BusinessException.class, () ->
            submit("correct",Map.of("day",day,"side","上班","at",day+"T09:10")));
        var next = "2025-04-08";
        plan(next);
        as("hr",schedule.punch(company,new Punch(employee,next,"out",next+"T18:00",null)));
        var pending = submit("correct",Map.of("day",next,"side","上班","at",next+"T09:00"));
        as("hr",schedule.punch(company,new Punch(employee,next,"in",next+"T09:01","设备同步")));
        assertThrows(BusinessException.class, () -> decide(pending,"boss","approved","已处理"));
        assertEquals(next+"T09:01",as("hr",access.context(company)
            .flatMap(c -> schedule.duty(c,employee,next))).actualIn());
    }

    @Test void warehouseBillRetainsReportFieldsWithoutArbitraryData() {
        setupCompany();
        var bill = new OfficeOperations.Bill(company,"west","purchase","PO-001",
            Map.of("amount","120","quantity","2","materialName","电缆","warehouseName","东库","internal","hidden"));
        var state = as(company+"worker",approvals.submit(bill));
        assertEquals(state.id(),as(company+"worker",approvals.submit(bill)).id());
        var values = as("hr",store.get(scope,"ticket",state.id(),Ticket.class)).values();
        assertEquals("东库",values.get("warehouseName"));
        assertEquals("电缆",values.get("materialName"));
        assertFalse(values.containsKey("internal"));
    }

    @Test void attendanceCorrectionKeepsOriginalPunchAndRestoresStatus() {
        setupCompany();
        plan(day);
        var employee = worker().id();
        assertEquals("absent",result().inStatus());
        var punch = new Punch(employee,day,"in",day+"T09:12","导入");
        as("hr",schedule.punch(company,punch));
        assertThrows(BusinessException.class, () -> as("hr",schedule.punch(company,punch)));
        assertEquals("missing",result().outStatus());
        as("hr",schedule.punch(company,new Punch(employee,day,"out",day+"T17:55",null)));
        assertEquals(12,result().lateMinutes());
        assertEquals("normal",result().outStatus());
        var request = submit("correct",Map.of("day",day,"side","上班","at",day+"T09:04"));
        assertEquals("late",result().inStatus());
        decide(request,"boss","approved","核实");
        var updated = result();
        assertEquals("normal",updated.inStatus());
        assertEquals(day+"T09:12",updated.duty().inAt());
        assertEquals(day+"T09:04",updated.duty().correctedIn());
        assertEquals(4L,as("hr",store.list(scope,"change",Change.class).count()));
    }

    @Test void personnelChangesRespectEffectiveDatesAndRetainHistory() {
        setupCompany();
        plan(day);
        plan(today());
        var confirmation = submit("confirm",Map.of("effective","2025-04-01"));
        decide(confirmation,"hr","approved","通过");
        assertEquals("2025-04-01",worker().confirmed());
        assertThrows(BusinessException.class, () -> submit("confirm",Map.of("effective",today())));
        var original = worker();
        var departure = submit("depart",Map.of("effective",today()));
        decide(departure,"hr","approved","已交接");
        assertTrue(worker().deleted());
        assertEquals(original.id(),worker().id());
        assertEquals(1,as("hr",approvals.schedules(company,"west",day,day).collectList()).size());
        assertEquals(0,as("hr",approvals.schedules(company,"west",today(),today()).collectList()).size());
        assertThrows(BusinessException.class, () -> plan(today()));
        assertThrows(BusinessException.class, () -> as(company+"worker",directory.saveStaff(company,List.of(original))));
        assertEquals(2L,as("hr",store.list(scope,"ticket",Ticket.class).count()));
    }

    @Test void shiftChangeIsAuditedAndOverlappingBatchRollsBack() {
        setupCompany();
        plan(day);
        var id = worker().id();
        var next = "2025-04-08";
        as("hr",schedule.shift(company,new Shift("late","错峰","10:00","19:00",5,5)));
        var ticket = submit("shift",Map.of("day",day,"shift","late"));
        assertEquals("normal",result().duty().shift().id());
        decide(ticket,"boss","approved","同意");
        assertEquals("late",result().duty().shift().id());
        var records = as("hr",controller().adjustments(company,"west"));
        assertEquals(1,records.size());
        assertEquals(ticket.number(),records.get(0).info().approval());
        assertEquals("联调",records.get(0).info().reason());
        assertEquals("日班",records.get(0).before());
        assertEquals("错峰",records.get(0).after());
        assertThrows(BusinessException.class, () -> as("hr",schedule.plan(company,List.of(
            new Plan(id,"west",next,"normal",null), new Plan(id,"west",day,"normal",null)))));
        assertEquals(1L,as("hr",store.duties(scope,day,next).count()));
        assertEquals(2L,as("hr",store.list(scope,"change",Change.class).count()));
    }

    @Test void manualAdjustmentIsScopedAndChecksTheOriginalShift() {
        setupCompany();
        var employee = worker().id();
        var request = new AdjustmentRequest(new Plan(employee,"west",day,normal.id(),"临时值班"),null);
        as("hr",controller().adjust(company,request));
        var rest = new Plan(employee,"west",day,TeamCalendar.REST.id(),"轮休");
        assertThrows(BusinessException.class, () -> as("hr",controller().adjust(company,new AdjustmentRequest(rest,null))));
        as("hr",controller().adjust(company,new AdjustmentRequest(rest,normal)));
        var records = as("hr",controller().adjustments(company,"west"));
        assertEquals(2,records.size());
        var change = records.stream().filter(r -> "休息".equals(r.after())).findFirst().orElseThrow();
        assertEquals("日班",change.before());
        assertEquals("物业部",change.info().department());
        assertEquals("worker",change.info().code());
        assertNull(change.info().approval());
        assertThrows(AccessDenyException.class, () -> as("hr",controller().adjustments(company,"east")));
    }

    @Test void legacyAdjustmentResolvesOperatorAndDoesNotTreatFreeTextAsApproval() {
        setupCompany();
        var old = Map.of("id","old","project","west","employee",worker().id(),"day",day,"action","adjust",
            "before","日班","after","晚班","user","hr","note","OA-123","at",1L);
        as("hr",store.put(scope,"change","old",old));
        var info = as("hr",controller().adjustments(company,"west")).get(0).info();
        assertEquals("hr本人",info.operator());
        assertEquals("OA-123",info.reason());
        assertNull(info.approval());
    }

    private OfficeController controller() {
        return new OfficeController(directory,schedule,approvals,access,store,self);
    }

    @Test void selfViewIsAlwaysPersonalEvenForAdministrativeUsers() {
        setupCompany();
        plan(day);
        var employee = worker();
        var boss = as("hr",store.list(scope,"staff",Staff.class).filter(s -> "boss".equals(s.code())).single());
        as("hr",schedule.plan(company,List.of(new Plan(boss.id(),"west",day,normal.id(),null))));
        var ticket = submit("leave",leaveValues());
        var view = as(company+"worker",controller().self(company,"west",day,day,false));
        assertEquals(employee.id(), view.me().id());
        assertEquals(List.of(employee.id()),view.records().stream().map(r -> r.duty().employee()).toList());
        assertEquals(List.of(ticket.id()),view.tickets().stream().map(Ticket::id).toList());
        assertTrue(view.flows().stream().anyMatch(f -> "leave".equals(f.kind())));
        assertEquals(1,view.shifts().size());
        var calendar = as(company+"boss",self.read(company,"west",day,day,true));
        assertEquals(List.of(boss.id()),calendar.records().stream().map(r -> r.duty().employee()).toList());
        assertTrue(calendar.tickets().isEmpty() && calendar.shifts().isEmpty() && calendar.flows().isEmpty());
        var unrelated = as(company+"lead",self.read(company,"west",day,day,false));
        assertTrue(unrelated.tickets().isEmpty() && unrelated.records().isEmpty());
        var unbound = as("unbound",self.read(company,"west",day,day,false));
        assertNull(unbound.me());
        assertNull(unbound.team());
        assertTrue(unbound.records().isEmpty());
        assertThrows(AccessDenyException.class, () -> as(company+"worker",self.read(company,"east",day,day,false)));
        assertThrows(BusinessException.class, () -> as(company+"worker",self.read(company,"west",day,"2026-01-01",false)));
    }

    @Test void personalPunchUsesBoundUserServerClockAndOriginalDutyAndDoesNotAcceptReplay() {
        setupCompany();
        var employee = worker();
        var now = java.time.LocalDateTime.now(ZONE).truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
        var start = now.minusHours(2);
        var date = start.toLocalDate().toString();
        var shift = new Shift("shift","当班",start.toLocalTime().toString(),now.plusHours(2).toLocalTime().toString(),0,0);
        var duty = new Duty(employee.id(),"west",date,shift,null,null,null,null);
        as("hr",store.put(scope,"duty",duty.key(),duty));
        var input = new OfficeSelfService.Input("west",date,"in",null,null,null,null);
        var user = company+"worker";
        assertThrows(BusinessException.class, () -> as("unbound",self.punch(company,input)));
        assertThrows(BusinessException.class, () -> as(company+"boss",self.punch(company,input)));
        assertThrows(AccessDenyException.class, () -> as(user,List.of("east"),self.punch(company,input)));
        var denied = mock(AssetsHolder.class);
        when(denied.assertPermission(eq("space"), anyCollection(), eq(CrudAssetPermission.save)))
            .thenReturn(Mono.error(new AccessDenyException.NoStackTrace()));
        assertThrows(AccessDenyException.class, () -> as(user,self.punch(company,input)
            .contextWrite(ctx -> ctx.put(AssetsHolder.class,denied))));
        var recorded = as(user,controller().personalPunch(company,input));
        assertEquals(employee.id(),recorded.employee());
        assertEquals(date,recorded.day());
        assertFalse(time(recorded.inAt()).isBefore(now));
        assertFalse(time(recorded.inAt()).isAfter(java.time.LocalDateTime.now(ZONE)));
        assertThrows(BusinessException.class, () -> as(user,self.punch(company,input)));
        assertEquals(recorded,as("hr",store.get(scope,"duty",duty.key(),Duty.class)));
        assertEquals(recorded,as(user,self.read(company,"west",date,date,true)).records().get(0).duty());
    }
    private Map<String,String> leaveValues() {
        return Map.of("type","事假","start",day+"T08:00","end",day+"T12:00","hours","99");
    }
    @Test void customCategoryFollowsPublishedVersionAndRetainsHistory() {
        setupCompany();
        var draft = new Flow(null, "值班交接", " 交接 ", "custom", projects, List.of(),
            List.of(new Node("approve","role:项目经理",null,null,null)), 0, 0);
        var first = as("hr", directory.publish(company, draft));
        var published = access.context(company).flatMap(directory::latest)
            .map(flows -> flows.stream().filter(f -> f.id().equals(first.id())).findFirst().orElseThrow());
        assertEquals("交接", as("worker", published).category());
        var change = new Flow(first.id(), first.name(), "物业", first.kind(), projects, first.fields(),
            first.nodes(), first.version(), first.published());
        as("hr", directory.publish(company, change));
        assertEquals("物业", as("worker", published).category());
        var history = access.context(company).flatMapMany(directory::versions)
            .filter(f -> f.id().equals(first.id())).map(Flow::category).collectList();
        assertTrue(as("hr", history).containsAll(List.of("交接", "物业")));
    }

    private Flow publishLeave(int version, List<Node> nodes) {
        Flow preset = Workflows.presets().stream().filter(f -> "leave".equals(f.id())).findFirst().orElseThrow();
        return as("hr",directory.publish(company,new Flow("leave",preset.name(),preset.category(),"leave",
            projects,preset.fields(),nodes,version,0)));
    }

    @Test void versionedBranchAndCopyUseSubmittedRouteAndOnlyFinalApprovalOffsetsAttendance() {
        setupCompany();
        plan(day);
        var boss = new Node("approve","role:直属主管",null,null,null);
        var branch = new Node("branch","role:人事专员","hours","2","role:项目经理");
        var copy = new Node("cc","role:人事专员",null,null,null);
        var template = publishLeave(1,List.of(boss,branch,copy));
        assertThrows(BusinessException.class, () -> publishLeave(1,List.of(boss)));
        var draft = as(company+"worker",approvals.apply(company,
            new Form(null,"leave",template.version(),"west",Map.of(),"未填完",null),true));
        assertEquals("draft",draft.status());
        assertTrue(as("hr",controller().reports(company,"west")).isEmpty());
        assertTrue(as("hr",controller().all(company,"west")).isEmpty());
        var form = new Form(draft.id(),"leave",template.version(),"west",leaveValues(),"事假",null);
        assertThrows(BusinessException.class, () -> as(company+"lead",approvals.apply(company,form,false)));
        var ticket = as(company+"worker",approvals.apply(company,form,false));
        assertEquals(draft.id(),ticket.id());
        assertEquals("3",ticket.values().get("hours"));
        assertEquals(company+"lead",ticket.route().get(1).userId());
        assertThrows(BusinessException.class, () -> decide(ticket,"lead","approved","越级"));
        assertThrows(BusinessException.class, () -> decide(ticket,"boss","rejected",""));
        assertThrows(BusinessException.class, () -> as(company+"worker",approvals.apply(company,form,false)));
        publishLeave(2,List.of(boss));
        var first = decide(ticket,"boss","approved","通过");
        assertEquals("pending",first.status());
        assertNull(OfficeController.Summary.from(first,false).finishedAt());
        assertEquals(0,result().leaveMinutes());
        assertFalse(first.seenBy(company+"hr"));
        assertThrows(BusinessException.class, () -> decide(ticket,"boss","approved","重复点击"));
        var last = decide(first,"lead","approved","同意");
        assertEquals("approved",last.status());
        assertEquals(2,last.flow().version());
        assertTrue(last.seenBy(company+"hr"));
        assertEquals(List.of("approved","approved","cc"),last.history().stream().map(Log::action).toList());
        assertEquals(180,result().leaveMinutes());
        assertEquals(day+"T12:00",result().start());
        var report = as("hr",controller().reports(company,"west")).get(0);
        assertEquals("approved",report.status());
        assertEquals(last.flow().category(),report.category());
        assertEquals(last.employee(),report.employee());
        assertEquals(last.history().get(1).at(),report.finishedAt());
        assertNull(report.detail());
        assertEquals(last,OfficeController.Summary.from(last,true).detail());
    }

    @Test void rejectedAndRevokedLeaveNeverOffsetWorkOrBlockResubmission() {
        setupCompany();
        plan(day);
        var first = submit("leave",leaveValues());
        assertThrows(BusinessException.class, () -> submit("leave",leaveValues()));
        assertThrows(BusinessException.class, () -> decide(first,"boss","revoked",""));
        assertEquals("revoked",decide(first,"worker","revoked","").status());
        var second = submit("leave",leaveValues());
        assertEquals("rejected",decide(second,"boss","rejected","资料不全").status());
        assertEquals(0,result().leaveMinutes());
        assertEquals("absent",result().inStatus());
        var full = submit("leave",Map.of("type","年假","start",day+"T08:00","end",day+"T19:00"));
        assertEquals("9",full.values().get("hours"));
        decide(full,"boss","approved","同意");
        assertEquals(540,result().leaveMinutes());
        assertEquals("leave",result().inStatus());
        assertEquals("leave",result().outStatus());
        var reports = as("hr",controller().reports(company,"west"));
        assertEquals(3,reports.size());
        for (var row : reports) {
            if ("revoked".equals(row.status())) assertNull(row.finishedAt());
            else assertNotNull(row.finishedAt());
        }
    }

    @Test void unboundStaffMissingReviewersAndOutOfScopeRequestsCannotCreateTickets() {
        setupCompany();
        plan(day);
        var form = new Form(null,"leave",1,"west",leaveValues(),"联调",null);
        assertThrows(BusinessException.class, () -> as("unbound",approvals.apply(company,form,true)));
        assertThrows(AccessDenyException.class, () -> as("hr",controller().view(company,"east",day,day)));
        assertThrows(AccessDenyException.class, () -> as("hr",controller().reports(company,"east")));
        assertThrows(AccessDenyException.class, () -> as("hr",controller().all(company,"east")));
        var template = publishLeave(1,List.of(new Node("approve","role:不存在的岗位",null,null,null)));
        var missing = new Form(null,"leave",template.version(),"west",leaveValues(),"联调",null);
        assertThrows(BusinessException.class, () -> as(company+"worker",approvals.apply(company,missing,false)));
        assertEquals(0L,as("hr",store.list(scope,"ticket",Ticket.class).count()));
    }

    @Test void duplicateImportAndConflictingGroupsCannotPartiallyPersist() {
        setupCompany();
        var first = new Staff(null,"new","新增员工",null,null,"一线客服","2025-01-01",null,projects,null,null);
        var duplicate = new Staff(null,"worker","重复员工",null,null,"客服","2025-01-01",null,projects,null,null);
        assertThrows(BusinessException.class, () -> as("hr",directory.saveStaff(company,List.of(first,duplicate))));
        assertEquals(4L,as("hr",store.list(scope,"staff",Staff.class).count()));
        var team = new Team(null,"客服组","west",List.of(worker().id()),normal.id());
        as("hr",schedule.team(company,team));
        assertThrows(BusinessException.class, () -> as("hr",schedule.team(company,team)));
        assertEquals(1L,as("hr",store.list(scope,"team",Team.class).count()));
    }

    @Test void groupRulesTransferMembersAndKeepPersonalPlans() {
        setupCompany();
        var person = worker().id();
        var tomorrow = date(today()).plusDays(1).toString();
        plan(tomorrow);
        var policy = new TeamPolicy("fixed",java.util.Collections.nCopies(7,normal.id()),false,List.of(),
            List.of(new TeamPolicy.Place("办公室",100)),List.of(),10,6,"05:00",10,0);
        var first = as("hr",schedule.team(company,new Team(null,"客服","west",List.of(person),normal.id(),policy,null,false)));
        var generated = as("hr",TeamCalendar.duties(store,scope,today(),tomorrow).sort(
            java.util.Comparator.comparing(Duty::day)).collectList());
        assertEquals(2,generated.size());
        assertEquals(10,generated.get(0).shift().late());
        assertEquals(5,generated.get(1).shift().late());
        as("hr",schedule.team(company,new Team(null,"工程","west",List.of(person),normal.id(),policy,null,false)));
        assertEquals(List.of(),as("hr",store.get(scope,"team",first.id(),Team.class)).members());
        assertThrows(BusinessException.class,() -> as("hr",schedule.team(company,first)));
        assertEquals(1L,as("hr",TeamCalendar.duties(store,scope,today(),today()).count()));
    }

    @Test void legacyShiftAndDutySnapshotsKeepGraceWithoutAbsenceThresholds() {
        setupCompany();
        var legacy = Map.of("id","legacy","name","原班次","start","08:00","end","17:00","late",5,"early",6);
        as("hr",store.put(scope,"shift","legacy",legacy));
        as("hr",store.put(scope,"duty","old",Map.of("employee","test","project","west","day",day,"shift",legacy)));
        var saved = as("hr",store.get(scope,"shift","legacy",Shift.class));
        assertEquals(5,saved.late());
        assertEquals(6,saved.early());
        assertEquals(0,saved.absentLate());
        assertEquals(0,saved.absentEarly());
        assertEquals("05:00",saved.cut());
        assertEquals(saved,as("hr",store.get(scope,"duty","old",Duty.class)).shift());
    }

    @Test void shiftImportsAreAtomicAndEditsRefreshTeamCalendars() {
        setupCompany();
        var night = new Shift(null,"夜班","20:00","06:00",5,5);
        var conflict = new Shift(null,"日班","10:00","18:00",5,5);
        assertThrows(BusinessException.class,() -> as("hr",schedule.importShifts(company,List.of(night,conflict))));
        assertEquals(1L,as("hr",store.list(scope,"shift",Shift.class).count()));
        assertEquals(1,as("hr",schedule.importShifts(company,List.of(night,night))).size());
        var policy = new TeamPolicy("fixed",java.util.Collections.nCopies(7,normal.id()),false,List.of(),
            List.of(new TeamPolicy.Place("前台",100)),List.of(),5,5,"05:00",0,0);
        as("hr",schedule.team(company,new Team(null,"测试","west",List.of(worker().id()),normal.id(),policy,null,false)));
        var mismatch = new Shift("normal","日班","08:00","18:00",5,5,"工程部",null,null,20,30,"04:00");
        assertThrows(BusinessException.class,() -> as("hr",schedule.shift(company,mismatch)));
        assertEquals("09:00",as("hr",store.get(scope,"shift","normal",Shift.class)).start());
        var edited = new Shift("normal","日班","08:00","18:00",5,5,"物业部","12:00","13:00",20,30,"04:00");
        as("hr",schedule.shift(company,edited));
        var duty = as("hr",TeamCalendar.duties(store,scope,today(),today()).single());
        assertEquals(edited,duty.shift());
    }

    @Test void defaultGroupFollowsEnrollmentAndProjectChange() {
        setupCompany();
        var members = as("hr",store.list(scope,"staff",Staff.class).map(Staff::id).collectList());
        var policy = new TeamPolicy("fixed",java.util.Collections.nCopies(7,normal.id()),false,List.of(),
            List.of(new TeamPolicy.Place("前台",100)),List.of(),5,5,"05:00",0,0);
        var team = as("hr",schedule.team(company,new Team(null,"其他人员","west",members,normal.id(),policy,null,true)));
        var person = as("hr",directory.saveStaff(company,List.of(new Staff(null,"new","新员工",null,"客服部",
            "客服",today(),null,projects,null,null)))).get(0);
        var duties = TeamCalendar.duties(store,scope,today(),today()).filter(d -> person.id().equals(d.employee()));
        assertEquals(1L,as("hr",duties.count()));
        var both = List.of("west","east");
        as("hr",both,directory.company(new Company(company,company,both)));
        as("hr",both,directory.saveStaff(company,List.of(new Staff(person.id(),"new","新员工",null,"客服部",
            "客服",today(),null,List.of("east"),null,null))));
        assertEquals(0L,as("hr",duties.count()));
        assertEquals(members.size(),as("hr",store.get(scope,"team",team.id(),Team.class)).members().size());
    }

    @Test void sameEmployeeCanServeTwoProjectsButCannotWorkTwiceOrUseOneLeaveAcrossBoth() {
        setupCompany();
        var both = List.of("west","east");
        var s = worker();
        as("hr",both,directory.company(new Company(company,company,both)));
        var transferred = new Staff(s.id(),s.code(),s.name(),null,s.department(),s.job(),s.joined(),
            s.userId(),both,null,null);
        as(s.userId(),both,directory.saveStaff(company,List.of(transferred)));
        plan(day);
        var duplicate = new Plan(s.id(),"east",day,"normal","跨区调班");
        assertThrows(BusinessException.class, () -> as("hr",both,schedule.plan(company,List.of(duplicate))));
        var next = "2025-04-08";
        var east = new Plan(s.id(),"east",next,"normal",null);
        assertThrows(AccessDenyException.class, () -> as("hr",schedule.plan(company,List.of(east))));
        as("hr",both,schedule.plan(company,List.of(east)));
        var westView = as("hr",controller().view(company,"west",day,next));
        assertEquals(1,westView.records().size());
        assertEquals(day,westView.records().get(0).duty().day());
        assertTrue(westView.staff().stream().allMatch(p -> p.projects().equals(List.of("west"))));
        var eastView = as("hr",both,controller().view(company,"east",day,next));
        assertEquals(1,eastView.records().size());
        assertEquals(next,eastView.records().get(0).duty().day());
        var leave = new Form(null,"leave",1,"west",Map.of("type","事假",
            "start",day+"T10:00","end",next+"T12:00"),"跨小区请假",null);
        BusinessException error = assertThrows(BusinessException.class,
            () -> as(s.userId(),both,approvals.apply(company,leave,false)));
        assertEquals("error.property_oa_other_project",error.getMessage());
        assertTrue(as("hr",controller().all(company,"west")).isEmpty());
    }

    @Test void historicalDutyInAnotherProjectDoesNotInheritLeave() {
        setupCompany();
        var both = List.of("west","east");
        var s = worker();
        as("hr",both,directory.company(new Company(company,company,both)));
        as(s.userId(),both,directory.saveStaff(company,List.of(new Staff(s.id(),s.code(),s.name(),null,
            s.department(),s.job(),s.joined(),s.userId(),both,null,null))));
        plan(day);
        var next = "2025-04-08";
        var leave = submit("leave",Map.of("type","事假","start",day+"T09:00","end",next+"T18:00"));
        decide(leave,"boss","approved","同意");
        var plan = new Plan(s.id(),"east",next,"normal",null);
        assertThrows(BusinessException.class, () -> as("hr",both,schedule.plan(company,List.of(plan))));
        // Simulate a historical duty predating roster conflict checks.
        var duty = new Duty(s.id(),"east",next,normal,null,null,null,null);
        as("hr",both,store.put(scope,"duty",duty.key(),duty));
        assertEquals(540,result().leaveMinutes());
        var east = as("hr",both,controller().view(company,"east",next,next));
        assertEquals(0,east.records().get(0).leaveMinutes());
        assertEquals("absent",east.records().get(0).inStatus());
    }

    @Test void leaveRecalculatesOnlyAfterFinalDecisionAndIsIsolated() {
        var scope = new OfficeStore.Scope("tenant","company");
        var day = "2025-05-01";
        var project = "west";
        var employee = new Staff("e","01","甲",null,null,"员工","2024-01-01","a",List.of(project),null,null);
        var boss = new Staff("b","02","乙",null,null,"直属主管","2024-01-01","b",List.of(project),null,null);
        var shift = new Shift("s","白班","09:00","18:00",5,5);
        var duty = new Duty("e",project,day,shift,null,null,null,null);
        var init = store.put(scope.directory(),"company","company",new Company("company","物业",List.of(project)))
            .then(store.put(scope,"staff","e",employee)).then(store.put(scope,"staff","b",boss))
            .then(store.put(scope,"duty",duty.key(),duty));
        var request = new Form(null,"leave",1,project,Map.of("type","事假","start",day+"T08:00",
            "end",day+"T12:00","hours","999"),"测试",null);
        var c = new Context(actor("a"),new Company("company","物业",List.of(project)));
        var result = init.then(approvals.apply("company",request,false))
            .doOnNext(t -> assertEquals("3",t.values().get("hours")))
            .flatMap(t -> schedule.records(c,project,day,day).single()
                .doOnNext(r -> assertEquals(0,r.leaveMinutes()))
                .then(approvals.decide("company",new Action(t.id(),0,"approved","同意"))
                    .contextWrite(ctx -> ctx.put("actor","b"))))
            .then(schedule.records(c,project,day,day).single());
        StepVerifier.create(result).assertNext(r -> assertEquals(180,r.leaveMinutes())).expectComplete().verify(WAIT);
        StepVerifier.create(store.list(new OfficeStore.Scope("other","company"),"ticket",Ticket.class))
            .expectComplete().verify(WAIT);
        StepVerifier.create(store.list(new OfficeStore.Scope("tenant","other"),"staff",Staff.class))
            .expectComplete().verify(WAIT);
        StepVerifier.create(approvals.apply("company",request,false))
            .expectError(org.hswebframework.web.exception.BusinessException.class).verify(WAIT);
        StepVerifier.create(approvals.apply("company",new Form(null,"leave",1,"east",request.values(),"",null),false))
            .expectError(AccessDenyException.class).verify(WAIT);
    }

    private static Actor actor(String id) {
        return actor(id,List.of("west"));
    }
    private static Actor actor(String id, List<String> allowed) {
        var user = new SimpleUser();
        user.setId(id);
        user.setName(id+"本人");
        var auth = org.mockito.Mockito.mock(SimpleAuthentication.class);
        org.mockito.Mockito.when(auth.getUser()).thenReturn(user);
        for (String action : List.of("apply", "review", "schedule")) {
            org.mockito.Mockito.when(auth.hasPermission("property-oa", action)).thenReturn(true);
        }
        return new Actor("tenant",auth,allowed.stream().map(project -> new PropertyProjectInfo(project,project)).toList());
    }

    @SpringBootConfiguration
    @org.springframework.context.annotation.Import({OfficeStore.class, OfficeDirectory.class, OfficeSchedule.class,
        OfficeApprovals.class, OfficeNotifications.class, OfficeSelfService.class})
    @EnableTransactionManagement(proxyTargetClass = true)
    @EnableEasyormRepository("org.jetlinks.pro.property.oa.entity")
    @ImportAutoConfiguration({EasyormConfiguration.class, R2dbcSqlExecutorConfiguration.class,
        R2dbcAutoConfiguration.class, R2dbcTransactionManagerAutoConfiguration.class,
        TransactionAutoConfiguration.class, ValidationAutoConfiguration.class, EntityFactoryConfiguration.class})
    static class Config {
        @Bean ObjectMapper mapper() { return new ObjectMapper(); }
        @Bean OfficeAccess access(OfficeStore store) {
            return new OfficeAccess(store) {
                @Override Mono<Actor> actor() {
                    return Mono.deferContextual(ctx -> Mono.just(OfficePersistenceTest.actor(
                        ctx.getOrDefault("actor","a"),ctx.getOrDefault("allowedProjects",List.of("west")))));
                }
            };
        }
    }
}
