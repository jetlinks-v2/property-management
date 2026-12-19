package org.jetlinks.pro.property.oa.entity;

import lombok.Getter;
import lombok.Setter;
import org.hswebframework.ezorm.rdb.mapping.annotation.ColumnType;
import org.hswebframework.web.api.crud.entity.GenericEntity;

import javax.persistence.Column;
import javax.persistence.Index;
import javax.persistence.Table;
import java.sql.JDBCType;

/**
 * 每条档案、排班、模板版本、申请单独存储。业务键在公司内唯一，
 * accountKey 仅在员工档案上使用，防止同租户多个公司重复绑定同一账号。
 * 资产校验由 OfficeAccess 按关联小区执行，禁止暴露通用实体 CRUD。
 */
@Getter
@Setter
@Table(name = "pm_oa_entry", indexes = {
    @Index(name = "uk_pm_oa_key", columnList = "tenantId,companyId,kind,businessKey", unique = true),
    @Index(name = "uk_pm_oa_account", columnList = "tenantId,accountKey", unique = true),
    @Index(name = "idx_pm_oa_date", columnList = "tenantId,companyId,kind,workDay")
})
public class OfficeEntry extends GenericEntity<String> {
    @Column(length = 128, nullable = false)
    private String tenantId;
    @Column(length = 64, nullable = false)
    private String companyId;
    @Column(length = 32, nullable = false)
    private String kind;
    @Column(length = 256, nullable = false)
    private String businessKey;
    @Column(length = 128)
    private String accountKey;
    @Column(length = 10)
    private String workDay;
    @Column(nullable = false)
    private Long revision;
    @Column(nullable = false)
    @ColumnType(jdbcType = JDBCType.LONGVARCHAR, javaType = String.class)
    private String payload;
}
