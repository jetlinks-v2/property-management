package org.jetlinks.pro.property.warehouse.service;

import org.hswebframework.ezorm.core.param.Term;
import org.hswebframework.ezorm.rdb.metadata.RDBColumnMetadata;
import org.hswebframework.ezorm.rdb.metadata.RDBTableMetadata;
import org.hswebframework.ezorm.rdb.operator.builder.fragments.BatchSqlFragments;
import org.hswebframework.ezorm.rdb.operator.builder.fragments.SqlFragments;
import org.hswebframework.ezorm.rdb.operator.builder.fragments.term.AbstractTermFragmentBuilder;
import org.hswebframework.web.crud.configuration.TableMetadataCustomizer;
import org.jetlinks.pro.property.warehouse.entity.WarehouseStockEntity;
import org.jetlinks.pro.property.warehouse.model.WarehouseColumnFilters;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.beans.PropertyDescriptor;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.util.Set;

@Component
public class StockLookupTerm extends AbstractTermFragmentBuilder implements TableMetadataCustomizer {
    static final String TYPE = "warehouse-stock-lookup";

    public StockLookupTerm() {
        super(TYPE, "仓库、物资及物资类型");
    }

    @Override
    public void customColumn(Class<?> type, PropertyDescriptor property, Field field,
                             Set<Annotation> annotations, RDBColumnMetadata column) {
    }

    @Override
    public void customTable(Class<?> type, RDBTableMetadata table) {
        if (type == WarehouseStockEntity.class) table.getColumn("id").ifPresent(column -> column.addFeature(this));
    }

    @Override
    public SqlFragments createFragments(String name, RDBColumnMetadata column, Term term) {
        if (!(term.getValue() instanceof Filter filter)) {
            throw WarehouseErrors.invalid("invalid_status");
        }
        var query = new BatchSqlFragments().addSql(name, """
                in (select s.id from pm_wh_stock s
                    join pm_warehouse_master m on m.id = s.material_id and m.project_id = s.project_id
                    join pm_warehouse_master w on w.id = s.warehouse_id and w.project_id = s.project_id
                    where not m.deleted and not w.deleted
                """);
        if (filter.issueOnly()) query.addSql("and m.enabled and w.enabled and s.quantity > 0");
        if (StringUtils.hasText(filter.categoryId())) {
            query.addSql("and m.category_id = ?").addParameter(filter.categoryId());
        }
        contains(query, "and w.name like ?", filter.warehouseName());
        contains(query, "and m.name like ?", filter.materialName());
        contains(query, "and m.spec like ?", filter.spec());
        if (StringUtils.hasText(filter.keyword())) {
            String pattern = "%" + filter.keyword().trim() + "%";
            query.addSql("and (m.name like ? or m.code like ? or m.spec like ? or w.name like ? or w.code like ?)")
                    .addParameter(pattern, pattern, pattern, pattern, pattern);
        }
        return query.addSql(")");
    }

    private static void contains(BatchSqlFragments query, String sql, String value) {
        String pattern = WarehouseColumnFilters.pattern(value);
        if (pattern != null) query.addSql(sql).addParameter(pattern);
    }

    record Filter(String keyword, String categoryId, String warehouseName, String materialName, String spec, boolean issueOnly) {
        boolean active() {
            return issueOnly || StringUtils.hasText(keyword) || StringUtils.hasText(categoryId) || StringUtils.hasText(warehouseName)
                    || StringUtils.hasText(materialName) || StringUtils.hasText(spec);
        }
    }
}
