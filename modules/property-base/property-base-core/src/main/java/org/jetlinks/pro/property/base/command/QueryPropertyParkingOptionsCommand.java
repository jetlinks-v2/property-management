package org.jetlinks.pro.property.base.command;

import org.jetlinks.core.command.AbstractCommand;
import org.jetlinks.pro.property.base.archive.PropertyParkingOption;
import reactor.core.publisher.Mono;

import java.io.Serial;
import java.util.List;

/** 不传车库时列出项目车库，指定车库时仅返回其直属车位。占用情况由业务模块判断。 */
public class QueryPropertyParkingOptionsCommand
        extends AbstractCommand<Mono<List<PropertyParkingOption>>, QueryPropertyParkingOptionsCommand> {
    @Serial private static final long serialVersionUID = 1L;
    public static final String SERVICE_ID = QueryPropertyHousesCommand.SERVICE_ID;

    public String getProjectId() {
        return getOrNull("projectId", String.class);
    }

    public void setProjectId(String value) {
        with("projectId", value);
    }

    public String getGarageId() {
        return getOrNull("garageId", String.class);
    }

    public void setGarageId(String value) {
        with("garageId", value);
    }
}
