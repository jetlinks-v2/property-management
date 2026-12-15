package org.jetlinks.pro.property.base.web;

import org.hswebframework.web.authorization.basic.define.DefaultBasicAuthorizeDefinition;
import org.jetlinks.pro.test.web.TestAuthentication;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PropertyHouseControllerTest {
    @Test
    void garageAndSlotOptionsRequireHouseQuery() throws Exception {
        for (var method : List.of(
                PropertyHouseController.class.getMethod("garages", String.class),
                PropertyHouseController.class.getMethod("parkingSlots", String.class, String.class))) {
            var resources = DefaultBasicAuthorizeDefinition.from(PropertyHouseController.class, method).getResources();
            assertTrue(resources.hasPermission(new TestAuthentication("viewer").addPermission("property-house", "query")));
            assertFalse(resources.hasPermission(new TestAuthentication("other").addPermission("property-space", "query")));
        }
    }
}
