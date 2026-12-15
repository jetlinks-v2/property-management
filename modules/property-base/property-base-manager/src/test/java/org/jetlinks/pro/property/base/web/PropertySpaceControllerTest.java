package org.jetlinks.pro.property.base.web;

import jakarta.validation.Validation;
import org.hswebframework.web.authorization.basic.define.DefaultBasicAuthorizeDefinition;
import org.jetlinks.pro.test.web.TestAuthentication;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PropertySpaceControllerTest {
    @Test
    void bothProjectDirectoryEndpointsRequireSpaceQuery() throws Exception {
        for (var method : List.of(
                PropertySpaceController.class.getMethod("projectOrganizations", String.class),
                PropertySpaceController.class.getMethod("projectEmployees", String.class, String.class, int.class, int.class))) {
            var resources = DefaultBasicAuthorizeDefinition.from(PropertySpaceController.class, method).getResources();
            assertTrue(resources.hasPermission(new TestAuthentication("viewer").addPermission("property-space", "query")));
            assertFalse(resources.hasPermission(new TestAuthentication("operator").addPermission("property-space", "save")));
        }
    }

    @Test
    void batchBindingRequiresSpaceSaveAndValidRootVersions() throws Exception {
        var method = PropertySpaceController.class.getMethod(
                "bindAll", PropertySpaceController.BatchBindingUpdate.class);
        var definition = DefaultBasicAuthorizeDefinition.from(PropertySpaceController.class, method);
        assertTrue(definition.getResources().hasPermission(new TestAuthentication("operator")
                .addPermission("property-space", "save")));
        assertFalse(definition.getResources().hasPermission(new TestAuthentication("viewer")
                .addPermission("property-space", "query")));

        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var valid = new PropertySpaceController.BatchBindingUpdate("org", List.of(
                    new PropertySpaceController.BindingItem("root-a", 0L)));
            assertTrue(validator.validate(valid).isEmpty());
            assertFalse(validator.validate(new PropertySpaceController.BatchBindingUpdate("org", List.of(
                    new PropertySpaceController.BindingItem("root-a", 0L),
                    new PropertySpaceController.BindingItem("root-b", 4L)))).isEmpty());
            assertFalse(validator.validate(new PropertySpaceController.BatchBindingUpdate("org", List.of())).isEmpty());
            assertFalse(validator.validate(new PropertySpaceController.BatchBindingUpdate("org", List.of(
                    new PropertySpaceController.BindingItem("root-a", -1L)))).isEmpty());
        }
    }
}
