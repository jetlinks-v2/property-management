package org.jetlinks.pro.property.base.command;

import static org.jetlinks.pro.property.base.service.ArchiveScope.error;

import lombok.RequiredArgsConstructor;

import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.hswebframework.web.authorization.annotation.Authorize;
import org.jetlinks.core.annotation.command.CommandHandler;
import org.jetlinks.pro.annotation.command.CommandService;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.archive.PropertyHouseContext;
import org.jetlinks.pro.property.base.archive.PropertyHouseCustomer;
import org.jetlinks.pro.property.base.archive.PropertyHouseInfo;
import org.jetlinks.pro.property.base.archive.PropertyHousePage;
import org.jetlinks.pro.property.base.archive.PropertyParkingOption;
import org.jetlinks.pro.property.base.customer.CustomerView;
import org.jetlinks.pro.property.base.customer.RelationshipView;
import org.jetlinks.pro.property.base.service.ArchiveScope;
import org.jetlinks.pro.property.base.service.PropertyCustomerService;
import org.jetlinks.pro.property.base.service.PropertyHouseService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.NoTransactionException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.reactive.TransactionSynchronizationManager;

import reactor.core.publisher.Mono;

import java.util.List;

/**
 * 房屋和当前客户公共边界；复用档案范围校验，消费模块仅依赖core契约。
 *
 * @see QueryPropertyHousesCommand
 * @see QueryPropertyHouseContextCommand
 * @since 2.20.0
 */
@Component
@Authorize
@RequiredArgsConstructor
@CommandService(id = QueryPropertyHousesCommand.SERVICE_ID, name = "物业房屋资料服务")
public class PropertyHouseCommandSupport {
    private final PropertyHouseService houses;
    private final PropertyCustomerService customers;
    private final ArchiveScope scope;

    @CommandHandler(name = "查询项目车库或车位", description = "按有权读取的车位档案和直属父空间查询")
    public Mono<List<PropertyParkingOption>> queryParkingOptions(QueryPropertyParkingOptionsCommand command) {
        return houses.parkingOptions(command.getProjectId(), command.getGarageId());
    }

    @CommandHandler(name = "汇总授权房屋", description = "按当前组织及空间权限统计末级房屋、面积及字典房态，不触发同步")
    public Mono<org.jetlinks.pro.property.base.archive.PropertyHouseSummary> queryHouseSummary(
            QueryPropertyHouseSummaryCommand command) {
        return houses.summary(command.getProjectIds());
    }

    @CommandHandler(name = "查询可用房屋", description = "返回当前授权项目及空间范围中已完善资料的各层级空间房屋分页")
    public Mono<PropertyHousePage> queryHouses(QueryPropertyHousesCommand command) {
        return Mono.defer(
                () -> {
                    if (command.getPageIndex() < 0
                            || command.getPageSize() < 1
                            || command.getPageSize() > 200
                            || (command.getKeyword() != null
                                    && command.getKeyword().length() > 200))
                        return Mono.error(error("invalid_query", 400));
                    var query = new QueryParamEntity();
                    query.setPageIndex(command.getPageIndex());
                    query.setPageSize(command.getPageSize());
                    query.and("completed", "eq", true);
                    if (command.getKeyword() != null && !command.getKeyword().isBlank())
                        query.and("fullName", "like", command.getKeyword().trim());
                    query.orderBy("fullName");
                    query.orderBy("id");
                    Mono<QueryParamEntity> scopedQuery = command.isCustomerBound()
                            ? customers.boundSpaceIds(command.getProjectId()).map(ids -> {
                                query.and("spaceId", "in", ids);
                                return query;
                            })
                            : Mono.just(query);
                    return scopedQuery.flatMap(value -> houses.query(
                                    command.getProjectId(), command.getSpaceId(), value))
                            .map(
                                    page ->
                                            new PropertyHousePage(
                                                    page.getTotal(),
                                                    page.getPageIndex(),
                                                    page.getPageSize(),
                                                    page.getData().stream()
                                                            .map(PropertyHouseCommandSupport::house)
                                                            .toList()));
                });
    }

    @Transactional
    @CommandHandler(name = "查询房屋业务资料", description = "返回已完善空间房屋和本空间当前客户，不包含已结束或逻辑删除关系")
    // 独立服务只在本次读取事务持锁；不承诺跨服务事务或锁延续到收费写入。
    public Mono<PropertyHouseContext> queryHouseContext(QueryPropertyHouseContextCommand command) {
        Mono<Void> lock =
                command.isForUpdate()
                        ? scope.project(command.getProjectId())
                                .then(TransactionSynchronizationManager.forCurrentTransaction())
                                .onErrorMap(
                                        NoTransactionException.class,
                                        failure -> error("transaction_required", 409))
                                .then(scope.lock(command.getProjectId()))
                        : Mono.empty();
        return lock.then(houses.detail(command.getProjectId(), command.getSpaceId()))
                .flatMap(
                        row -> {
                            if (!Boolean.TRUE.equals(row.getCompleted()))
                                return Mono.error(error("house_incomplete", 409));
                            return customers
                                    .export(
                                            command.getProjectId(),
                                            command.getSpaceId(),
                                            new QueryParamEntity())
                                    .map(
                                            rows ->
                                                    new PropertyHouseContext(
                                                            house(row),
                                                            currentCustomers(
                                                                    command.getSpaceId(), rows)));
                        });
    }

    private static List<PropertyHouseCustomer> currentCustomers(
            String spaceId, List<CustomerView> rows) {
        return rows.stream()
                .flatMap(
                        customer ->
                                customer.getRelationships().stream()
                                        .filter(
                                                link ->
                                                        spaceId.equals(link.getSpaceId())
                                                                && link.getEndTime() == null
                                                                && !Boolean.TRUE.equals(
                                                                        link.getDeleted()))
                                        .map(link -> customer(customer, link)))
                .toList();
    }

    private static PropertyHouseCustomer customer(CustomerView customer, RelationshipView link) {
        return new PropertyHouseCustomer(
                link.getId(),
                customer.getId(),
                customer.getUserId(),
                customer.getCustomerType(),
                customer.getName(),
                customer.getTelephone(),
                link.getNature(),
                link.getStartTime(),
                link.getVersion(),
                customer.getVersion());
    }

    private static PropertyHouseInfo house(PropertyHouseService.HouseView row) {
        return new PropertyHouseInfo(
                row.getSpaceId(),
                row.getProjectId(),
                row.getName(),
                row.getFullName(),
                row.getSpaceTypeId(),
                row.getSpaceTypeName(),
                row.getSpaceLocation(),
                row.getBillingArea(),
                row.getBuildingArea(),
                row.getInsideArea(),
                row.getDeliveryDate(),
                row.getVersion());
    }
}
