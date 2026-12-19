package org.jetlinks.pro.patrol.entity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Digits;
import com.fasterxml.jackson.annotation.JsonFormat;

import lombok.Getter;
import lombok.Setter;

import org.hswebframework.ezorm.rdb.mapping.annotation.ColumnType;
import org.hswebframework.ezorm.rdb.mapping.annotation.JsonCodec;
import org.hswebframework.web.crud.annotation.EnableEntityEvent;
import org.jetlinks.pro.assets.annotation.Asset;

import java.sql.JDBCType;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import javax.persistence.Column;
import javax.persistence.Table;

/** 巡更标准配置；只保存业务关系，身份与授权仍由 SaaS 管理。 */
@Getter
@Setter
@EnableEntityEvent
@Table(name = "pt_standard", indexes = @javax.persistence.Index(name = "pt_standard_project", columnList = "scopeKey,projectId,ownerOrganizationId"))
@Asset(type = "patrolStandard")
public class PatrolStandardEntity extends PatrolRemovableConfigEntity {
    /** 旧巡更标准名称最多 30 字；保留历史列宽，不截断已有名称。 */
    @Override
    @Size(max = 30)
    public String getName() {
        return super.getName();
    }

    @Column
    @JsonCodec
    @ColumnType(jdbcType = JDBCType.LONGVARCHAR, javaType = String.class)
    @NotEmpty
    @Size(max = 100)
    @Valid
    private List<@NotNull CheckItem> items = new ArrayList<>();

    /** 米；旧记录未配置时使用100米，不等同于设备定位精度。 */
    @Column
    @jakarta.validation.constraints.Min(10)
    @jakarta.validation.constraints.Max(1000)
    private Integer checkInRange = 100;

    public enum ItemType {
        number, text, choice, image, multipleChoice, dropdown, date;

        public boolean isOptionType() {
            return this == choice || this == multipleChoice || this == dropdown;
        }
    }

    /** 历史任务保存完整标准；缺少 type 的已部署选项标准仍按 choice 解释。 */
    public record CheckItem(
            @Size(max = 64) String id,
            @Size(max = 200) String title,
            boolean required,
            @Size(max = 50) List<@NotBlank @Size(max = 128) String> options,
            ItemType type,
            @Digits(integer = 18, fraction = 6) @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal lowerLimit,
            @Digits(integer = 18, fraction = 6) @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal upperLimit,
            @Size(max = 2000) String referenceText,
            // 保留已部署的请求/快照字段，实际选项异常规则以 options 首项为准。
            @Size(max = 50) List<@NotBlank @Size(max = 128) String> qualifiedOptions,
            boolean photoRequired,
            @Size(max = 64) String exampleFileId,
            // null 表示旧标准按首选项判正常；空列表表示新题目未标记异常选项。
            @JsonInclude(JsonInclude.Include.NON_NULL)
            @Size(max = 50) List<@NotBlank @Size(max = 128) String> abnormalOptions,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 32) String unit,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Min(0) @Max(9) Integer minPhotos,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Min(1) @Max(9) Integer maxPhotos,
            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean liveOnly,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Min(10) @Max(1000) Integer maxLength,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 200) String placeholder,
            @JsonInclude(JsonInclude.Include.NON_NULL)
            @Pattern(regexp = "YYYY-MM-DD( HH:mm)?") String dateFormat) {
        public CheckItem {
            type = type == null ? ItemType.choice : type;
            options = options == null ? List.of() : List.copyOf(options);
            qualifiedOptions = qualifiedOptions == null ? List.of() : List.copyOf(qualifiedOptions);
            abnormalOptions = abnormalOptions == null ? null : List.copyOf(abnormalOptions);
        }

        public CheckItem(String id, String title, boolean required, List<String> options, ItemType type,
                         BigDecimal lowerLimit, BigDecimal upperLimit, String referenceText, List<String> qualifiedOptions,
                         boolean photoRequired, String exampleFileId) {
            this(id, title, required, options, type, lowerLimit, upperLimit, referenceText,
                    qualifiedOptions, photoRequired, exampleFileId, null, null, null, null, null, null, null, null);
        }

        public CheckItem(String id, String title, boolean required, List<String> options) {
            this(id, title, required, options, ItemType.choice, null, null, null, List.of(), false, null);
        }
    }
}
