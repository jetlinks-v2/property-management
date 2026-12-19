package org.jetlinks.pro.property.finance.service;

import org.jetlinks.pro.tenant.holder.TenantHolder;
import org.jetlinks.pro.property.base.scope.PropertyPartition;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.exception.UnAuthorizedException;
import org.hswebframework.web.authorization.simple.*;
import org.jetlinks.pro.assets.scope.AssetScope;
import org.jetlinks.pro.assets.scope.AssetScopeContext;
import org.junit.jupiter.api.Test;

import reactor.test.StepVerifier;
import reactor.util.context.Context;

import java.util.List;
import java.util.Map;
import java.util.Set;

class OwnerApplicationScopeTest {
    private String previousMode;

    @org.junit.jupiter.api.BeforeEach
    void standaloneMode() {
        previousMode = System.setProperty("property.standalone", "true");
    }

    @org.junit.jupiter.api.AfterEach
    void resetMode() {
        if (previousMode == null) System.clearProperty("property.standalone");
        else System.setProperty("property.standalone", previousMode);
    }

    @Test
    void financeChecksPartitionBeforeAcceptingApplication() {
        var member = auth("charge-a", "property-finance-owner", Set.of("query"));
        var application = context(member, "charge-a");
        var finance = new FinanceScope();
        StepVerifier.create(finance.authenticated().contextWrite(application)).expectNext(member).verifyComplete();
        StepVerifier.create(PropertyPartition.ledger().contextWrite(application)).expectNext("").verifyComplete();
        StepVerifier.create(PropertyPartition.ledger().contextWrite(application)
                .contextWrite(TenantHolder.makeCurrent("tenant-b"))).expectNext("tenant-b").verifyComplete();
        StepVerifier.create(finance.authenticated().contextWrite(context(member, "charge-b")))
                .expectError(AccessDenyException.class).verify();
        System.setProperty("property.standalone", "false");
        StepVerifier.create(finance.authenticated().contextWrite(application)).expectError(AccessDenyException.class).verify();
        StepVerifier.create(scope.current().contextWrite(application)).expectError(AccessDenyException.class).verify();
        StepVerifier.create(PropertyPartition.ledger().contextWrite(application)).expectError(AccessDenyException.class).verify();
        StepVerifier.create(finance.authenticated().contextWrite(application)
                .contextWrite(TenantHolder.makeCurrent("tenant-b"))).expectNext(member).verifyComplete();
    }

    @Test
    void scheduledLedgerOnlyAllowsAnonymousEmptyTenantInStandaloneMode() {
        StepVerifier.create(FinancialPeriodGate.taskLedger()).expectNext("").verifyComplete();
        StepVerifier.create(FinancialPeriodGate.taskLedger().contextWrite(context(
                auth("charge-a", "property-finance-owner", Set.of("query")), "charge-a")))
                .expectError(org.hswebframework.web.exception.BusinessException.class).verify();
        System.setProperty("property.standalone", "false");
        StepVerifier.create(FinancialPeriodGate.taskLedger())
                .expectError(org.hswebframework.web.exception.BusinessException.class).verify();
        StepVerifier.create(FinancialPeriodGate.taskLedger().contextWrite(TenantHolder.makeCurrent("tenant-a")))
                .expectNext("tenant-a").verifyComplete();
    }

    final OwnerApplicationScope scope = new OwnerApplicationScope();

    private SimpleAuthentication auth(String application, String permission, Set<String> actions) {
        var user = new SimpleUser();
        user.setId("owner");
        var auth = new SimpleAuthentication();
        auth.setUser(user);
        auth.setDimensions(
                List.of(
                        SimpleDimension.of(
                                application,
                                application,
                                SimpleDimensionType.of("business_application"),
                                Map.of())));
        auth.setPermissions(
                List.of(SimplePermission.builder().id(permission).actions(actions).build()));
        return auth;
    }

    private Context context(SimpleAuthentication auth, String app) {
        return Context.of(Authentication.class, auth)
                .put(
                        AssetScopeContext.class,
                        AssetScopeContext.of(AssetScope.of("business_application", app)));
    }

    @Test
    void genuineMemberWithFinanceQueryCanEnterWithoutEmployeeMaintenancePermissions() {
        StepVerifier.create(
                        scope.current()
                                .contextWrite(
                                        context(
                                                auth(
                                                        "charge-a",
                                                        "property-finance-owner",
                                                        Set.of("query")),
                                                "charge-a")))
                .expectNext("charge-a")
                .verifyComplete();
    }

    @Test
    void headerCannotSelectAnApplicationOutsideMembership() {
        StepVerifier.create(
                        scope.current()
                                .contextWrite(
                                        context(
                                                auth(
                                                        "charge-a",
                                                        "property-finance-owner",
                                                        Set.of("query")),
                                                "charge-b")))
                .expectError(AccessDenyException.class)
                .verify();
    }

    @Test
    void missingApplicationDoesNotFallBackToTenantOrAccount() {
        StepVerifier.create(
                        scope.current()
                                .contextWrite(
                                        Context.of(
                                                Authentication.class,
                                                auth(
                                                        "charge-a",
                                                        "property-finance-owner",
                                                        Set.of("query")))))
                .expectError(AccessDenyException.class)
                .verify();
    }

    @Test
    void unrelatedApplicationPermissionsCannotEnterFinance() {
        StepVerifier.create(
                        scope.current()
                                .contextWrite(
                                        context(
                                                auth("patrol-a", "patrol-task", Set.of("query")),
                                                "patrol-a")))
                .expectError(AccessDenyException.class)
                .verify();
    }

    @Test
    void RevokedQueryPermissionCannotEnter() {
        StepVerifier.create(
                        scope.current()
                                .contextWrite(
                                        context(
                                                auth(
                                                        "charge-a",
                                                        "property-finance-owner",
                                                        Set.of("save")),
                                                "charge-a")))
                .expectError(AccessDenyException.class)
                .verify();
    }

    @Test
    void anonymousIsRejectedBeforeApplicationLookup() {
        StepVerifier.create(scope.current()).expectError(UnAuthorizedException.class).verify();
    }
}
