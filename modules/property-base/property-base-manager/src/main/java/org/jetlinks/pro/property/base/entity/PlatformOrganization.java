package org.jetlinks.pro.property.base.entity;

import lombok.Getter;
import lombok.Setter;
import java.util.List;

/** 当前请求中可见的平台组织，不映射物业数据库表。 */
@Getter
@Setter
public class PlatformOrganization {
    private String id;
    private String name;
    private String parentId;
    private String code;
    private Long sortIndex;
    private List<PlatformOrganization> children;
}
