package org.jetlinks.pro.property.facility.service;

import org.hswebframework.web.crud.service.GenericReactiveCrudService;
import org.jetlinks.pro.property.facility.entity.NotificationEntity;
import org.springframework.stereotype.Service;

/** Notification响应式持久化；独立入口的权限和事务由领域服务拥有。 */
@Service
public class NotificationStore
  extends GenericReactiveCrudService<NotificationEntity, String> {
  @org.springframework.transaction.annotation.Transactional
  public reactor.core.publisher.Mono<NotificationEntity> insertMessage(NotificationEntity row, FacilityMail mail) {
    return insert(row).then(reactor.core.publisher.Mono.defer(() ->
      "generated".equals(row.getState()) ? mail.deliver(row) : reactor.core.publisher.Mono.empty())).thenReturn(row);
  }
}
