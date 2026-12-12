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
    void multipartUploadAndRemovalRequireSealActionWhileReadRequiresQuery() throws Exception {
        for (String name : List.of("uploadSeal", "removeSeal", "readSeal")) {
            Class<?>[] signature = switch (name) {
                case "uploadSeal" -> new Class<?>[] {
                        String.class, long.class, org.springframework.http.codec.multipart.FilePart.class};
                case "removeSeal" -> new Class<?>[] {String.class, long.class};
                default -> new Class<?>[] {String.class};
            };
            String action = name.equals("readSeal") ? "query" : "seal";
            var definition = DefaultBasicAuthorizeDefinition.from(PropertyOrganizationController.class,
                    PropertyOrganizationController.class.getMethod(name, signature));
            assertTrue(definition.getResources().hasPermission(new TestAuthentication("operator")
                    .addPermission("property-organization", action)));
            assertFalse(definition.getResources().hasPermission(new TestAuthentication("type-only")
                    .addPermission("property-organization", "save")));
            assertFalse(definition.getResources().hasPermission(new TestAuthentication("ungranted")));
        }
    }

    @Test
    void sealRequiresDedicatedActionAndExplicitFileAndVersion() throws Exception {
        var method = PropertyProjectSealController.class.getMethod("updateSeal", String.class,
                PropertyProjectSealController.SealUpdate.class);
        var definition = DefaultBasicAuthorizeDefinition.from(PropertyProjectSealController.class, method);
        assertTrue(definition.getResources().hasPermission(new TestAuthentication("operator")
                .addPermission("property-organization", "seal")));
        assertFalse(definition.getResources().hasPermission(new TestAuthentication("type-only")
                .addPermission("property-organization", "save")));
        assertFalse(definition.getResources().hasPermission(new TestAuthentication("ungranted")));
        var mapper = new ObjectMapper();
        var type = PropertyProjectSealController.SealUpdate.class;
        assertThrows(Exception.class, () -> mapper.readValue("{\"version\":1}", type));
        assertNull(mapper.readValue("{\"fileId\":null,\"version\":1}", type).fileId());
        try (var validator = Validation.buildDefaultValidatorFactory()) {
            assertFalse(validator.getValidator().validate(new PropertyProjectSealController.SealUpdate("file", -1L)).isEmpty());
            assertFalse(validator.getValidator().validate(new PropertyProjectSealController.SealUpdate("file", null)).isEmpty());
            assertFalse(validator.getValidator().validate(new PropertyProjectSealController.SealUpdate("", 1L)).isEmpty());
        }
    }
    @Test
    void eachEndpointRequiresItsOwnMenuAction() throws Exception {
        for (String method :
                List.of("tree", "detail", "status", "synchronize")) {
            var signature = method.equals("detail") ? new Class<?>[] {String.class} : new Class<?>[0];
            String action = method.equals("synchronize") ? "sync" : "query";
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
