package org.jetlinks.pro.property.base.message;

import org.jetlinks.pro.property.base.entity.MessageEntry;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ProjectBannersTest {
    @Test
    void disabledOrDeletedDefaultDoesNotReappear() {
        var actor = new MessageAccess.Actor("tenant", "app", "project", "user", "name", "property");
        var row = new MessageEntry();
        row.setId(MessageStore.key(actor, "banner", "default-fire"));
        row.setApplicationId("app");
        row.setDeleted(true);
        assertEquals(List.of("default-prepay"), ProjectBanners.missing(List.of(row), "tenant", "project"));
        assertEquals(2, ProjectBanners.missing(List.of(row), "tenant", "other").size());
    }

    @Test
    void activityRequiresAnIdAndHonorsSchedule() {
        var row = new MessageModels.Banner("预存", null, "activity", null, 5L, 10L, 1, "prepay", "a", null, null, null);
        ProjectBanners.validate(row);
        assertFalse(row.visible(4));
        assertTrue(row.visible(5));
        assertFalse(row.visible(10));
        assertThrows(org.hswebframework.web.exception.BusinessException.class, () -> ProjectBanners.validate(
                new MessageModels.Banner("预存", null, "activity", null, null, null, 1, "prepay", null, null, null, null)));
        ProjectBanners.DEFAULTS.values().forEach(ProjectBanners::validate);
    }
}
