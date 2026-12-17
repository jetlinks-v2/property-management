package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.annotation.Resource;
import org.hswebframework.web.authorization.annotation.ResourceAction;
import org.jetlinks.pro.property.base.entity.MessageDelivery;
import org.jetlinks.pro.property.base.entity.MessageEntry;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.*;

import java.util.*;

@RestController
@Authorize
@RequiredArgsConstructor
@Tag(name = "物业消息服务")
@RequestMapping("/property/messages/{projectId}")
@Resource(id = "property-message", name = "物业消息服务")
public class PropertyMessageController {
    private final MessageAccess access;
    private final SmsTrial trial;
    private final MessageSettings settings;
    private final PropertyMessages messages;
    private final MessageAudience audience;
    private final MessageStore store;
    private final org.jetlinks.pro.property.base.command.PropertyOwnerHouseCommandSupport
            ownerHouses;

    private Mono<MessageAccess.Actor> require(String p, String action) {
        return access.require(p, "property-message", action);
    }

    private static void valid(String kind) {
        check(Set.of("template", "plan", "banner", "contact").contains(kind), "invalid");
    }

    @GetMapping("/settings/{kind}")
    @ResourceAction(id = "query", name = "查看")
    public Flux<View> list(@PathVariable String projectId, @PathVariable String kind) {
        valid(kind);
        return require(projectId, "contact".equals(kind) ? "save" : "query")
                .flatMapMany(a -> settings.list(a, kind));
    }

    @PostMapping("/settings/{kind}")
    @ResourceAction(id = "save", name = "维护")
    public Mono<MessageEntry> save(
            @PathVariable String projectId, @PathVariable String kind, @RequestBody Edit edit) {
        valid(kind);
        return require(projectId, "save").flatMap(a -> settings.save(a, kind, edit));
    }

    @DeleteMapping("/settings/{kind}/{id}")
    @ResourceAction(id = "delete", name = "删除")
    public Mono<Void> delete(
            @PathVariable String projectId,
            @PathVariable String kind,
            @PathVariable String id,
            @RequestParam long version) {
        valid(kind);
        return require(projectId, "delete").flatMap(a -> settings.remove(a, kind, id, version));
    }

    @GetMapping("/owners")
    @ResourceAction(id = "query", name = "查看")
    public Flux<Audience> owners(@PathVariable String projectId, @RequestParam String scene) {
        return require(projectId, "query")
                .flatMap(a -> audience.resolve(a, scene, false))
                .flatMapIterable(list -> list)
                .map(MessageAudience.Target::display);
    }

    @GetMapping("/sms-trial")
    @Operation(summary = "核对当前账号的短信试发信息")
    @ResourceAction(id = "send", name = "发送")
    public Mono<SmsTrial.Preview> previewTrial(@PathVariable String projectId) {
        return require(projectId, "send").flatMap(trial::preview);
    }

    @PostMapping("/sms-trial")
    @Operation(summary = "仅向当前账号绑定手机号试发一条短信")
    @ResourceAction(id = "send", name = "发送")
    public Mono<SmsTrial.Preview> sendTrial(@PathVariable String projectId) {
        return require(projectId, "send").flatMap(trial::send);
    }

    @PostMapping("/preview")
    @Operation(summary = "按授权范围预览及估算短信条数")
    @ResourceAction(id = "query", name = "查看")
    public Mono<Preview> preview(
            @PathVariable String projectId, @RequestBody PropertyMessage request) {
        check(projectId.equals(request.projectId()), "invalid");
        return require(projectId, "query")
                .flatMap(a -> messages.prepare(a, request, false))
                .map(PropertyMessages.Prepared::preview);
    }

    @PostMapping("/send")
    @Operation(summary = "按项目和业务号受理发送或预约")
    @ResourceAction(id = "send", name = "发送")
    public Mono<PropertyMessage.Receipt> send(
            @PathVariable String projectId, @RequestBody PropertyMessage request) {
        check(projectId.equals(request.projectId()), "invalid");
        return messages.enqueue(request, false);
    }

    @GetMapping("/batches")
    @ResourceAction(id = "query", name = "查看")
    public Flux<MessageEntry> records(@PathVariable String projectId) {
        return require(projectId, "query").flatMapMany(a -> store.list(a, "batch"));
    }

    @GetMapping("/batches/{id}")
    @ResourceAction(id = "query", name = "查看")
    public Mono<Map<String, Object>> details(
            @PathVariable String projectId, @PathVariable String id) {
        return require(projectId, "query")
                .flatMap(
                        a ->
                                store.get(a, "batch", id)
                                        .flatMap(
                                                row ->
                                                        org.jetlinks.pro.assets.AssetsHolder
                                                                .filterAssets(
                                                                        store.deliveries
                                                                                .createQuery()
                                                                                .where(
                                                                                        "batchId",
                                                                                        id)
                                                                                .fetch(),
                                                                        org.jetlinks.pro.property
                                                                                .base.service
                                                                                .ArchiveScope.SPACE,
                                                                        MessageDelivery::getSpaceId,
                                                                        org.jetlinks.pro.assets.crud
                                                                                .CrudAssetPermission
                                                                                .read)
                                                                .collectList()
                                                                .map(
                                                                        details ->
                                                                                Map.of(
                                                                                        "entry",
                                                                                        row,
                                                                                        "details",
                                                                                        details))));
    }

    @GetMapping("/banners")
    @Operation(summary = "当前项目有效业主端轮播图")
    @ResourceAction(id = "banners", name = "查看本人项目轮播图")
    public Flux<Banner> banners(@PathVariable String projectId) {
        var now = System.currentTimeMillis();
        var query = new org.jetlinks.pro.property.base.command.QueryCurrentPropertyHousesCommand();
        query.setProjectId(projectId);
        return ownerHouses
                .current(query)
                .filter(
                        homes ->
                                homes.stream()
                                        .anyMatch(
                                                h ->
                                                        projectId.equals(
                                                                        h.context()
                                                                                .house()
                                                                                .projectId())
                                                                && h.context().customers().stream()
                                                                        .anyMatch(
                                                                                c ->
                                                                                        "owner"
                                                                                                .equals(
                                                                                                        c
                                                                                                                .nature()))))
                .switchIfEmpty(
                        Mono.error(
                                new org.hswebframework.web.authorization.exception
                                        .AccessDenyException()))
                .then(org.jetlinks.pro.tenant.holder.TenantHolder.currentId())
                .switchIfEmpty(
                        Mono.error(
                                new org.hswebframework.web.authorization.exception
                                        .AccessDenyException()))
                .flatMapMany(
                        tenant ->
                                store.rows
                                        .createQuery()
                                        .where("tenantId", tenant)
                                        .and("projectId", projectId)
                                        .and("kind", "banner")
                                        .and("deleted", false)
                                        .and("status", "enabled")
                                        .fetch())
                .filter(r -> "enabled".equals(r.getStatus()))
                .map(r -> store.read(r, Banner.class))
                .filter(
                        b ->
                                (b.start() == null || b.start() <= now)
                                        && (b.end() == null || b.end() > now))
                .sort(Comparator.comparingInt(Banner::sort));
    }
}
