package org.jetlinks.pro.property.base.scope;

import org.hswebframework.web.authorization.exception.UnAuthorizedException;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.pro.assets.scope.AssetScopeActivation;
import org.jetlinks.pro.assets.scope.AssetScopeContext;
import org.jetlinks.pro.authorize.BusinessApplicationDimension;
import org.jetlinks.pro.tenant.holder.TenantHolder;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

import java.util.function.Function;

/** 独立部署显式启用。应用分区只用于业务表，绝不注册为平台租户。 */
public final class PropertyPartition {
    private static final String PREFIX = "@app:";

    private PropertyPartition() {}

    public static boolean standalone() {
        return Boolean.parseBoolean(System.getProperty("property.standalone",
                System.getenv("PROPERTY_STANDALONE")));
    }

    public static boolean local(String key) {
        return key != null && key.startsWith(PREFIX);
    }

    public static Mono<String> current() {
        return resolve(TenantHolder.currentId(), standalone());
    }

    public static Mono<Authentication> authenticated() {
        return Authentication.currentReactive()
                .switchIfEmpty(Mono.error(UnAuthorizedException.NoStackTrace::new))
                .flatMap(auth -> current().thenReturn(auth));
    }

    public static Mono<String> ledger() {
        return ledger(TenantHolder.currentId());
    }

    static Mono<String> resolve(Mono<String> tenant, boolean enabled) {
        return tenant.flatMap(id -> id.isBlank() || local(id) ? denied() : Mono.just(id))
                .switchIfEmpty(Mono.defer(() -> enabled ? applicationPartition() : denied()));
    }

    private static Mono<String> applicationPartition() {
        return Mono.zip(Authentication.currentReactive(), AssetScopeContext.currentReactive())
                .filter(t -> !t.getT2().contains("tenant") && t.getT1().getDimensions("tenant").isEmpty())
                .flatMap(t -> Mono.justOrEmpty(t.getT2().getScope(BusinessApplicationDimension.TYPE))
                        .map(scope -> scope.id())
                        .filter(id -> !id.isBlank() && id.length() <= 64 - PREFIX.length())
                        .filter(id -> t.getT1().getDimension(BusinessApplicationDimension.TYPE, id)
                                .filter(d -> !AssetScopeActivation.isScopeOnly(d)).isPresent()))
                .map(id -> PREFIX + id)
                .switchIfEmpty(denied());
    }

    public static Mono<Void> assertApplication(String partition, String applicationId) {
        return partition.equals(PREFIX + applicationId)
                ? Mono.empty() : Mono.error(new AccessDenyException());
    }

    /** 财务项目账簿沿用独立部署的空租户列，与已有账单保持一致。 */
    public static Mono<String> ledger(Mono<String> tenant) {
        return resolve(tenant, standalone()).map(id -> local(id) ? "" : id);
    }

    /** 异步操作保留已有的应用身份恢复流程，禁止把本地分区写入 TenantHolder。 */
    public static Function<Context, Context> restore(String key) {
        return context -> {
            if (key == null || key.isBlank()) throw new AccessDenyException();
            if (!local(key)) return context.putAll(TenantHolder.makeCurrent(key).readOnly());
            if (!standalone() || TenantHolder.readTenantId(context) != null) throw new AccessDenyException();
            return context;
        };
    }

    private static Mono<String> denied() {
        return Mono.error(new AccessDenyException.NoStackTrace());
    }
}
