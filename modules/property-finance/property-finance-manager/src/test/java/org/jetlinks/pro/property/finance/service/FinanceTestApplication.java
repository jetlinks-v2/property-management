package org.jetlinks.pro.property.finance.service;

import java.util.List;
import java.util.Map;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleDimension;
import org.jetlinks.pro.assets.scope.AssetScope;
import org.jetlinks.pro.assets.scope.AssetScopeContext;
import org.jetlinks.pro.authorize.BusinessApplicationDimension;
import reactor.util.context.Context;

final class FinanceTestApplication {
    private FinanceTestApplication() {}

    static Context member(SimpleAuthentication auth) {
        auth.setDimensions(List.of(SimpleDimension.of("finance-test", "Finance",
                BusinessApplicationDimension.INSTANCE, Map.of())));
        return Context.of(Authentication.class, auth, AssetScopeContext.class,
                AssetScopeContext.of(AssetScope.of(BusinessApplicationDimension.TYPE, "finance-test")));
    }
}
