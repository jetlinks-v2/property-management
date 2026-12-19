package org.jetlinks.pro.property.warehouse.service;

import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleUser;
import org.jetlinks.pro.assets.scope.AssetScope;
import org.jetlinks.pro.assets.scope.AssetScopeContext;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

class WarehouseAccessTest {
    @Test
    void ungrantedApplicationCannotLoadProjectOrEmployeeDirectory() {
        var auth = new SimpleAuthentication();
        var user = new SimpleUser();
        user.setId("staff");
        auth.setUser(user);
        var ctx = Context.of(Authentication.class, auth, AssetScopeContext.class,
                AssetScopeContext.of(AssetScope.of("business_application", "foreign")));
        var access = new WarehouseAccess();
        StepVerifier.create(access.projectOptions().contextWrite(ctx)).expectError(AccessDenyException.class).verify();
        StepVerifier.create(access.writableProject("p").contextWrite(ctx)).expectError(AccessDenyException.class).verify();
        StepVerifier.create(access.employees("p", null, 0, 20).contextWrite(ctx))
                .expectError(AccessDenyException.class).verify();
    }
}
