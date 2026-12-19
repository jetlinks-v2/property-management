package org.jetlinks.pro.property.base.user;

import java.io.Serializable;
import java.util.List;

/** 有效员工候选；主键为平台 personId，userIds 仅用于账号权限校验和投递，不暴露业主资料或完整用户档案。 */
public record PropertyEmployeeInfo(String id, String name, String telephone,
                                   List<String> organizationIds, String username, List<String> userIds) implements Serializable {
    public PropertyEmployeeInfo(String id, String name, String telephone, List<String> organizationIds, String username) {
        this(id, name, telephone, organizationIds, username, List.of());
    }
    public PropertyEmployeeInfo(String id, String name, String telephone, List<String> organizationIds) {
        this(id, name, telephone, organizationIds, null);
    }
}
