package org.jetlinks.pro.smartpark.repair.api;

import java.io.Serializable;
import java.util.List;

public record PatrolRepairOptions(List<Option> categories, List<Option> levels) implements Serializable {
    public record Option(String id, String name) implements Serializable {}
}
