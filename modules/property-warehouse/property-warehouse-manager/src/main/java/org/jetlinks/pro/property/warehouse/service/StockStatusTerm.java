package org.jetlinks.pro.property.warehouse.service;

import org.hswebframework.ezorm.core.param.Term;
import org.hswebframework.ezorm.rdb.metadata.RDBColumnMetadata;
import org.hswebframework.ezorm.rdb.metadata.RDBTableMetadata;
import org.hswebframework.ezorm.rdb.operator.builder.fragments.BatchSqlFragments;
import org.hswebframework.ezorm.rdb.operator.builder.fragments.SqlFragments;
import org.hswebframework.ezorm.rdb.operator.builder.fragments.term.AbstractTermFragmentBuilder;
import org.hswebframework.web.crud.configuration.TableMetadataCustomizer;
import org.jetlinks.pro.property.warehouse.entity.WarehouseStockEntity;
import org.springframework.stereotype.Component;

import java.beans.PropertyDescriptor;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.util.Set;

/** Compare against the current safety stock so changing the material applies to the next query. */
@Component
public class StockStatusTerm extends AbstractTermFragmentBuilder implements TableMetadataCustomizer {
    static final String TYPE = "warehouse-stock-status";

    public StockStatusTerm() {
        super(TYPE, "库存状态");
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
        String condition = switch (String.valueOf(term.getValue())) {
            case "outOfStock" -> "s.quantity = 0";
            case "lowStock" -> "s.quantity > 0 and s.quantity < coalesce(m.safety_quantity, 0)";
            case "normalStock" -> "s.quantity > 0 and s.quantity >= coalesce(m.safety_quantity, 0)";
            default -> throw WarehouseErrors.invalid("invalid_status");
        };
        return new BatchSqlFragments().addSql(name,
                "in (select s.id from pm_wh_stock s join pm_warehouse_master m"
                + " on m.id = s.material_id and m.project_id = s.project_id where", condition, ")");
    }
}
