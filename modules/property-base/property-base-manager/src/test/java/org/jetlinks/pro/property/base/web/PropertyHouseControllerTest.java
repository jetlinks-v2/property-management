package org.jetlinks.pro.property.base.web;

import org.hswebframework.web.authorization.basic.define.DefaultBasicAuthorizeDefinition;
import org.jetlinks.pro.test.web.TestAuthentication;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PropertyHouseControllerTest {
    @Test
    void saveRequiresHousePermission() throws Exception {
        var method = PropertyHouseController.class.getMethod("save", String.class, String.class,
                org.jetlinks.pro.property.base.service.PropertyHouseService.HouseWrite.class);
        var resources = DefaultBasicAuthorizeDefinition.from(PropertyHouseController.class, method).getResources();
        assertTrue(resources.hasPermission(new TestAuthentication("editor").addPermission("property-house", "save")));
        assertFalse(resources.hasPermission(new TestAuthentication("viewer").addPermission("property-house", "query")));
    }

    @Test
    void houseOperationsRequireTheirOwnButtonPermissions() {
        var actions = java.util.Map.of(
                "template", "import", "importFile", "import", "export", "export",
                "delete", "delete", "detail", "query", "query", "query");
        var checked = new java.util.HashSet<String>();
        for (var method : PropertyHouseController.class.getDeclaredMethods()) {
            var action = actions.get(method.getName());
            if (action == null) continue;
            var resources = DefaultBasicAuthorizeDefinition.from(PropertyHouseController.class, method).getResources();
            assertTrue(resources.hasPermission(new TestAuthentication("allowed")
                    .addPermission("property-house", action)), method.getName());
            assertFalse(resources.hasPermission(new TestAuthentication("other")
                    .addPermission("property-house", "query".equals(action) ? "save" : "query")), method.getName());
            checked.add(method.getName());
        }
        org.junit.jupiter.api.Assertions.assertEquals(actions.keySet(), checked);
    }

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
