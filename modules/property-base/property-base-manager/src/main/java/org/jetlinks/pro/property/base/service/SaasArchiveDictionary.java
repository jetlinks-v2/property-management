package org.jetlinks.pro.property.base.service;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.core.command.CommandSupport;
import org.jetlinks.core.command.CommandUtils;
import org.jetlinks.core.rpc.RpcManager;
import org.jetlinks.core.rpc.RpcService;
import org.jetlinks.pro.command.ClusterCommandSupportManagerProviderRegister.CommandSupportService;
import org.jetlinks.pro.command.CommandServices;
import org.jetlinks.pro.command.CommandSupportManagerProviders;
import org.jetlinks.pro.dictionary.cmd.DictionaryItemCommandSupportManagerProvider;
import org.jetlinks.pro.dictionary.cmd.GetItemsCommand;
import org.springframework.core.ResolvableType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;

/** 通过当前调用者上下文读取 SaaS 字典，物业档案只保存选项值。 */
@Component
@RequiredArgsConstructor
public class SaasArchiveDictionary {
    private static final ResolvableType STREAM = ResolvableType.forClassWithGenerics(Flux.class, Object.class);
    private static final ResolvableType ITEM = ResolvableType.forClass(PlatformItem.class);
    private final RpcManager rpc;

    public record Option(String code, String value, String text, boolean enabled) {}

    public Mono<List<Option>> items(String code) {
        return Mono.defer(() -> {
            var command = new GetItemsCommand<Flux<Object>>()
                    .withId("property-" + code)
                    .withResponseType(STREAM);
            return Authentication.currentReactive()
                    .switchIfEmpty(Mono.error(AccessDenyException.NoStackTrace::new))
                    .then(Mono.defer(this::platformSupport))
                    .flatMapMany(support -> support.execute(command))
                    .map(row -> (PlatformItem) CommandUtils.convertData(ITEM, row))
                    .sort(Comparator.comparingInt(PlatformItem::getOrdinal))
                    .map(item -> new Option(code, item.getValue(),
                            StringUtils.hasText(item.getText()) ? item.getText() : item.getValue(),
                            Integer.valueOf(1).equals(item.getStatus())))
                    .collectList();
        })
        .timeout(Duration.ofSeconds(8));
    }

    Mono<CommandSupport> platformSupport() {
        // 单体或分布式 SaaS 提供字典，避免命中业务进程自己的本地 provider。
        return rpc.getServices(CommandSupportService.class)
                .map(RpcService::serverNodeId)
                .filter(id -> !id.equals(rpc.currentServerId()))
                .filter(id -> id.startsWith("iot-service:") || id.startsWith("all-in-one-service:"))
                .next()
                .flatMap(node -> CommandServices.getReactive(DictionaryItemCommandSupportManagerProvider.PROVIDER)
                        .as(CommandSupportManagerProviders.clusterRouter(node)))
                .switchIfEmpty(Mono.error(() -> new BusinessException.NoStackTrace(
                        "error.property_archive_dictionary_source_unavailable", 503)));
    }

    public Mono<Void> validateSelection(String code, String value, String oldValue) {
        if (!StringUtils.hasText(value))
            return Mono.error(new BusinessException.NoStackTrace("error.property_archive_dictionary_value_required", 400));
        if (value.equals(oldValue)) return Mono.empty();
        return items(code)
                .filter(options -> options.stream().anyMatch(item -> item.enabled() && value.equals(item.value())))
                .switchIfEmpty(Mono.error(() -> new BusinessException.NoStackTrace(
                        "error.property_archive_dictionary_value_unavailable", 409)))
                .then();
    }

    @Getter
    @Setter
    public static class PlatformItem {
        private String value;
        private String text;
        private Integer status;
        private int ordinal;
    }
}
