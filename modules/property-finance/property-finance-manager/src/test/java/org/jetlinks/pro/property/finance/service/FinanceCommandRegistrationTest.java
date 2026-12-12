package org.jetlinks.pro.property.finance.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.hswebframework.web.api.crud.entity.PagerResult;
import org.jetlinks.core.command.CommandSupport;
import org.jetlinks.pro.command.CommandSupportManagerProvider;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.command.register.CommandServiceEndpointRegister;
import org.jetlinks.pro.property.base.command.QueryPropertyEmployeePageCommand;
import org.jetlinks.pro.property.base.command.QueryPropertyProjectCommand;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.jetlinks.pro.property.base.user.PropertyEmployeeInfo;
import org.jetlinks.pro.property.finance.command.ApplyFinanceContractsCommand;
import org.jetlinks.pro.property.finance.command.FinanceContractCommandSupport;
import org.jetlinks.pro.property.finance.command.FinanceContractReportCommandSupport;
import org.jetlinks.pro.property.finance.command.QueryFinanceContractReportCommand;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 使用真实平台注册器复现本地收费命令遮蔽远程基础项目服务的故障。 */
class FinanceCommandRegistrationTest {
    @Test
    void financeCandidatesRequestCustomerSpacesWhileContractSourceKeepsAllLevels() {
        var providers = CommandSupportManagerProvider.supports;
        var previous = providers.get("propertyService").orElse(null);
        var remote = mock(CommandSupport.class);
        when(remote.execute(any(org.jetlinks.pro.property.base.command.QueryPropertyHousesCommand.class)))
                .thenAnswer(call -> {
                    org.jetlinks.pro.property.base.command.QueryPropertyHousesCommand command = call.getArgument(0);
                    assertTrue(command.isCustomerBound());
                    assertEquals("project", command.getProjectId());
                    assertEquals("building", command.getSpaceId());
                    return Mono.just(new org.jetlinks.pro.property.base.archive.PropertyHousePage(0, 0, 200, java.util.List.of()));
                });
        var modes = new java.util.ArrayList<Boolean>();
        when(remote.execute(any(org.jetlinks.pro.property.base.command.QueryPropertySpaceNodesCommand.class)))
                .thenAnswer(call -> {
                    org.jetlinks.pro.property.base.command.QueryPropertySpaceNodesCommand command = call.getArgument(0);
                    modes.add(command.isCustomerBound());
                    assertEquals("project", command.getProjectId());
                    return Mono.just(java.util.List.<org.jetlinks.pro.property.base.archive.PropertySpaceInfo>of());
                });
        try {
            providers.register("propertyService", new CommandSupportManagerProvider() {
                @Override
                public String getProvider() { return "propertyService"; }

                @Override
                public Mono<? extends CommandSupport> getCommandSupport(String module, Map<String, Object> options) {
                    return Mono.just(remote);
                }
            });
            StepVerifier.create(new HouseArchiveSource().houses("project", "building", null, 0, 200))
                    .assertNext(page -> assertEquals(0, page.total())).verifyComplete();
            StepVerifier.create(new ActivitySource(mock(SubjectDictionaryService.class)).spaces("project"))
                    .assertNext(rows -> assertTrue(rows.isEmpty())).verifyComplete();
            StepVerifier.create(new ContractSpaceSource().spaces("project"))
                    .assertNext(rows -> assertTrue(rows.isEmpty())).verifyComplete();
            assertEquals(java.util.List.of(true, false), modes);
        } finally {
            providers.unregister("propertyService");
            if (previous != null) providers.register("propertyService", previous);
        }
    }

    @Test
    void allocationRecipientSearchAndSubmitUseTheProjectEmployeeDirectory() {
        var remote = mock(CommandSupport.class);
        doAnswer(call -> {
            QueryPropertyEmployeePageCommand command = call.getArgument(0);
            if (!"space-root".equals(command.getProjectId())) return Mono.just(PagerResult.empty());
            var query = command.getQuery();
            var employee = new PropertyEmployeeInfo("employee", "Employee", null, List.of("org"), "account");
            return Mono.just(PagerResult.of(1, List.of(employee), query));
        }).when(remote).execute(any(QueryPropertyEmployeePageCommand.class));
        try (var providers = mockStatic(CommandSupportManagerProviders.class)) {
            providers.when(() -> CommandSupportManagerProviders.getCommandSupport(
                    QueryPropertyEmployeePageCommand.SERVICE_ID)).thenReturn(Mono.just(remote));
            var source = new AllocationRecipientSource();
            StepVerifier.create(source.require("space-root", "employee"))
                    .expectNext(new AllocationRecipientSource.Recipient("employee", "account", "Employee"))
                    .verifyComplete();
            StepVerifier.create(source.options("outside", 0, 20, null))
                    .assertNext(page -> assertEquals(0, page.getTotal())).verifyComplete();
        }
    }

    @Test
    void localFinanceCommandsKeepRemoteBaseProjectReachable() {
        var providers = CommandSupportManagerProvider.supports;
        var previous = new LinkedHashMap<String, CommandSupportManagerProvider>();
        for (String service : new String[] {
            QueryPropertyProjectCommand.SERVICE_ID,
            ApplyFinanceContractsCommand.SERVICE_ID,
            QueryFinanceContractReportCommand.SERVICE_ID
        }) {
            String provider = service.split(":", 2)[0];
            if (!previous.containsKey(provider)) {
                previous.put(provider, providers.get(provider).orElse(null));
            }
        }
        var remote = mock(CommandSupport.class);
        when(remote.execute(any(QueryPropertyProjectCommand.class)))
                .thenAnswer(call -> {
                    QueryPropertyProjectCommand command = call.getArgument(0);
                    return Mono.just(new PropertyProjectInfo(command.getProjectId(), "测试项目", command.getProjectId()));
                });
        try (var context = new GenericApplicationContext()) {
            providers.register("propertyService", new CommandSupportManagerProvider() {
                @Override
                public String getProvider() {
                    return "propertyService";
                }

                @Override
                public Mono<? extends CommandSupport> getCommandSupport(
                        String module, Map<String, Object> options) {
                    return "project".equals(module) ? Mono.just(remote) : Mono.empty();
                }
            });
            context.registerBean(FinanceContractCommandSupport.class,
                    () -> new FinanceContractCommandSupport(mock(ContractMirrorService.class)));
            context.registerBean(FinanceContractReportCommandSupport.class,
                    () -> new FinanceContractReportCommandSupport(mock(ContractReportService.class)));
            context.refresh();
            var register = new CommandServiceEndpointRegister();
            register.setApplicationContext(context);
            register.afterSingletonsInstantiated();

            var command = new QueryPropertyProjectCommand();
            command.setProjectId("project-a");
            StepVerifier.create(CommandSupportManagerProviders
                            .getCommandSupport(QueryPropertyProjectCommand.SERVICE_ID)
                            .flatMap(support -> support.execute(command)))
                    .assertNext(project -> assertEquals("project-a", project.id()))
                    .verifyComplete();
            for (String service : new String[] {
                ApplyFinanceContractsCommand.SERVICE_ID,
                QueryFinanceContractReportCommand.SERVICE_ID
            }) {
                StepVerifier.create(CommandSupportManagerProviders.getCommandSupport(service))
                        .expectNextCount(1)
                        .verifyComplete();
            }
            verify(remote).execute(command);
        } finally {
            previous.forEach((id, provider) -> {
                providers.unregister(id);
                if (provider != null) providers.register(id, provider);
            });
        }
    }
}
