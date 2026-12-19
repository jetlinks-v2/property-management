package org.jetlinks.pro.property.oa;

import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.jetlinks.pro.property.oa.Office.*;
import static org.jetlinks.pro.property.oa.OfficeAccess.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class WorkforceReportTest {
    private final OfficeStore store = mock(OfficeStore.class);
    private final SimpleAuthentication auth = mock(SimpleAuthentication.class);
    private final Actor actor = new Actor("tenant", auth, List.of(new PropertyProjectInfo("a", "A"),
        new PropertyProjectInfo("b", "B")));
    private final LocalDateTime now = LocalDateTime.parse("2026-12-17T11:00");
    private final String day = now.toLocalDate().toString();
    private final Shift shift = new Shift("d", "日班", "09:00", "18:00", 0, 0);

    private Staff staff(String id, String user, String... projects) {
        return new Staff(id, id, id, null, null, null, day, user, List.of(projects), null, null);
    }

    private Ticket leave(String person, String end, String status) {
        var flow = new Flow("leave", "请假", "", "leave", List.of("a"), List.of(), List.of(), 1, 0);
        return new Ticket(person, person, "a", person, person, person, flow,
            Map.of("start", day + "T09:00", "end", day + "T" + end), null, null,
            List.of(), 0, status, List.of(), 0);
    }

    private void setup(Company company, Flux<Staff> staff, Flux<Duty> duties, Flux<Ticket> tickets) {
        var scope = new OfficeStore.Scope(actor.tenant(), company.id());
        when(store.list(scope, "staff", Staff.class)).thenReturn(staff);
        when(store.list(scope, "team-day", TeamCalendar.class)).thenReturn(Flux.empty());
        when(store.duties(scope, day, day)).thenReturn(duties);
        when(store.list(scope, "ticket", Ticket.class)).thenReturn(tickets);
    }

    @Test void countsPeopleOnceAndExcludesHiddenProjectsRestAndFullLeave() {
        when(auth.hasPermission("property-oa", "reports")).thenReturn(true);
        var first = new Company("1", "1", List.of("a", "b", "hidden"));
        var second = new Company("2", "2", List.of("b"));
        when(store.list(actor.directory(), "company", Company.class))
            .thenReturn(Flux.just(first, second, new Company("3", "3", List.of("hidden"))));
        setup(first, Flux.just(staff("late", "user", "a", "b"), staff("rest", null, "a"),
            staff("full", null, "a"), staff("part", null, "a"), staff("corrected", null, "b"),
            staff("mixed", null, "a", "hidden"), staff("private", null, "hidden"),
            new Staff("gone", "", "", null, null, null, day, null, List.of("a"), null, day),
            new Staff("future", "", "", null, null, null, "2026-12-18", null, List.of("a"), null, null)),
            Flux.just(new Duty("late", "a", day, shift, day + "T10:05", null, null, null),
                new Duty("rest", "a", day, TeamCalendar.REST, null, null, null, null),
                new Duty("full", "a", day, shift, null, null, null, null),
                new Duty("part", "a", day, shift, null, null, null, null),
                new Duty("corrected", "b", day, shift, null, null, day + "T09:00", null),
                new Duty("mixed", "hidden", day, shift, day + "T09:00", null, null, null)),
            Flux.just(leave("full", "18:00", "approved"), leave("part", "10:00", "approved"),
                leave("late", "18:00", "pending")));
        setup(second, Flux.just(staff("another", "user", "b"), staff("rest", null, "b")),
            Flux.just(new Duty("another", "b", day, shift, null, null, null, null)), Flux.empty());
        StepVerifier.create(WorkforceReport.read(store, actor, now))
            .expectNext(new WorkforceReport(day, 7, 3, 2)).verifyComplete();
    }

    @Test void requiresReportPermissionAndDoesNotReadOutsideAuthorizedProjects() {
        assertThrows(AccessDenyException.class, () -> WorkforceReport.read(store, actor, now));
        verifyNoInteractions(store);
        when(auth.hasPermission("property-oa", "reports")).thenReturn(true);
        when(store.list(actor.directory(), "company", Company.class))
            .thenReturn(Flux.just(new Company("3", "3", List.of("hidden"))));
        StepVerifier.create(WorkforceReport.read(store, actor, now))
            .expectNext(new WorkforceReport(day, 0, 0, 0)).verifyComplete();
        verify(store).list(actor.directory(), "company", Company.class);
        verifyNoMoreInteractions(store);
    }
}
