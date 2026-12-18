package org.jetlinks.pro.property.base.message;

import org.hswebframework.web.crud.service.GenericReactiveCrudService;
import org.jetlinks.pro.property.base.entity.PropertyInboxMessage;
import org.springframework.stereotype.Service;

@Service
class PropertyInboxStore extends GenericReactiveCrudService<PropertyInboxMessage, String> {}
