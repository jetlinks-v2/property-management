package org.jetlinks.pro.property.finance.service;

import org.jetlinks.pro.property.finance.entity.ReceiptBookEntity;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.jetlinks.pro.property.finance.service.ReceiptBookRules.*;

class ReceiptBookRulesTest {
    static ReceiptBookEntity book(String id, long first, long last) {
        var b = new ReceiptBookEntity();
        b.setId(id);
        b.setCode(id);
        b.setFirstNumber(first);
        b.setLastNumber(last);
        b.setDigits(6);
        b.setState("ACTIVE");
        return b;
    }

    @Test void assignsFirstGapAndNeverReusesConsumedNumbers() {
        var b = book("A", 1, 4);
        assertEquals("000002", format(b, next(b, Set.of(1L, 3L))));
        assertNull(next(b, Set.of(1L, 2L, 3L, 4L)));
        assertEquals(7, number("000007"));
        for (var value : List.of("0", "-1", "1.1", "1e1", "1111111111111111"))
            assertThrows(RuntimeException.class, () -> number(value));
    }

    @Test void rejectsOverlappingRangesAndDuplicateCodes() {
        var existing = List.of(book("A", 10, 20));
        checkRange(existing, book("B", 21, 30));
        assertThrows(RuntimeException.class, () -> checkRange(existing, book("B", 20, 21)));
        assertThrows(RuntimeException.class, () -> checkRange(existing, book("A2", 1, 22)));
        var b = book("B", 21, 22);
        b.setCode("A");
        assertThrows(RuntimeException.class, () -> checkRange(existing, b));
    }

    @Test void blankRangeMustBeWhollyUnusedInAnActiveBook() {
        var b = book("A", 1, 100);
        checkBlank(b, Set.of(), 1, 50);
        assertThrows(RuntimeException.class, () -> checkBlank(b, Set.of(3L), 1, 5));
        assertThrows(RuntimeException.class, () -> checkBlank(b, Set.of(), 1, 51));
        assertThrows(RuntimeException.class, () -> checkBlank(b, Set.of(), 99, 101));
        b.setState("STOCK");
        assertThrows(RuntimeException.class, () -> checkBlank(b, Set.of(), 1, 1));
    }
}
