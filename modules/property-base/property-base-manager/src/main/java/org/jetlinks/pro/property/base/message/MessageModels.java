package org.jetlinks.pro.property.base.message;

import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.base.entity.MessageEntry;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

public final class MessageModels {
    private MessageModels() {}

    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final Set<String> SCENES = Set.of("debt", "birthday", "festival", "activity");
    static final Set<String> CHANNELS = Set.of("sms", "wx", "app");
    static final Pattern VARIABLE = Pattern.compile("\\{\\{([^{}]+)}}");
    static final Set<String> INPUTS =
            Set.of("活动名称", "活动时间", "活动地点", "管家姓名", "截止日期", "节日名称", "通知内容");
    static final Set<String> FACTS = Set.of("物业名称", "业主姓名", "房号", "欠费金额", "账期", "逾期天数", "收费科目");

    public record Menu(
            String name, String type, String url, String appid, String pagepath, String key) {}

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record Account(
            String name,
            String type,
            String company,
            String appId,
            String accessKeyId,
            String signName,
            List<Menu> menus) {}

    public record Template(
            String name,
            String scene,
            String content,
            List<String> channels,
            String smsTemplate,
            String wxTemplate,
            Map<String, String> mapping) {}

    public record Banner(
            String name, String image, String target, String url, Long start, Long end, int sort,
            String style, String activityId, String subtitle, String button, String content) {
        boolean visible(long now) {
            return (start == null || start <= now) && (end == null || end > now);
        }
    }

    public record Plan(
            String name,
            String templateId,
            List<String> channels,
            String frequency,
            int month,
            int day,
            String time,
            Map<String, String> variables) {}

    public record Contact(
            String name, String customerId, String birthday, String appId, String openId) {}

    public record View(MessageEntry entry, Object data) {}

    public record Edit(
            String id,
            Long version,
            boolean enabled,
            com.fasterxml.jackson.databind.JsonNode data) {}

    public record Audience(
            String relationId,
            String customerId,
            String spaceId,
            String house,
            String name,
            String phone,
            String birthday,
            String amount,
            String period,
            String subject,
            String days) {}

    public record Preview(int recipients, int smsCount, List<String> examples) {}

    public record Batch(PropertyMessage request, Template template, String templateVersion) {}

    static void check(boolean ok, String key) {
        if (!ok) throw new BusinessException.NoStackTrace("error.property_msg_" + key, 400);
    }

    static boolean text(String s) {
        return s != null && !s.isBlank();
    }

    static boolean https(String url) {
        if (!text(url) || url.getBytes(StandardCharsets.UTF_8).length > 1024) return false;
        try {
            var uri = URI.create(url);
            return "https".equals(uri.getScheme())
                    && uri.getHost() != null
                    && uri.getUserInfo() == null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static void channels(List<String> c) {
        check(
                c != null
                        && !c.isEmpty()
                        && c.size() <= 3
                        && new HashSet<>(c).size() == c.size()
                        && c.stream().allMatch(v -> v != null && CHANNELS.contains(v)),
                "channels");
    }

    static void account(Account a) {
        check(
                text(a.type)
                        && Set.of("service", "official", "mini", "sms").contains(a.type)
                        && text(a.company),
                "account");
        if ("sms".equals(a.type)) {
            check(!text(a.appId) && text(a.accessKeyId) && a.accessKeyId.matches("[A-Za-z0-9]{1,128}")
                    && text(a.signName) && a.signName.equals(a.signName.trim()), "sms");
        } else {
            check(text(a.appId) && a.appId.matches("wx[a-zA-Z0-9]{16}")
                    && !text(a.accessKeyId) && !text(a.signName), "account");
        }
        if (a.menus == null || a.menus.isEmpty()) return;
        check(Set.of("service", "official").contains(a.type) && a.menus.size() <= 3, "menu");
        for (var m : a.menus) {
            check(
                    m != null
                            && text(m.name)
                            && m.name.getBytes(StandardCharsets.UTF_8).length <= 16,
                    "menu");
            check(
                    "view".equals(m.type) && https(m.url)
                            || "miniprogram".equals(m.type)
                                    && https(m.url)
                                    && text(m.appid)
                                    && m.appid.matches("wx[a-zA-Z0-9]{16}")
                                    && text(m.pagepath)
                            || "click".equals(m.type)
                                    && text(m.key)
                                    && m.key.getBytes(StandardCharsets.UTF_8).length <= 128,
                    "menu");
        }
    }

    static void template(Template t) {
        channels(t.channels);
        check(
                text(t.scene)
                        && SCENES.contains(t.scene)
                        && text(t.content)
                        && t.content.length() <= 1000,
                "template");
        String rest =
                VARIABLE.matcher(t.content)
                        .replaceAll(
                                match -> {
                                    String k = match.group(1);
                                    check(FACTS.contains(k) || INPUTS.contains(k), "variable");
                                    return "";
                                });
        check(!rest.contains("{{") && !rest.contains("}}"), "variable");
        if (t.channels.contains("sms")) {
            check(text(t.smsTemplate) && t.smsTemplate.matches("SMS_[0-9]+"), "sms_template");
            if (SmsTrial.CODE.equals(t.smsTemplate))
                check("debt".equals(t.scene) && !t.channels.contains("wx")
                        && (t.mapping == null || t.mapping.isEmpty()), "sms_trial_only");
        }
        if (t.channels.contains("wx"))
            check(text(t.wxTemplate) && t.mapping != null && !t.mapping.isEmpty(), "wechat");
        if (t.mapping != null)
            t.mapping.forEach(
                    (k, v) ->
                            check(
                                    k.matches("[a-zA-Z][a-zA-Z0-9_]{0,63}")
                                            && !Set.of(
                                                            "phone",
                                                            "telephone",
                                                            "mobile",
                                                            "to",
                                                            "touser",
                                                            "recipients",
                                                            "phoneNumbers",
                                                            "phoneNumber")
                                                    .contains(k)
                                            && text(v)
                                            && (FACTS.contains(v) || INPUTS.contains(v)),
                                    "variable"));
    }

    static String render(String content, Map<String, String> values) {
        String result =
                VARIABLE.matcher(content)
                        .replaceAll(
                                m -> {
                                    var value = values.get(m.group(1));
                                    check(text(value), "variable");
                                    return java.util.regex.Matcher.quoteReplacement(value);
                                });
        check(result.length() <= 4096, "template");
        return result;
    }

    static int segments(String s) {
        return s.length() <= 70 ? 1 : (s.length() + 66) / 67;
    }

    static long next(Plan p, long now) {
        check(
                text(p.frequency)
                        && Set.of("daily", "monthly", "yearly").contains(p.frequency)
                        && text(p.time)
                        && p.time.matches("([01]\\d|2[0-3]):[0-5]\\d"),
                "schedule");
        var date = Instant.ofEpochMilli(now).atZone(ZONE).toLocalDate();
        for (int i = 0; i <= 2922; i++, date = date.plusDays(1)) {
            if (!"daily".equals(p.frequency) && date.getDayOfMonth() != p.day) continue;
            if ("yearly".equals(p.frequency) && date.getMonthValue() != p.month) continue;
            long at = date.atTime(LocalTime.parse(p.time)).atZone(ZONE).toInstant().toEpochMilli();
            if (at > now) return at;
        }
        throw new BusinessException.NoStackTrace("error.property_msg_schedule", 400);
    }
}
