package org.jetlinks.pro.property.facility.service;

import java.util.ArrayList;
import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.core.param.Term;
import org.hswebframework.web.api.crud.entity.QueryParamEntity;
import org.jetlinks.pro.property.base.message.InboxVisibility;
import org.jetlinks.pro.property.base.message.PropertyInbox;
import org.jetlinks.pro.property.facility.asset.FacilityAssetType;
import org.jetlinks.pro.property.facility.entity.NotificationEntity;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
@RequiredArgsConstructor
public class FacilityMail implements InboxVisibility {
  private final FacilityScope scope;
  private final PropertyInbox inbox;

  public String module() { return "facility"; }

  private Mono<QueryParamEntity> branch(QueryParamEntity query, String kind, FacilityAssetType type) {
    return scope.query(query.clone().toNestQuery().and("businessType",kind).notNull("assetId").getParam(),type,"assetId");
  }

  public Mono<QueryParamEntity> restrict(QueryParamEntity query) {
    return Mono.zip(branch(query,"task",FacilityAssetType.facilityTask),
      branch(query,"fault",FacilityAssetType.facilityFault),
      branch(query,"alert",FacilityAssetType.facilityDevice),
      branch(query,"target",FacilityAssetType.facilityTarget)).map(parts -> {
        var combined = query.clone();
        combined.setTerms(new ArrayList<>());
        parts.forEach(part -> {
          var term = new Term();
          term.setType(Term.Type.or);
          term.setTerms(((QueryParamEntity)part).getTerms());
          combined.getTerms().add(term);
        });
        return combined;
      });
  }

  static String category(String type) {
    return switch (type == null ? "" : type) {
      case "warning", "overdue", "alert" -> "alert";
      case "new", "task:transfer", "task:review", "task:reject", "fault:assigned",
           "fault:acceptance", "fault:rejected" -> "todo";
      default -> "notice";
    };
  }

  public Mono<Void> deliver(NotificationEntity row) {
    String kind = row.getTaskId() != null ? "task" : row.getFaultId() != null ? "fault"
      : row.getTargetId() != null ? "target" : "alert";
    String id = switch (kind) {
      case "task" -> row.getTaskId();
      case "fault" -> row.getFaultId();
      default -> row.getAlertId();
    };
    String asset = switch (kind) {
      case "target" -> row.getTargetId();
      case "alert" -> row.getDeviceId();
      default -> id;
    };
    var letter = new PropertyInbox.Letter(new PropertyInbox.Scope(row.getTenantId(),row.getApplicationId(),row.getProjectId()),
      "employee",module(),category(row.getMessageType() == null ? "alert" : row.getMessageType()),row.getId(),
      row.getTitle() == null ? "设备预警" : row.getTitle(),
      row.getMessage() == null || row.getMessage().isBlank() ? row.getTitle() : row.getMessage(),
      kind,id,null,asset,row.getCreateTime());
    return inbox.send(letter,row.getUserId()).then();
  }
}
