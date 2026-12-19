package org.jetlinks.pro.property.base.command;

import org.jetlinks.core.command.AbstractCommand;
import org.jetlinks.pro.property.base.archive.PropertyParkingOption;
import reactor.core.publisher.Mono;

import java.io.Serial;
import java.util.List;

/** 按空间类型列出项目车场或指定车场下的车位，无需完善档案。占用情况由业务模块判断。 */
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
