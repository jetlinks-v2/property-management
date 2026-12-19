package org.jetlinks.pro.patrol.service;

import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.patrol.entity.PatrolExecutionEntity.Answer;
import org.jetlinks.pro.patrol.entity.PatrolExecutionEntity.CheckResult;
import org.jetlinks.pro.patrol.entity.PatrolExecutionEntity.ItemResult;
import org.jetlinks.pro.patrol.entity.PatrolStandardEntity.CheckItem;
import org.jetlinks.pro.patrol.entity.PatrolStandardEntity.ItemType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** 标准的结构与答案语义唯一校验处；只做纯计算，附件权限由附件服务负责。 */
public final class PatrolInspection {
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
            .withResolverStyle(ResolverStyle.STRICT);

    private PatrolInspection() {}

    public static void validateStandard(List<CheckItem> items) {
        var ids = new HashSet<String>();
        for (CheckItem item : items) {
            if (item.id() == null || item.id().isBlank() || item.title() == null || item.title().isBlank())
                throw new BusinessException("error.patrol.item.incomplete", 400);
            var abnormal = item.abnormalOptions();
            if (!ids.add(item.id()) || hasDuplicates(item.options()) || hasDuplicates(item.qualifiedOptions())
                    || abnormal != null && hasDuplicates(abnormal))
                throw new BusinessException("error.patrol.standard.duplicate_item", 400);
            if (item.type().isOptionType()) {
                if (item.options().isEmpty()
                        || !item.options().containsAll(item.qualifiedOptions())
                        || abnormal != null && !item.options().containsAll(abnormal))
                    throw new BusinessException("error.patrol.standard.options", 400);
            } else if (!item.options().isEmpty() || !item.qualifiedOptions().isEmpty() || abnormal != null) {
                throw new BusinessException("error.patrol.standard.options", 400);
            }
            if (item.type() != ItemType.number && (item.lowerLimit() != null || item.upperLimit() != null)
                    || item.lowerLimit() != null && item.upperLimit() != null
                    && item.lowerLimit().compareTo(item.upperLimit()) > 0)
                throw new BusinessException("error.patrol.standard.range", 400);
            if (item.type() == ItemType.image && minPhotos(item) > maxPhotos(item))
                throw new BusinessException("error.patrol.item.photo_range", 400);
        }
    }

    private static boolean hasDuplicates(List<String> values) {
        return new HashSet<>(values).size() != values.size();
    }

    private static int minPhotos(CheckItem item) {
        return Math.max(item.required() || item.photoRequired() ? 1 : 0,
                item.minPhotos() == null ? 0 : item.minPhotos());
    }

    private static int maxPhotos(CheckItem item) {
        return item.maxPhotos() == null ? 1 : item.maxPhotos();
    }

    public record Evaluation(List<ItemResult> items, CheckResult result) {}

    public static Evaluation evaluate(List<CheckItem> standard, List<Answer> submitted) {
        Map<String, Answer> answers = new HashMap<>();
        var expected = new HashSet<String>();
        standard.forEach(item -> expected.add(item.id()));
        for (Answer answer : submitted) {
            if (!expected.contains(answer.itemId()) || answers.put(answer.itemId(), answer) != null)
                throw invalidAnswer();
        }
        List<ItemResult> results = new ArrayList<>();
        for (CheckItem item : standard)
            results.add(new ItemResult(item.id(), evaluateItem(item, answers.get(item.id()))));
        // 汇总仅供异常统计使用，文本、日期、图片和选填空项不阻断已判定检查项的结果。
        CheckResult overall = results.stream().anyMatch(item -> item.result() == CheckResult.fail)
                ? CheckResult.fail
                : results.stream().anyMatch(item -> item.result() == CheckResult.pass)
                        ? CheckResult.pass : CheckResult.not_evaluated;
        return new Evaluation(List.copyOf(results), overall);
    }

    private static CheckResult evaluateItem(CheckItem item, Answer answer) {
        String value = answer == null ? null : answer.value();
        boolean hasValue = value != null && !value.isBlank();
        List<String> choices = answer == null || answer.values() == null ? List.of() : answer.values();
        List<String> photos = answer == null ? List.of() : answer.evidenceIds();
        if (hasDuplicates(photos) || answer != null && answer.attachmentIds() != null
                && answer.attachmentId() != null && !answer.attachmentId().isBlank()) throw invalidAnswer();
        if (item.type() == ItemType.image) {
            // 选填且未拍照可以跳过；一旦填写，仍必须达到该题配置的张数范围。
            boolean omitted = photos.isEmpty() && !item.required() && !item.photoRequired();
            if (hasValue || !choices.isEmpty() || !omitted && photos.size() < minPhotos(item)
                    || photos.size() > maxPhotos(item)) throw invalidAnswer();
            return CheckResult.not_evaluated;
        }
        boolean multiple = item.type() == ItemType.multipleChoice;
        boolean hasContent = multiple ? !choices.isEmpty() : hasValue;
        if (multiple && hasValue || !multiple && !choices.isEmpty()
                || item.required() && !hasContent || item.photoRequired() && photos.isEmpty()
                || photos.size() > 1 || !hasContent && !photos.isEmpty()) throw invalidAnswer();
        if (!hasContent) return CheckResult.not_evaluated;
        switch (item.type()) {
            case choice, dropdown -> {
                if (!item.options().contains(value)) throw invalidAnswer();
            }
            case multipleChoice -> {
                if (hasDuplicates(choices) || !item.options().containsAll(choices)) throw invalidAnswer();
            }
            case number -> {
                if (value.length() > 64 || !value.matches("[+-]?\\d+(\\.\\d+)?")) throw invalidAnswer();
            }
            case text -> {
                if (item.maxLength() != null && value.length() > item.maxLength()) throw invalidAnswer();
            }
            case date -> validateDate(value, item.dateFormat());
            case image -> throw invalidAnswer();
        }
        return resultOf(item, answer);
    }

    private static void validateDate(String value, String format) {
        try {
            if ("YYYY-MM-DD HH:mm".equals(format)) {
                if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}")) throw invalidAnswer();
                if (LocalDateTime.parse(value, DATE_TIME).getYear() == 0) throw invalidAnswer();
            } else {
                if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw invalidAnswer();
                if (LocalDate.parse(value).getYear() == 0) throw invalidAnswer();
            }
        } catch (DateTimeParseException error) {
            throw invalidAnswer();
        }
    }

    /** 历史选择题按首项判正常；新题按任务快照中的异常选项判定。 */
    public static CheckResult resultOf(CheckItem item, Answer answer) {
        if (item == null || answer == null) return CheckResult.not_evaluated;
        if (item.type().isOptionType()) {
            var values = item.type() == ItemType.multipleChoice ? answer.values()
                    : answer.value() == null || answer.value().isBlank() ? null : List.of(answer.value());
            if (values == null || values.isEmpty() || item.options().isEmpty()) return CheckResult.not_evaluated;
            var abnormal = item.abnormalOptions();
            return (abnormal == null ? values.stream().anyMatch(value -> !item.options().get(0).equals(value))
                    : values.stream().anyMatch(abnormal::contains)) ? CheckResult.fail : CheckResult.pass;
        }
        if (item.type() != ItemType.number || answer.value() == null || answer.value().isBlank()
                || item.lowerLimit() == null && item.upperLimit() == null) return CheckResult.not_evaluated;
        // 缺失或不可解析的历史答案只展示原值，不把历史数据错误判为正常或中断导出。
        BigDecimal number;
        try { number = new BigDecimal(answer.value()); }
        catch (NumberFormatException ignored) { return CheckResult.not_evaluated; }
        return item.lowerLimit() != null && number.compareTo(item.lowerLimit()) < 0
                || item.upperLimit() != null && number.compareTo(item.upperLimit()) > 0
                ? CheckResult.fail : CheckResult.pass;
    }

    private static BusinessException invalidAnswer() {
        return new BusinessException("error.patrol.execution.answers", 400);
    }
}
