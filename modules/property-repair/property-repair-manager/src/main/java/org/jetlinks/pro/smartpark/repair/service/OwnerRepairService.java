package org.jetlinks.pro.smartpark.repair.service;

import jakarta.validation.constraints.*;
import org.hswebframework.ezorm.rdb.operator.dml.query.SortOrder;
import org.jetlinks.pro.smartpark.repair.entity.RepairProcessEntity;
import lombok.RequiredArgsConstructor;
import org.hswebframework.web.exception.NotFoundException;
import org.jetlinks.pro.property.base.space.PropertySpaceInfo;
import org.jetlinks.pro.smartpark.repair.api.CreateRepairRequest;
import org.jetlinks.pro.smartpark.repair.api.RepairActionRequest;
import org.jetlinks.pro.smartpark.repair.entity.RepairConfigurationEntity;
import org.jetlinks.pro.smartpark.repair.entity.RepairOrderEntity;
import org.jetlinks.pro.smartpark.repair.service.OwnerRepairScope.Room;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;
import java.util.*;

@Service
@RequiredArgsConstructor
public class OwnerRepairService {
    private final OwnerRepairScope scope;
    private final RepairOrderService orders;
    private final RepairProcessService processes;
    private final RepairFormOptionsService forms;
    private final RepairConfigurationService configurations;
    private final RepairConfigurationManager config;
    private final RepairOrderManager manager;
    private final RepairCreationService creation;
    private final RepairIntakeService intake;
    private final RepairQrAssetBinder binder;

    public record Choice(String id, String parentId, String kind, String name) {}
    public record Options(Map<String,Boolean> flags, List<Choice> choices) {}
    public record Input(@NotBlank @Size(max=64) String categoryId,
                        @NotNull @Min(1) @Max(2) Integer positionType, @Min(1) @Max(3) Integer urgency,
                        @Size(max=512) String location, @NotBlank @Size(max=64) String contactName,
                        @NotBlank @Pattern(regexp="^1[3-9]\\d{9}$|^(0\\d{2,3}-?)?\\d{7,8}$") String contactPhone,
                        @Size(max=800) String description, @NotNull @Size(max=50) List<@NotBlank String> labelIds,
                        @NotNull @Size(max=100) List<@NotBlank String> descriptionChoiceIds,
                        @NotNull @Size(max=20) List<@NotBlank String> attachmentIds) {
        CreateRepairRequest request(String project, String space, RepairFormOptions options) {
            var r = new CreateRepairRequest();
            r.setBusinessProjectId(project);
            r.setCategoryId(categoryId);
            r.setReportSource(2);
            r.setChannelId("owner-mobile");
            r.setContactName(contactName.trim());
            r.setContactPhone(contactPhone);
            r.setDescription(description == null ? "" : description.trim());
            r.setLabelIds(labelIds);
            r.setDescriptionChoiceIds(descriptionChoiceIds);
            r.setAttachmentIds(attachmentIds);
            r.setLocation(location);
            r.setUrgency(urgency);
            r.setPositionType(positionType);
            r.setSpaceId(space);
            options.normalizeStaff(r);
            // 公区报事也须保留发起房屋，位置按 positionType 和 location 展示。
            r.setSpaceId(space);
            return r;
        }
    }
    public record Urge(@NotNull @Min(0) Long version, @NotBlank @Size(max=64) String requestId) {}
    public record Row(String id, String number, String category, Integer status, Long version,
                      Long created, Integer positionType, String description) {
        static Row of(RepairOrderEntity order) {
            return new Row(order.getId(), order.getNumber(), order.getCategoryName(), order.getStatus(),
                order.getVersion(), order.getCreateTime(), order.getPositionType(), order.getDescription());
        }
    }
    public record Page(long total, List<Row> data) {}
    public record Step(String action, Integer status, Long time) {}
    public record Detail(Row order, String location, String contactName, String contactPhone,
                         Integer urgency, List<String> labels, List<String> attachmentIds, List<Step> steps) {}

    public Mono<Options> options(String project, String space) {
        return scope.require(project, space).flatMap(room -> forms.load(room.context(), project)
            .flatMap(form -> configurations.createQuery().where("applicationId", room.context().applicationId())
                .and("tenantId", room.context().tenantId()).and("businessProjectId", project)
                .and("enabled", true).in("kind", List.of("category","label","description"))
                .orderBy(SortOrder.asc(RepairConfigurationEntity::getSortIndex), SortOrder.asc(RepairConfigurationEntity::getId)).fetch()
                .filter(c -> "category".equals(c.getKind()) || form.show("label".equals(c.getKind())
                    ? "showReportLabel" : "showReportDescriptionChoice"))
                .map(c -> new Choice(c.getId(), c.getParentId(), c.getKind(),
                    "description".equals(c.getKind()) && c.getConfiguration()!=null
                        ? Objects.toString(c.getConfiguration().get("content"), c.getName()) : c.getName()))
                .collectList().map(choices -> new Options(form.values(), choices))));
    }

    @Transactional
    public Mono<Row> create(String project, String space, Input input) {
        return scope.require(project, space).flatMap(room -> forms.load(room.context(), project)
            .flatMap(form -> {
                var request = input.request(project, space, form);
                var channel = new RepairConfigurationEntity();
                channel.setId(request.getChannelId());
                channel.setName("业主端");
                var address = new PropertySpaceInfo();
                address.setId(space);
                address.setName(room.house().name());
                return config.enabled(input.categoryId(), "category", project, room.context())
                    .flatMap(category -> manager.validateFiles(request.getAttachmentIds())
                        .then(creation.create(request, room.project(), category, channel, room.context(), order -> {
                            order.setIntakeIdentity("owner");
                            order.setRegisterPhone(request.getContactPhone());
                            return intake.populate(order, request, category, room.context(), form);
                        }, order -> binder.bind("repairOrder", order.getId(), room.context(),
                            room.project().getOrganizationId()), address)));
            })).map(Row::of);
    }

    public Mono<Page> list(String project, String space, int page, int size) {
        return scope.require(project, space).flatMap(room -> {
            var query = room.query();
            query.toQuery().orderByDesc("createTime").orderByDesc("id");
            query.setPaging(true);
            query.setPageIndex(Math.max(0, Math.min(page, 1000000)));
            query.setPageSize(Math.max(1, Math.min(50, size)));
            return orders.queryPager(query)
                .map(result -> new Page(result.getTotal(), result.getData().stream().map(Row::of).toList()));
        });
    }

    private Mono<RepairOrderEntity> find(Room room, String id) {
        return orders.createQuery().setParam(room.query()).and("id", id).fetchOne()
            .switchIfEmpty(Mono.error(new NotFoundException()));
    }

    public Mono<Detail> detail(String project, String space, String id) {
        return scope.require(project, space).flatMap(room -> find(room, id).flatMap(order ->
            processes.createQuery().where("orderId", id).and("applicationId", room.context().applicationId())
                .and("tenantId", room.context().tenantId()).orderBy(SortOrder.asc(RepairProcessEntity::getOrderVersion), SortOrder.asc(RepairProcessEntity::getCreateTime))
                .fetch().map(p -> new Step(p.getAction(), p.getAfterStatus(), p.getCreateTime()))
                .collectList().map(steps -> new Detail(Row.of(order), order.getLocation(), order.getContactName(),
                    order.getContactPhone(), order.getUrgency(), order.getLabelNames(), order.getAttachmentIds(), steps))));
    }

    @Transactional
    public Mono<Row> urge(String project, String space, String id, Urge input) {
        return scope.require(project, space).flatMap(room -> find(room, id).flatMap(order -> {
            var request = new RepairActionRequest();
            request.setRequestId(input.requestId());
            request.setVersion(input.version());
            request.setDescription("业主催办");
            request.setAttachmentIds(List.of());
            return manager.applyAuthorized(order, room.context(), "urge", request);
        })).map(Row::of);
    }
}
