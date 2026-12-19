package org.jetlinks.pro.property.base.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.Getter;
import lombok.Setter;

import org.hswebframework.web.api.crud.entity.GenericEntity;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;

import java.util.List;

import javax.persistence.Column;
import javax.persistence.Table;

/** SaaS 空间全量镜像。组织绑定由平台实时提供。 */
@Getter
@Setter
@EnableEntityEvent
@Table(name = "pm_space")
public class PropertySpaceEntity extends GenericEntity<String> {
    @Column(length = 128, nullable = false)
    private String name;

    /** 来源编码只用于辅助识别，不能代替稳定的空间 ID。 */
    @Column(length = 64)
    private String sourceCode;

    @Column(length = 64)
    private String parentId;

    @Column(length = 64, nullable = false)
    private String rootId;

    @Column(length = 4096, nullable = false)
    private String fullName;

    @Column(length = 128)
    private String spaceKind;

    /** 来源空间类型，不使用物业字典重新定义层级。 */
    @Column(length = 64)
    private String spaceTypeId;

    @Column(length = 128)
    private String spaceTypeName;

    /** 每级类型及名称组成的可读位置，随来源类型改名一起刷新。 */
    @Column(length = 32768)
    private String spaceLocation;

    @Column private Long sortIndex;

    @Column(nullable = false)
    private Boolean leaf;

    @Column(nullable = false)
    @JsonIgnore
    private Boolean deleted;

    @Column private Long sourceUpdateTime;

    /** 从真实父链派生的展示信息，不持久化，也不按权限裁剪后的树推断层级。 */
    private List<SpaceSegment> spaceSegments = List.of();

    public record SpaceSegment(String id, String name, String typeId, String typeName) {}
}
