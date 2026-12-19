package org.jetlinks.pro.patrol.entity;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import org.hswebframework.ezorm.rdb.mapping.annotation.ColumnType;
import org.hswebframework.ezorm.rdb.mapping.annotation.JsonCodec;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;
import org.jetlinks.pro.assets.annotation.Asset;
import org.jetlinks.pro.patrol.domain.PatrolRule;

import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;
import javax.persistence.Transient;
import java.sql.JDBCType;
import java.util.List;

/** 可复用方案提供频次和题目，实际巡更角色及执行授权保留在点位指派。 */
@Getter
@Setter
@EnableEntityEvent
@Table(name = "pt_scheme", indexes = @Index(name = "pt_scheme_project", columnList = "scopeKey,projectId"))
@Asset(type = "patrolScheme")
public class PatrolSchemeEntity extends PatrolRemovableConfigEntity {
    @Column(length = 64, nullable = false)
    @Size(max = 64)
    private String defaultRoleId = "";

    @Column(nullable = false)
    @JsonCodec
    @ColumnType(jdbcType = JDBCType.LONGVARCHAR, javaType = String.class)
    @NotNull
    private PatrolRule rule;

    @Column(nullable = false)
    @JsonCodec
    @ColumnType(jdbcType = JDBCType.LONGVARCHAR, javaType = String.class)
    @NotEmpty
    @Size(max = 100)
    private List<@NotBlank @Size(max = 64) String> itemIds;

    @Column(nullable = false)
    @JsonCodec
    @ColumnType(jdbcType = JDBCType.LONGVARCHAR, javaType = String.class)
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private List<PatrolStandardEntity.CheckItem> items;

    @Transient
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private Long boundPointCount;
}
