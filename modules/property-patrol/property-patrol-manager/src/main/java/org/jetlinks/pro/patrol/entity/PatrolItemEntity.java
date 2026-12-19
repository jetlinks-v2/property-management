package org.jetlinks.pro.patrol.entity;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import org.hswebframework.ezorm.rdb.mapping.annotation.ColumnType;
import org.hswebframework.ezorm.rdb.mapping.annotation.JsonCodec;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;
import org.jetlinks.pro.assets.annotation.Asset;

import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;
import java.sql.JDBCType;

/** 独立编辑的检查项；方案保存时将题目内容固定为自己的版本。 */
@Getter
@Setter
@EnableEntityEvent
@Table(name = "pt_item", indexes = @Index(name = "pt_item_project_category", columnList = "scopeKey,projectId,categoryId,itemType"))
@Asset(type = "patrolItem")
public class PatrolItemEntity extends PatrolRemovableConfigEntity {
    @Column(length = 64, nullable = false)
    @NotBlank
    @Size(max = 64)
    private String categoryId;

    @Column(length = 20, nullable = false)
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private String itemType;

    @Column(nullable = false)
    @JsonCodec
    @ColumnType(jdbcType = JDBCType.LONGVARCHAR, javaType = String.class)
    @NotNull
    @Valid
    private PatrolStandardEntity.CheckItem item;
}
