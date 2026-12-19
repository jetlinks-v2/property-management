package org.jetlinks.pro.property.base.scope;

import java.util.List;
import java.util.Map;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleDimension;
import org.hswebframework.web.authorization.simple.SimpleUser;
import org.jetlinks.pro.assets.scope.AssetScope;
import org.jetlinks.pro.assets.scope.AssetScopeContext;
import org.jetlinks.pro.authorize.BusinessApplicationDimension;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class PropertyPartitionTest {
    private Mono<String> request(String app, boolean enabled, Mono<String> tenant) {
        var auth = new SimpleAuthentication();
        var user = new SimpleUser();
        user.setId("user");
        auth.setUser(user);
        auth.setDimensions(List.of(SimpleDimension.of("a", "A",
                BusinessApplicationDimension.INSTANCE, Map.of())));
        return PropertyPartition.resolve(tenant, enabled)
                .contextWrite(c -> c.put(Authentication.class, auth))
                .contextWrite(AssetScopeContext.replace(AssetScopeContext.of(
                        AssetScope.of(BusinessApplicationDimension.TYPE, app))));
    }

    @Test
    void applicationMustBeSelectedAndGranted() {
        StepVerifier.create(request("a", true, Mono.empty())).expectNext("@app:a").verifyComplete();
        StepVerifier.create(request("b", true, Mono.empty())).expectError(AccessDenyException.class).verify();
        StepVerifier.create(PropertyPartition.resolve(Mono.empty(), true))
                .expectError(AccessDenyException.class).verify();
        StepVerifier.create(PropertyPartition.assertApplication("@app:a", "b"))
                .expectError(AccessDenyException.class).verify();
    }

    @Test
    void missingInvalidAndFailedTenantLookupsAreDifferent() {
        StepVerifier.create(request("a", false, Mono.empty())).expectError(AccessDenyException.class).verify();
        StepVerifier.create(request("a", true, Mono.just("tenant-a"))).expectNext("tenant-a").verifyComplete();
        StepVerifier.create(request("a", true, Mono.just("@app:a"))).expectError(AccessDenyException.class).verify();
        StepVerifier.create(request("a", true, Mono.just(" "))).expectError(AccessDenyException.class).verify();
        StepVerifier.create(request("a", true, Mono.error(new IllegalStateException())))
                .expectError(IllegalStateException.class).verify();
    }
}
