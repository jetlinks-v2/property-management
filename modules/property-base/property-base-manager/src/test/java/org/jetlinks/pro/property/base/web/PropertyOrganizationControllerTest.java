package org.jetlinks.pro.property.base.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import org.hswebframework.web.authorization.basic.define.DefaultBasicAuthorizeDefinition;
import org.jetlinks.pro.test.web.TestAuthentication;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PropertyOrganizationControllerTest {
    @Test
    void eachEndpointRequiresItsOwnMenuAction() throws Exception {
        for (String method :
                List.of("tree", "detail")) {
            var signature = method.equals("detail") ? new Class<?>[] {String.class} : new Class<?>[0];
            String action = "query";
            var definition =
                    DefaultBasicAuthorizeDefinition.from(
                            PropertyOrganizationController.class,
                            PropertyOrganizationController.class.getMethod(method, signature));
            assertTrue(
                    definition
                            .getResources()
                            .hasPermission(
                                    new TestAuthentication("operator")
                                            .addPermission("property-organization", action)));
            assertFalse(
                    definition.getResources().hasPermission(new TestAuthentication("ungranted")));
            assertFalse(
                    definition
                            .getResources()
                            .hasPermission(
                                    new TestAuthentication("other-module")
                                            .addPermission("organization", action)));
        }
    }

}
