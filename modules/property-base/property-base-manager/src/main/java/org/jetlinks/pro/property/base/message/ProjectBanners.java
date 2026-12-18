package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;

import org.jetlinks.pro.property.base.entity.MessageEntry;
import org.jetlinks.pro.property.base.message.MessageAccess.Actor;
import reactor.core.publisher.Flux;

import java.util.*;

final class ProjectBanners {
    private ProjectBanners() {}

    static final Map<String, Banner> DEFAULTS = Map.of(
            "default-prepay", new Banner("费用预存", null, "app", "/prepay", null, null, 10,
                    "prepay", null, "查看可预存科目与余额", "去查看", null),
            "default-fire", new Banner("社区安全", null, "notice", null, null, null, 20,
                    "fire", null, "居家防火提醒", "查看详情",
                    "离家前请关闭燃气和不使用的电器，保持楼道及消防通道畅通。\n\n请勿在楼道或室内为电动车充电。发现火情请及时疏散并拨打 119。"));

    static boolean isDefault(String id, Long version) {
        return id != null && Long.valueOf(-1L).equals(version) && DEFAULTS.containsKey(id);
    }

    static MessageEntry placeholder(MessageStore store, Actor actor, String id) {
        var data = DEFAULTS.get(id);
        var row = store.create(actor, "banner", data.name(), data);
        row.setId(id);
        row.setVersion(-1L);
        return row;
    }

    // 默认项在首次修改时落库，软删除记录也占用位置，避免再次出现。
    static Flux<View> settings(MessageStore store, Actor a) {
        return store.rows.createQuery().where("tenantId", a.tenant()).and("projectId", a.project())
                .and("kind", "banner").fetch().collectList().flatMapMany(rows -> {
                    var visible = new ArrayList<View>();
                    for (var row : rows) {
                        if (a.app().equals(row.getApplicationId()) && !Boolean.TRUE.equals(row.getDeleted()))
                            visible.add(new View(row, store.read(row, Banner.class)));
                    }
                    for (var id : missing(rows, a.tenant(), a.project()))
                        visible.add(new View(placeholder(store, a, id), DEFAULTS.get(id)));
                    return Flux.fromIterable(visible);
                }).sort(Comparator.comparingInt(v -> ((Banner) v.data()).sort()));
    }

    static List<String> missing(List<MessageEntry> rows, String tenant, String project) {
        var missing = new ArrayList<>(DEFAULTS.keySet());
        for (var row : rows) {
            var actor = new Actor(tenant, row.getApplicationId(), project, "", "", "");
            missing.removeIf(id -> MessageStore.key(actor, "banner", id).equals(row.getId()));
        }
        return missing;
    }

    static boolean custom(Banner b) {
        return !text(b.style()) || "custom".equals(b.style());
    }

    static void validate(Banner b) {
        check(b.end() == null || b.start() == null || b.end() > b.start(), "banner");
        check(custom(b) || "prepay".equals(b.style()) || "fire".equals(b.style()), "banner");
        check(b.sort() >= 0 && (b.subtitle() == null || b.subtitle().length() <= 100)
                && (b.button() == null || b.button().length() <= 16)
                && (b.content() == null || b.content().length() <= 5000), "banner");
        check("none".equals(b.target())
                || "notice".equals(b.target()) && text(b.content())
                || "activity".equals(b.target()) && text(b.activityId()) && b.activityId().matches("[a-zA-Z0-9_-]{1,64}")
                || "web".equals(b.target()) && https(b.url())
                || "app".equals(b.target()) && text(b.url())
                    && b.url().matches("/[a-zA-Z0-9_-][a-zA-Z0-9_/?=&-]*"), "banner");
        check("activity".equals(b.target()) || !text(b.activityId()), "banner");
    }
}
