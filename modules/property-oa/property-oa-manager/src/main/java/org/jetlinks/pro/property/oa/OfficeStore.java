package org.jetlinks.pro.property.oa;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.hswebframework.ezorm.rdb.mapping.ReactiveRepository;
import org.jetlinks.pro.property.oa.entity.OfficeEntry;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static org.jetlinks.pro.property.oa.Office.*;

@Component
@RequiredArgsConstructor
class OfficeStore {
    private final ReactiveRepository<OfficeEntry,String> entries;
    private final ObjectMapper mapper;
    record Scope(String tenant, String company) {
        Scope directory() { return new Scope(tenant, "_directory"); }
    }

    private <T> T read(OfficeEntry row, Class<T> type) {
        try { return mapper.readValue(row.getPayload(), type); }
        catch (JsonProcessingException ex) { throw new IllegalStateException(ex); }
    }

    <T> Flux<T> list(Scope scope, String kind, Class<T> type) {
        return entries.createQuery().where("tenantId", scope.tenant()).and("companyId", scope.company())
            .and("kind", kind).fetch().map(row -> read(row, type));
    }
    Flux<Duty> duties(Scope scope, String from, String to) {
        return entries.createQuery().where("tenantId", scope.tenant()).and("companyId", scope.company())
            .and("kind", "duty").gte("workDay", from).lte("workDay", to)
            .fetch().map(row -> read(row, Duty.class));
    }
    private Mono<OfficeEntry> row(Scope scope, String kind, String key) {
        return entries.createQuery().where("tenantId", scope.tenant()).and("companyId", scope.company())
            .and("kind", kind).and("businessKey", key).fetchOne();
    }
    <T> Mono<T> get(Scope scope, String kind, String key, Class<T> type) {
        return row(scope, kind, textKey(key)).map(r -> read(r, type));
    }
    static String textKey(String key) {
        require(present(key) && key.length() <= 256, "required");
        return key;
    }
    // 写事务先更新公司行，串行校验同公司跨小区的排班冲突、审批节点与请假重叠。
    Mono<Void> lock(Scope scope) {
        return row(scope.directory(), "company", scope.company()).switchIfEmpty(Mono.error(error("missing")))
            .flatMap(r -> entries.createUpdate().set("revision", r.getRevision() + 1)
                .where("id", r.getId()).and("revision", r.getRevision()).execute())
            .doOnNext(n -> require(n == 1, "stale")).then();
    }
    <T> Mono<T> put(Scope scope, String kind, String key, T value) {
        return row(scope, kind, textKey(key)).defaultIfEmpty(new OfficeEntry()).flatMap(r -> {
            try { r.setPayload(mapper.writeValueAsString(value)); }
            catch (JsonProcessingException ex) { return Mono.error(ex); }
            if (value instanceof Staff employee && present(employee.userId())) r.setAccountKey(employee.userId());
            if (r.getId() != null) {
                var update = entries.createUpdate().set("payload", r.getPayload()).set("revision", r.getRevision() + 1);
                if (r.getAccountKey() != null) update.set("accountKey", r.getAccountKey());
                return update.where("id", r.getId()).and("revision", r.getRevision()).execute()
                    .doOnNext(n -> require(n == 1, "stale")).thenReturn(value);
            }
            r.setId(id());
            r.setTenantId(scope.tenant());
            r.setCompanyId(scope.company());
            r.setKind(kind);
            r.setBusinessKey(key);
            r.setRevision(1L);
            if (value instanceof Duty duty) r.setWorkDay(duty.day());
            return entries.insert(r).thenReturn(value);
        });
    }
}
