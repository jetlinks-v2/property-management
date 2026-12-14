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
