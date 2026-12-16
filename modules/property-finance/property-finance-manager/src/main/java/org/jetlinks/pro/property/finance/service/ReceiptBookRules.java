package org.jetlinks.pro.property.finance.service;

import static org.jetlinks.pro.property.finance.service.FinanceScope.error;

import org.jetlinks.pro.property.finance.entity.ReceiptBookEntity;
import java.util.*;

final class ReceiptBookRules {
    private ReceiptBookRules() {}

    static long number(String text) {
        if (text == null || !text.matches("[0-9]{1,15}") || Long.parseLong(text) < 1)
            throw error("receipt_book_range", 400);
        return Long.parseLong(text);
    }

    static String format(ReceiptBookEntity book, long number) {
        return String.format(Locale.ROOT, "%0" + Math.max(1, book.getDigits()) + "d", number);
    }

    static void checkRange(List<ReceiptBookEntity> others, ReceiptBookEntity book) {
        if (book.getFirstNumber() > book.getLastNumber()) throw error("receipt_book_range", 400);
        if (others.stream().anyMatch(x -> !x.getId().equals(book.getId())
                && (book.getCode().equals(x.getCode()) || book.getFirstNumber() <= x.getLastNumber()
                && book.getLastNumber() >= x.getFirstNumber()))) throw error("receipt_book_overlap", 409);
    }

    static Long next(ReceiptBookEntity book, Set<Long> used) {
        long n = book.getFirstNumber();
        while (n <= book.getLastNumber() && used.contains(n)) n++;
        return n > book.getLastNumber() ? null : n;
    }

    static void checkBlank(ReceiptBookEntity book, Set<Long> used, long first, long last) {
        if (!"ACTIVE".equals(book.getState()) || first < book.getFirstNumber()
                || last > book.getLastNumber() || last < first || last - first >= 50)
            throw error("receipt_blank_range", 400);
        for (long n = first; n <= last; n++)
            if (used.contains(n)) throw error("receipt_number_used", 409);
    }

    static String text(String value, int limit, boolean required) {
        String clean = Objects.toString(value, "").trim();
        if (required && clean.isBlank() || clean.length() > limit) throw error("receipt_book_input", 400);
        return clean;
    }
}
