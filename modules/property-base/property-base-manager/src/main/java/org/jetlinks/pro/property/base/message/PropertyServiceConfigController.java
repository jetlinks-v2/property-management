package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.base.entity.MessageEntry;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.*;

import java.util.*;

@RestController
@Authorize
@RequiredArgsConstructor
@Tag(name = "物业服务配置")
@RequestMapping("/property/service-config")
@Resource(id = "property-service-config", name = "物业服务配置")
public class PropertyServiceConfigController {
    private final MessageAccess access;
    private final MessageSettings settings;
    private final MessageStore store;
    private final PropertyWechat wechat;

    private Mono<MessageAccess.Actor> require(String p, String action) {
        return access.require(p, "property-service-config", action);
    }

    @GetMapping("/{projectId}")
    @ResourceAction(id = "query", name = "查看")
    public Flux<View> list(@PathVariable String projectId) {
        return require(projectId, "query").flatMapMany(a -> settings.list(a, "account"));
    }

    public record Binding(List<String> projectIds, Edit edit) {}

    @PostMapping
    @org.springframework.transaction.annotation.Transactional
    @ResourceAction(id = "save", name = "保存")
    @org.hswebframework.web.logging.AccessLogger(ignoreParameter = {"binding"})
    @Operation(summary = "批量绑定项目，各项目独立维护，任一无权限则整体回滚")
    public Mono<List<MessageEntry>> save(@RequestBody Binding binding) {
        var ids = binding.projectIds();
        check(
                ids != null
                        && !ids.isEmpty()
                        && binding.edit() != null
                        && (ids.size() == 1 || !text(binding.edit().id())),
                "invalid");
        return Flux.fromIterable(ids)
                .distinct()
                .sort()
                .concatMap(
                        id ->
                                require(id, "save")
                                        .flatMap(a -> settings.save(a, "account", binding.edit())))
                .collectList();
    }

    @DeleteMapping("/{projectId}/{id}")
    @ResourceAction(id = "delete", name = "删除")
    public Mono<Void> delete(
            @PathVariable String projectId, @PathVariable String id, @RequestParam long version) {
        return require(projectId, "delete")
                .flatMap(a -> settings.remove(a, "account", id, version));
    }

    @PostMapping("/{projectId}/{id}/verify")
    @ResourceAction(id = "save", name = "保存")
    public Mono<Boolean> verify(@PathVariable String projectId, @PathVariable String id) {
        return require(projectId, "save")
                .flatMap(
                        a ->
                                store.get(a, "account", id)
                                        .map(r -> store.read(r, Account.class))
                                        .doOnNext(c -> check(!"sms".equals(c.type()), "account"))
                                        .flatMap(c -> wechat.token(a, c).thenReturn(true)));
    }

    @PostMapping("/{projectId}/{id}/publish")
    @ResourceAction(id = "publish", name = "发布微信菜单")
    public Mono<Void> publish(
            @PathVariable String projectId, @PathVariable String id, @RequestParam long version) {
        return require(projectId, "publish")
                .flatMap(
                        a ->
                                store.get(a, "account", id)
                                        .doOnNext(
                                                r ->
                                                        check(
                                                                r.getVersion() == version
                                                                        && "enabled"
                                                                                .equals(
                                                                                        r
                                                                                                .getStatus()),
                                                                "conflict"))
                                        .flatMap(
                                                r ->
                                                        wechat.publish(
                                                                a, store.read(r, Account.class))));
    }
}
