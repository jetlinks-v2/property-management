package org.jetlinks.pro.smartpark.repair.service;

import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.pro.property.base.archive.PropertyHouseInfo;
import org.jetlinks.pro.property.base.organization.PropertyOrganizationInfo;
import org.jetlinks.pro.smartpark.repair.api.RepairActionRequest;
import org.jetlinks.pro.smartpark.repair.entity.RepairOrderEntity;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OwnerRepairServiceTest {
    private OwnerRepairService.Input input(int position) {
        return new OwnerRepairService.Input("cat", position, 1, "花园", "业主", "13800000000",
            " 灯不亮 ", List.of("label"), List.of("choice"), List.of("image"));
    }

    @Test void publicAreaCannotLoseRoomAndHiddenFieldsAreDiscarded() {
        var form = RepairFormOptions.from(Map.of("showReportUrgency",false, "showMediaUpload",false,
            "showReportLabel",false, "showReportDescriptionChoice",false));
        var request = input(1).request("project","room",form);
        assertEquals("room",request.getSpaceId());
        assertEquals("花园",request.getLocation());
        assertEquals(2,request.getReportSource());
        assertEquals("owner-mobile",request.getChannelId());
        assertNull(request.getUrgency());
        assertTrue(request.getAttachmentIds().isEmpty());
        assertTrue(request.getLabelIds().isEmpty());
        assertTrue(request.getDescriptionChoiceIds().isEmpty());
        assertEquals("灯不亮",request.getDescription());
        assertNull(input(2).request("project","room",form).getLocation());
    }

    @Test void listAndDetailRequireTheSameRoomAndReporter() {
        var project = new PropertyOrganizationInfo();
        project.setId("project");
        var house = mock(PropertyHouseInfo.class);
        when(house.spaceId()).thenReturn("room");
        var room = new OwnerRepairScope.Room(new RepairContext("tenant","app","user","name"), project, house);
        var terms = room.query().getTerms().stream()
            .collect(Collectors.toMap(t -> t.getColumn(), t -> t.getValue()));
        assertEquals(Map.of("tenantId","tenant","applicationId","app","businessProjectId","project",
            "spaceId","room","reporterId","user","reportSource",2,"intakeIdentity","owner"), terms);
    }

    @Test void reminderNeverReopensClosedOrders() {
        var row = new RepairOrderEntity();
        for (int status=0;status<=9;status++) {
            row.setStatus(status);
            if (List.of(2,3,4,5).contains(status)) {
                assertThrows(BusinessException.class, () ->
                    RepairFlowRules.nextStatus(row,"urge","owner",new RepairActionRequest(),false));
            } else {
                assertEquals(status,RepairFlowRules.nextStatus(row,"urge","owner",new RepairActionRequest(),false));
            }
        }
    }
}
