package org.jetlinks.pro.smartpark.repair.service;

import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.hswebframework.web.id.IDGenerator;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.smartpark.repair.asset.RepairAssetType;
import org.jetlinks.pro.smartpark.repair.entity.RepairCategoryInitializationEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairConfigurationEntity;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RepairDefaultCategoryService {
    private static final List<String> DEFAULTS = readDefaults();

    private final RepairContextProvider contexts;
    private final RepairDirectory directory;
    private final RepairConfigurationService configurations;
    private final ReactiveRepository<RepairCategoryInitializationEntity, String> initializations;

    @Transactional
    public Mono<Integer> initialize(String projectId) {
        return contexts.current().flatMap(context -> directory.project(projectId)
            .then(Mono.defer(() -> initializeProject(context, projectId))));
    }

    private Mono<Integer> initializeProject(RepairContext context, String projectId) {
        var receipt = new RepairCategoryInitializationEntity();
        receipt.setId(UUID.nameUUIDFromBytes(
            (context.applicationId() + "\n" + projectId).getBytes(StandardCharsets.UTF_8)).toString());
        receipt.setApplicationId(context.applicationId());
        receipt.setBusinessProjectId(projectId);

        return initializations.findById(receipt.getId()).hasElement().flatMap(initialized -> {
            if (initialized) return Mono.just(0);
            return configurations.createQuery()
                .where(RepairConfigurationEntity::getApplicationId, context.applicationId())
                .and(RepairConfigurationEntity::getBusinessProjectId, projectId)
                .and(RepairConfigurationEntity::getKind, "category")
                .count()
                .flatMap(count -> count > 0 ? Mono.just(0) : insertDefaults(receipt, context, projectId));
        });
    }

    private Mono<Integer> insertDefaults(RepairCategoryInitializationEntity receipt, RepairContext context, String projectId) {
        var rows = buildCategories(context, projectId, System.currentTimeMillis());
        // 主键阻止并发重复初始化，初始化记录、分类和资产绑定在同一事务内提交。
        return initializations.insert(receipt)
            .then(configurations.insertBatch(Mono.just(rows)))
            .thenMany(AssetsHolder.bindAssets(Flux.fromIterable(rows),
                RepairAssetType.repairConfiguration, RepairConfigurationEntity::getId))
            .then(Mono.just(rows.size()));
    }

    static List<RepairConfigurationEntity> buildCategories(RepairContext context, String projectId, long now) {
        var pathIds = new HashMap<String, String>();
        var rows = new ArrayList<RepairConfigurationEntity>(DEFAULTS.size());
        for (String line : DEFAULTS) {
            String[] fields = line.split("\\|", -1);
            String parentPath = fields[0];
            String name = fields[1];

            var row = new RepairConfigurationEntity();
            row.setId(IDGenerator.MD5.generate());
            row.setApplicationId(context.applicationId());
            row.setBusinessProjectId(projectId);
            row.setExtension("tenantId", context.tenantId());
            row.setKind("category");
            row.setName(name);
            if (!parentPath.isEmpty()) {
                String parentId = pathIds.get(parentPath);
                if (parentId == null) throw new IllegalStateException("Missing default repair category: " + parentPath);
                row.setParentId(parentId);
            }
            row.setEnabled(true);
            row.setSortIndex(rows.size() + 1);
            row.setConfiguration(Map.of("flowConfigured", false, "flowEnabled", true));
            row.setCreatorId(context.userId());
            row.setCreatorName(context.userName());
            row.setCreateTime(now);
            row.setModifyTime(now);
            RepairConfigurationRules.validate(row);

            String path = parentPath.isEmpty() ? name : parentPath + " / " + name;
            if (pathIds.putIfAbsent(path, row.getId()) != null) {
                throw new IllegalStateException("Duplicate default repair category: " + path);
            }
            rows.add(row);
        }
        return rows;
    }

    private static List<String> readDefaults() {
        try {
            return new ClassPathResource("repair-category-defaults.txt")
                .getContentAsString(StandardCharsets.UTF_8).lines().toList();
        } catch (IOException e) {
            throw new IllegalStateException("Unable to load default repair categories", e);
        }
    }
}
