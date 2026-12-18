package org.jetlinks.pro.smartpark.repair.service;

import org.hswebframework.ezorm.core.param.Term;
import org.hswebframework.ezorm.rdb.mapping.ReactiveQuery;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.User;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.scope.AssetScope;
import org.jetlinks.pro.assets.scope.AssetScopeContext;
import org.jetlinks.pro.authorize.BusinessApplicationDimension;
import org.jetlinks.pro.smartpark.repair.entity.RepairExportEntity;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import java.util.List;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepairExportScopeTest {
    private final RepairContext context=new RepairContext("tenant","application","employee","员工");

    @Test void queryPermissionAllowsHistoryButDoesNotAuthorizeDownload() {
        var authentication=mock(Authentication.class);
        var holder=mock(AssetsHolder.class);
        var user=mock(User.class);
        when(user.getId()).thenReturn(context.userId());
        when(authentication.getUser()).thenReturn(user);
        var repository=mock(RepairExportRepository.class);
        var creatorQuery=mock(ReactiveQuery.class,RETURNS_SELF);
        var scope=AssetScope.of(BusinessApplicationDimension.TYPE,"application");
        var active=AssetScopeContext.of(scope);
        when(authentication.hasPermission("repair-order","query")).thenReturn(true);
        doReturn(creatorQuery).when(repository).createQuery();
        var ownExport=new RepairExportEntity();
        ownExport.setCreatorId(context.userId());
        var otherExport=new RepairExportEntity();
        otherExport.setCreatorId("other-employee");
        when(creatorQuery.fetch()).thenReturn(Flux.just(ownExport,otherExport));
        try(var assets=mockStatic(AssetsHolder.class)) {
            assets.when(AssetsHolder::currentReactive).thenReturn(Mono.just(holder));
            var service=new RepairExportScope(repository);
            var query=new QueryParamEntity();
            StepVerifier.create(service.inject(query,context,"query")
                .contextWrite(AssetScopeContext.replace(active))
                .contextWrite(reactor.util.context.Context.of(Authentication.class,authentication))).assertNext(scoped -> {
                var terms=scoped.getTerms().stream().flatMap(RepairExportScopeTest::leafTerms).toList();
                assertTrue(terms.stream().anyMatch(term ->
                    "applicationId".equals(term.getColumn()) && "application".equals(term.getValue())),terms::toString);
                assertTrue(terms.stream().anyMatch(term ->
                    "tenantId".equals(term.getColumn()) && "tenant".equals(term.getValue())),terms::toString);
                var creatorTerms=terms.stream().filter(term -> "creatorId".equals(term.getColumn())).toList();
                assertEquals(1,creatorTerms.size());
                assertEquals("in",creatorTerms.get(0).getTermType());
                assertEquals(List.of(context.userId()),creatorTerms.get(0).getValue());
            }).verifyComplete();
            var otherApp = AssetScopeContext.of(AssetScope.of(BusinessApplicationDimension.TYPE,"other"));
            StepVerifier.create(service.inject(query,context,"query")
                .contextWrite(AssetScopeContext.replace(otherApp))
                .contextWrite(reactor.util.context.Context.of(Authentication.class,authentication)))
                .expectError(AccessDenyException.class).verify();
            when(authentication.hasPermission("repair-order","query")).thenReturn(false);
            StepVerifier.create(service.inject(query,context,"query")
                .contextWrite(AssetScopeContext.replace(active))
                .contextWrite(reactor.util.context.Context.of(Authentication.class,authentication)))
                .expectError(AccessDenyException.class).verify();
            StepVerifier.create(service.inject(query,context,"export")
                .contextWrite(AssetScopeContext.replace(active))
                .contextWrite(reactor.util.context.Context.of(Authentication.class,authentication)))
                .expectError(AccessDenyException.class).verify();
        }
    }

    private static Stream<Term> leafTerms(Term term) {
        return term.getTerms().isEmpty()?Stream.of(term):term.getTerms().stream().flatMap(RepairExportScopeTest::leafTerms);
    }

    @Test void downloadRequiresCurrentApplicationAndExportAction() {
        var authentication=mock(Authentication.class);var holder=mock(AssetsHolder.class);
        var user=mock(User.class);
        when(user.getId()).thenReturn(context.userId());
        when(authentication.getUser()).thenReturn(user);
        var active=AssetScopeContext.of(AssetScope.of(BusinessApplicationDimension.TYPE,context.applicationId()));
        var otherApp=AssetScopeContext.of(AssetScope.of(BusinessApplicationDimension.TYPE,"other"));
        var identity=reactor.util.context.Context.of(Authentication.class,authentication);
        when(authentication.hasPermission("repair-order","export")).thenReturn(true);
        try(var assets=mockStatic(AssetsHolder.class)) {
            assets.when(AssetsHolder::currentReactive).thenReturn(Mono.just(holder));
            var service=new RepairExportScope(mock(RepairExportRepository.class));
            StepVerifier.create(service.holder(context).contextWrite(AssetScopeContext.replace(active)).contextWrite(identity))
                .expectNext(holder).verifyComplete();
            StepVerifier.create(service.holder(context).contextWrite(AssetScopeContext.replace(otherApp)).contextWrite(identity))
                .expectError(AccessDenyException.class).verify();
            StepVerifier.create(service.holder(context).contextWrite(AssetScopeContext.replace(active)))
                .expectError(AccessDenyException.class).verify();
            when(authentication.hasPermission("repair-order","export")).thenReturn(false);
            StepVerifier.create(service.holder(context).contextWrite(AssetScopeContext.replace(active)).contextWrite(identity))
                .expectError(AccessDenyException.class).verify();
        }
    }
}
