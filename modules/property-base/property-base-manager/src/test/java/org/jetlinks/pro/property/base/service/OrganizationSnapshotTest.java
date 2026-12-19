package org.jetlinks.pro.property.base.service;

import org.jetlinks.pro.property.base.entity.PropertyOrganizationEntity;
import org.jetlinks.pro.property.base.organization.OrganizationType;
import org.jetlinks.sdk.server.auth.OrganizationInfo;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OrganizationSnapshotTest {
    private OrganizationInfo node(String id, String parent, String name) {
        var node = new OrganizationInfo();
        node.setId(id);
        node.setParentId(parent);
        node.setName(name);
        return node;
    }

    @Test
    void normalizesRootAndRetainsParentIdForPartialTrees() {
        var root = new org.jetlinks.sdk.server.auth.OrganizationInfo();
        root.setId("root"); root.setName("根组织"); root.setParentId("-1");
        assertNull(OrganizationSnapshot.from(java.util.List.of(root)).get("root").getParentId());
        root.setParentId("unknown");
        assertEquals("unknown", OrganizationSnapshot.from(List.of(root)).get("root").getParentId());
    }

    @Test
    void flattensCompleteTreeAndKeepsSourceIdentity() {
        var company = node("company", null, "重庆公司");
        company.setChildren(List.of(node("park", "company", "5G园区")));
        var snapshot = OrganizationSnapshot.from(List.of(company));
        assertEquals(2, snapshot.size());
        assertEquals("company", snapshot.get("park").getParentId());
    }

    @Test
    void rejectsDuplicateOrCyclicTrees() {
        assertThrows(
                RuntimeException.class,
                () ->
                        OrganizationSnapshot.from(
                                List.of(node("a", null, "公司"), node("a", null, "重复"))));
        assertThrows(
                RuntimeException.class,
                () -> OrganizationSnapshot.from(List.of(node("a", "b", "A"), node("b", "a", "B"))));
    }
}
