package org.jetlinks.pro.property.base.service;

import static org.junit.jupiter.api.Assertions.*;

import org.hswebframework.web.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.*;

class ArchiveImportMatcherTest {
    @Test
    void newCustomerNeedsNoSynchronizedUser() {
        var row = ArchiveImportMatcher.resolve(List.of(person("张三", "001")), "person",
                List.of(room("101", "园区/101"))).get(0);
        assertEquals("101", row.get("spaceId"));
        assertEquals("张三", row.get("name"));
        assertFalse(row.containsKey("userId"));
    }

    @Test
    void missingAndAmbiguousRoomPathsRejectTheRow() {
        var row = person("张三", "001");
        assertThrows(BusinessException.class, () -> ArchiveImportMatcher.resolve(List.of(row), "person", List.of()));
        assertThrows(BusinessException.class, () -> ArchiveImportMatcher.resolve(List.of(row), "person",
                List.of(room("101", "园区/101"), room("102", "园区/101"))));
    }

    static Map<String, Object> person(String name, String phone) {
        return Map.of("spacePath", "园区/101", "personName", name, "telephone", phone);
    }

    static PropertyHouseService.HouseView room(String id, String path) {
        var room = house(id, path);
        room.setRoom(true);
        room.setCompleted(true);
        return room;
    }

    static PropertyHouseService.HouseView house(String id, String path) {
        var h = new PropertyHouseService.HouseView();
        h.setSpaceId(id);
        h.setFullName(path);
        return h;
    }
}
