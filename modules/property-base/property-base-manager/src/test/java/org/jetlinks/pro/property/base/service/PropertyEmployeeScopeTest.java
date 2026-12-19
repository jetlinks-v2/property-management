package org.jetlinks.pro.property.base.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Set;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.Dimension;
import org.hswebframework.web.authorization.simple.SimpleUser;
import org.jetlinks.pro.property.base.command.*;
import org.jetlinks.pro.property.base.user.PropertyEmployeeInfo;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class PropertyEmployeeScopeTest {
    private static SaasPersonSource.Reference ref(String id) {
        var r = new SaasPersonSource.Reference();
        r.setId(id);
        return r;
    }

    @Test
    void onlyActiveInternalPeopleInDirectOrganizationsWithEnabledAccounts() {
        var row = new SaasPersonSource.Detail();
        row.setId("p");
        row.setDeparted(false);
        row.setOrganizations(List.of(ref("org"), ref("org"), ref("other")));
        row.setTypes(List.of(ref("builtin:employee")));
        var account = new SaasPersonSource.Account();
        account.setId("u");
        account.setStatus((byte) 1);
        row.setAccounts(List.of(account));
        var orgs = Set.of("org");
        var result = SaasPersonSource.employee(row, orgs).orElseThrow();
        assertEquals("p", result.id());
        assertEquals(List.of("u"), result.userIds());
        assertEquals(List.of("org"), result.organizationIds());
        assertTrue(SaasPersonSource.employee(row, Set.of("parent")).isEmpty());
        account.setStatus((byte) 0);
        assertTrue(SaasPersonSource.employee(row, orgs).isEmpty());
        account.setStatus((byte) 1);
        row.setDeparted(true);
        assertTrue(SaasPersonSource.employee(row, orgs).isEmpty());
        row.setDeparted(false);
        row.setTypes(List.of(ref("external")));
        assertTrue(SaasPersonSource.employee(row, orgs).isEmpty());
    }

    @Test
    void currentRequiresExactPersonAndLinkedLogin() {
        var source = mock(SaasPersonSource.class);
        var scope = mock(ArchiveScope.class);
        var auth = mock(Authentication.class);
        var user = new SimpleUser();
        user.setId("login");
        when(auth.getUser()).thenReturn(user);
        var person = mock(Dimension.class);
        when(person.getId()).thenReturn("p");
        when(auth.getDimensions("person")).thenReturn(List.of(person));
        when(scope.authenticated()).thenReturn(Mono.just(auth));
        when(scope.employeeOrganizations("root")).thenReturn(Mono.just(Set.of("org")));
        var staff = new PropertyEmployeeInfo("p","staff",null,List.of("org"),"name",List.of("login"));
        when(source.employees(Set.of("org"),List.of("p"))).thenReturn(Flux.just(staff,staff));
        var command = new GetCurrentPropertyEmployeeCommand();
        command.setProjectId("root");
        var employees = new PropertyEmployeeCommandSupport(source, scope);
        assertEquals("p", employees.current(command).block().id());
        user.setId("another");
        assertTrue(employees.current(command).blockOptional().isEmpty());
    }
}
