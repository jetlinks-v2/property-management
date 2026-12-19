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
}
