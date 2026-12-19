package org.jetlinks.pro.property.base.service;

import org.hswebframework.web.authorization.Dimension;
import org.hswebframework.web.authorization.DimensionType;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.authorization.simple.SimpleDimension;
import org.jetlinks.pro.assets.impl.supports.OrgAssetsAccessSupport;
import org.jetlinks.pro.authorize.OrgDimensionType;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Map;
import java.util.Set;

class SaasProjectSourceTest {
    private final SaasProjectSource source = new SaasProjectSource(null);
    private static final DimensionType PERSON = new DimensionType() {
        public String getId() { return "person"; }
        public String getName() { return "人员"; }
    };

    private static Dimension org(String id, Object direct) {
        return SimpleDimension.of(id, id, OrgDimensionType.org,
                direct == null ? Map.of() : Map.of(OrgAssetsAccessSupport.IS_DIRECT, direct));
    }

    @Test
    void withoutActivePersonEvenADirectOrganizationDoesNotGrantProjects() {
        var auth = new SimpleAuthentication();
        auth.setDimensions(List.of(org("company", true)));
        StepVerifier.create(source.memberships(auth)).expectNext(Set.of()).verifyComplete();
    }

    @Test
    void employeeNeedsNoPersonDirectoryPermissionAndCannotInheritOtherOrganizations() {
        var auth = new SimpleAuthentication();
        auth.setDimensions(List.of(SimpleDimension.of("employee", "员工", PERSON, Map.of()),
                org("a", true), org("b", "true"), org("child", false), org("unknown", null),
                SimpleDimension.of("parent", "总部", OrgDimensionType.parentOrg,
                        Map.of(OrgAssetsAccessSupport.IS_DIRECT, true))));
        StepVerifier.create(source.memberships(auth)).expectNext(Set.of("a", "b")).verifyComplete();
    }
}
