package org.jetlinks.pro.property.base.user;

import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.Dimension;

/** 使用认证上下文中的人员维度。无绑定或身份不唯一时不匹配任何业务人员。 */
public final class PropertyPerson {
    private PropertyPerson() {}

    public static String id(Authentication auth) {
        var ids = auth.getDimensions("person").stream().map(Dimension::getId)
                .filter(id -> id != null && !id.isBlank()).distinct().limit(2).toList();
        return ids.size() == 1 ? ids.get(0) : "";
    }
}
