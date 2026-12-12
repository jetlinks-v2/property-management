package org.jetlinks.pro.property.base.organization;

/**
 * 经基础模块授权的物业项目，ID 为绑定组织的空间根节点 ID。
 *
 * @since 2.20.0
 */
public record PropertyProjectInfo(String id, String name, String organizationId) {
    public PropertyProjectInfo(String id, String name) {
        this(id, name, null);
    }
}
