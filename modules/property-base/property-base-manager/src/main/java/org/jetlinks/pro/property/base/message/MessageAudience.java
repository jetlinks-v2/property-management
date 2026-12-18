package org.jetlinks.pro.property.base.message;

import static org.jetlinks.pro.property.base.message.MessageModels.*;

import lombok.RequiredArgsConstructor;

import org.jetlinks.pro.property.base.command.PropertyHouseholdCommandSupport;
import org.jetlinks.pro.property.base.command.QueryPropertyHouseholdsCommand;
import org.jetlinks.pro.property.base.house.PropertyHouseholdInfo;
import org.jetlinks.pro.property.base.message.MessageAccess.Actor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import reactor.core.publisher.*;

import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
class MessageAudience {
    private final PropertyHouseholdCommandSupport households;
    private final ObjectProvider<PropertyArrearsSource> finance;
    private final MessageStore store;

    record Target(Audience display, String userId, String telephone, Contact contact) {
        Map<String, String> values(Actor actor, Map<String, String> input) {
            var vars = new HashMap<String, String>();
            if (input != null)
                input.forEach(
                        (k, v) -> {
                            check(INPUTS.contains(k) && v != null && v.length() <= 300, "variable");
                            vars.put(k, v);
                        });
            vars.put("物业名称", actor.projectName());
            vars.put("业主姓名", display.name());
            vars.put("房号", display.house());
            vars.put("欠费金额", display.amount());
            vars.put("逾期天数", display.days());
            vars.put("账期", display.period());
            vars.put("收费科目", display.subject());
            return vars;
        }
    }

    public record FollowUp(long time, List<String> channels, String status) {}

    public record DebtTask(Audience owner, FollowUp last) {}

    Flux<DebtTask> tasks(Actor actor) {
        return resolve(actor, "debt", false).flatMapMany(targets -> {
            if (targets.isEmpty()) return Flux.empty();
            var latest = new HashMap<String, FollowUp>();
            var visible = targets.stream().map(t -> t.display().relationId()).collect(Collectors.toSet());
            return store.list(actor, "batch")
                    .filter(row -> "debt".equals(row.getScene()) && !"skipped".equals(row.getStatus()))
                    .doOnNext(row -> {
                        var batch = store.read(row, MessageModels.Batch.class);
                        var request = batch.request();
                        if (request.relationIds() == null || request.businessId().startsWith("plan:")) return;
                        var channels = request.channels().stream()
                                .filter(c -> !"sms".equals(c) || !SmsTrial.CODE.equals(batch.template().smsTemplate()))
                                .toList();
                        if (channels.isEmpty()) return;
                        var last = new FollowUp(row.getModifyTime(), channels, row.getStatus());
                        for (var id : request.relationIds()) {
                            if (visible.contains(id)) latest.merge(id, last, (a, b) -> a.time() >= b.time() ? a : b);
                        }
                    })
                    .thenMany(Flux.fromIterable(targets)
                            .map(t -> new DebtTask(t.display(), latest.get(t.display().relationId()))));
        });
    }

    static String phone(List<Target> targets, String relationId) {
        check(text(relationId), "recipient");
        var match = targets.stream().filter(t -> relationId.equals(t.display().relationId())).toList();
        check(match.size() == 1, "recipient");
        var number = Objects.toString(match.get(0).telephone(), "").trim().replaceFirst("^\\+?86", "");
        check(number.matches("1[3-9]\\d{9}|0\\d{9,11}"), "phone");
        return number;
    }

    Flux<PropertyHouseholdInfo> owners(Actor a) {
        var q = new QueryPropertyHouseholdsCommand();
        q.setProjectId(a.project());
        return households.query(q).filter(r -> "owner".equals(r.nature()));
    }

    Mono<List<Target>> resolve(Actor a, String scene, boolean scheduled) {
        check(text(scene) && SCENES.contains(scene), "invalid");
        var contacts =
                store.list(a, "contact")
                        .filter(r -> "enabled".equals(r.getStatus()))
                        .map(r -> store.read(r, Contact.class))
                        .collectMap(Contact::customerId);
        var debt = "debt".equals(scene);
        var bills =
                debt
                        ? finance.getObject().outstanding(a.project())
                        : Flux.<PropertyArrearsSource.Bill>empty();
        return contacts.flatMap(
                profiles ->
                        bills.collectMultimap(b -> b.customerId() + "/" + b.spaceId())
                                .flatMapMany(
                                        byHome ->
                                                owners(a)
                                                        .mapNotNull(
                                                                h -> {
                                                                    var profile =
                                                                            profiles.get(
                                                                                    h.customerId());
                                                                    var today = LocalDate.now(ZONE);
                                                                    if ("birthday".equals(scene)) {
                                                                        if (profile == null
                                                                                || !text(
                                                                                        profile
                                                                                                .birthday()))
                                                                            return null;
                                                                        var born =
                                                                                LocalDate.parse(
                                                                                        profile
                                                                                                .birthday());
                                                                        if (born.getMonth()
                                                                                        != today
                                                                                                .getMonth()
                                                                                || scheduled
                                                                                        && born
                                                                                                        .getDayOfMonth()
                                                                                                != today
                                                                                                        .getDayOfMonth())
                                                                            return null;
                                                                    }
                                                                    var due =
                                                                            byHome
                                                                                    .getOrDefault(
                                                                                            h
                                                                                                            .customerId()
                                                                                                    + "/"
                                                                                                    + h
                                                                                                            .spaceId(),
                                                                                            List
                                                                                                    .of())
                                                                                    .stream()
                                                                                    .filter(
                                                                                            b ->
                                                                                                    !text(
                                                                                                                    b
                                                                                                                            .relationshipId())
                                                                                                            || b.relationshipId()
                                                                                                                    .equals(
                                                                                                                            h
                                                                                                                                    .relationshipId()))
                                                                                    .toList();
                                                                    if (debt && due.isEmpty())
                                                                        return null;
                                                                    return target(
                                                                            h, profile, due, today);
                                                                }))
                                .collectList());
    }

    static Target target(
            PropertyHouseholdInfo h,
            Contact c,
            List<PropertyArrearsSource.Bill> due,
            LocalDate today) {
        var amount =
                due.stream()
                        .map(PropertyArrearsSource.Bill::amount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
        var period =
                due.stream()
                        .map(PropertyArrearsSource.Bill::period)
                        .filter(Objects::nonNull)
                        .max(String::compareTo)
                        .orElse("");
        var days =
                due.stream()
                        .map(PropertyArrearsSource.Bill::dueDate)
                        .filter(MessageModels::text)
                        .mapToLong(
                                d ->
                                        Math.max(
                                                0,
                                                ChronoUnit.DAYS.between(LocalDate.parse(d), today)))
                        .max()
                        .orElse(0);
        var subjects =
                due.stream()
                        .map(PropertyArrearsSource.Bill::subject)
                        .filter(Objects::nonNull)
                        .distinct()
                        .sorted()
                        .collect(Collectors.joining("、"));
        var tel = Objects.toString(h.telephone(), "");
        var display =
                new Audience(
                        h.relationshipId(),
                        h.customerId(),
                        h.spaceId(),
                        h.spaceName(),
                        h.customerName(),
                        tel.length() < 7
                                ? "****"
                                : tel.substring(0, 3) + "****" + tel.substring(tel.length() - 4),
                        c == null ? null : c.birthday(),
                        due.isEmpty() ? "" : amount.toPlainString(),
                        period,
                        subjects,
                        Long.toString(days));
        return new Target(display, h.userId(), tel, c);
    }
}
