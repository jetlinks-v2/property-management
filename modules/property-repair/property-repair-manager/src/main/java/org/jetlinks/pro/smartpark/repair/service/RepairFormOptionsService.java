package org.jetlinks.pro.smartpark.repair.service;

import lombok.AllArgsConstructor;
import org.hswebframework.ezorm.rdb.operator.dml.query.SortOrder;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.smartpark.repair.entity.RepairConfigurationEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairOrderEntity;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 工单入口使用可信项目与应用读取业务规则；配置编辑、查询继续由原配置资产边界授权。 */
@Service @AllArgsConstructor
public class RepairFormOptionsService {
    private final RepairConfigurationService configurations;
    private final RepairDefaultLevelService defaultLevels;

    public Mono<RepairFormOptions> load(RepairContext context,String project) {
        return configurations.createQuery().where(RepairConfigurationEntity::getApplicationId,context.applicationId())
            .and(RepairConfigurationEntity::getBusinessProjectId,project).and("tenantId",context.tenantId())
            .and(RepairConfigurationEntity::getKind,"intakeOptions").fetchOne()
            .map(row->RepairFormOptions.from(row.getConfiguration()))
            .defaultIfEmpty(RepairFormOptions.from(Map.of()));
    }

    /** 表单选项归属已授权的业务项目，只投影发起工单所需的配置字段。 */
    Mono<List<StaffChoice>> staffChoices(RepairContext context, PropertyOrganizationInfo project) {
        return defaultLevels.ensure(context, project)
            .thenMany(enabledChoices(context, project.getId(),
                List.of("category", "channel", "label", "description", "level", "intakeOptions")))
            .map(StaffChoice::from)
            .collectList();
    }

    /** 工单已通过处理权限校验。只读取本动作的表单字段和节点回复语。 */
    Mono<List<StaffChoice>> actionChoices(RepairContext context, RepairOrderEntity order, String action) {
        var kinds = switch (action) {
            case "follow" -> order.getStatus() == 7 ? List.of("level", "reply") : List.of("reply");
            case "changeLevel" -> List.of("level");
            case "quote" -> List.of("reply", "repairPrice");
            case "finish", "close" -> List.of("reply");
            default -> throw new IllegalArgumentException("Unsupported repair action: " + action);
        };
        var choices = enabledChoices(context, order.getBusinessProjectId(), kinds)
            .filter(row -> !"reply".equals(row.getKind())
                || RepairCommerceService.matchesReplyNode(action, row.getConfiguration()))
            .map(StaffChoice::forAction);
        if ("follow".equals(action) && order.getStatus() == 7) {
            // 首次跟进使用工单分类的时限，与提交时读取的分类一致。
            choices = choices.concatWith(configurations.createQuery()
                .where("applicationId", context.applicationId()).and("tenantId", context.tenantId())
                .and("businessProjectId", order.getBusinessProjectId())
                .and("kind", "category").and("id", order.getCategoryId())
                .fetchOne().map(StaffChoice::forAction));
        }
        return choices.collectList();
    }

    private Flux<RepairConfigurationEntity> enabledChoices(RepairContext context, String projectId, List<String> kinds) {
        return configurations.createQuery().where("applicationId", context.applicationId())
            .and("tenantId", context.tenantId()).and("businessProjectId", projectId).and("enabled", true)
            .in("kind", kinds)
            .orderBy(SortOrder.asc(RepairConfigurationEntity::getSortIndex), SortOrder.asc(RepairConfigurationEntity::getId))
            .fetch();
    }

    public record StaffChoice(String id, String businessProjectId, String kind, String name, String parentId,
                              boolean enabled, Integer sortIndex, Map<String, Object> configuration) {
        private static StaffChoice from(RepairConfigurationEntity row) {
            var data = Objects.requireNonNullElse(row.getConfiguration(), Map.<String, Object>of());
            Map<String, Object> fields = switch (row.getKind()) {
                case "category" -> Map.of("deviceEnabled", Boolean.TRUE.equals(data.get("deviceEnabled")));
                case "description" -> Map.of("content", Objects.toString(data.get("content"), row.getName()));
                case "intakeOptions" -> new LinkedHashMap<>(RepairFormOptions.from(data).values());
                default -> Map.of();
            };
            return new StaffChoice(row.getId(), row.getBusinessProjectId(), row.getKind(), row.getName(),
                row.getParentId(), true, row.getSortIndex(), fields);
        }

        private static StaffChoice forAction(RepairConfigurationEntity row) {
            var data = Objects.requireNonNullElse(row.getConfiguration(), Map.<String, Object>of());
            var keys = switch (row.getKind()) {
                case "reply" -> List.of("content");
                case "category" -> List.of("finishTimeLimitDays", "flowEnabled", "flowConfigured");
                case "repairPrice" -> List.of("materialAmount", "artificialAmount");
                default -> List.<String>of();
            };
            Map<String, Object> fields = new LinkedHashMap<>();
            for (String key : keys) {
                if (data.get(key) != null) fields.put(key, data.get(key));
            }
            return new StaffChoice(row.getId(), row.getBusinessProjectId(), row.getKind(), row.getName(),
                row.getParentId(), Boolean.TRUE.equals(row.getEnabled()), row.getSortIndex(), fields);
        }
    }
}
