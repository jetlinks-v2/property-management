package org.jetlinks.pro.property.base.message;

import org.jetlinks.pro.property.base.scope.PropertyPartition;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.pro.property.base.command.PropertyOwnerHouseCommandSupport;
import org.jetlinks.pro.property.base.command.QueryCurrentPropertyHousesCommand;
import org.jetlinks.pro.property.base.message.MessageModels.Banner;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Comparator;

/** 业主按本人房屋关系读取项目轮播图，后台维护权限由物业消息服务单独校验。 */
@RestController
@Authorize
@RequiredArgsConstructor
@RequestMapping("/property/messages/{projectId}")
public class OwnerBannerController {
    private final PropertyOwnerHouseCommandSupport ownerHouses;
    private final MessageStore store;

    @GetMapping("/banners")
    @Operation(summary = "当前项目有效业主端轮播图")
    public Flux<Banner> banners(@PathVariable String projectId) {
        var now = System.currentTimeMillis();
        var query = new QueryCurrentPropertyHousesCommand();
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
                                new AccessDenyException()))
                .then(PropertyPartition.current())
                .switchIfEmpty(
                        Mono.error(
                                new AccessDenyException()))
                .flatMapMany(
                        tenant ->
                                store.rows
                                        .createQuery()
                                        .where("tenantId", tenant)
                                        .and("projectId", projectId)
                                        .and("kind", "banner")
                                        .fetch().collectList().flatMapMany(rows -> Flux.concat(
                                                Flux.fromIterable(rows)
                                                        .filter(r -> !Boolean.TRUE.equals(r.getDeleted()) && "enabled".equals(r.getStatus()))
                                                        .map(r -> store.read(r, Banner.class)),
                                                Flux.fromIterable(ProjectBanners.missing(rows, tenant, projectId))
                                                        .map(ProjectBanners.DEFAULTS::get))))
                .filter(b -> b.visible(now))
                .sort(Comparator.comparingInt(Banner::sort));
    }
}
