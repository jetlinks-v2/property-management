package org.jetlinks.pro.property.base.web;

import org.hswebframework.web.authorization.basic.define.DefaultBasicAuthorizeDefinition;
import org.jetlinks.pro.test.web.TestAuthentication;
import org.junit.jupiter.api.Test;


import static org.junit.jupiter.api.Assertions.*;

class PropertyUserControllerTest {
    @Test
    void everyRouteRequiresMatchingMenuActionAndNoGenericDeletionExists() {
        for (var method : PropertyUserController.class.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) continue;
            assertEquals("query", method.getName());
            String action = "query";
            var definition =
                    DefaultBasicAuthorizeDefinition.from(PropertyUserController.class, method);
            assertTrue(
                    definition
                            .getResources()
                            .hasPermission(
                                    new TestAuthentication("operator")
                                            .addPermission("property-user", action)));
            assertFalse(
                    definition.getResources().hasPermission(new TestAuthentication("ungranted")));
            assertFalse(
                    definition
                            .getResources()
                            .hasPermission(
                                    new TestAuthentication("saas-user")
                                            .addPermission("user", action)));
            assertNull(
                    method.getAnnotation(
                            org.springframework.web.bind.annotation.DeleteMapping.class));
        }
        assertEquals(Object.class, PropertyUserController.class.getSuperclass());
    }
}
