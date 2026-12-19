package org.jetlinks.pro.property.finance.service;

import static org.mockito.Mockito.*;

import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.jetlinks.pro.assets.AssetsHolder;
import org.jetlinks.pro.assets.crud.CrudAssetPermission;
import org.jetlinks.pro.property.base.archive.PropertyHouseContext;
import org.jetlinks.pro.property.base.organization.PropertyProjectInfo;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class HouseLookupPermissionTest {
    @Test
    void parkingAndSharedChargeUseProjectAndArchiveScopeForHouseReads() {
        var scope = mock(FinanceScope.class);
        var houses = mock(HouseArchiveSource.class);
        var holder = mock(AssetsHolder.class);
        when(holder.assertPermission(anyString(), anyCollection(), any()))
                .thenReturn(Mono.error(new AccessDenyException()));
        when(scope.project("project", CrudAssetPermission.read))
                .thenReturn(Mono.just(new PropertyProjectInfo("project", "project", "org")));
        when(scope.project("other", CrudAssetPermission.read))
                .thenReturn(Mono.error(new AccessDenyException()));
        var room = mock(PropertyHouseContext.class);
        when(houses.context("project", "room", false)).thenReturn(Mono.just(room));
        when(houses.context("other", "room", false)).thenReturn(Mono.just(room));
        when(houses.context("project", "foreign", false)).thenReturn(Mono.error(new AccessDenyException()));
        var parking = new ParkingChargeService(scope, null, houses, null, null, null, null, null, null, null, null);
        var shared = new SharedChargeService(scope, null, houses, null, null, null, null, null, null, null);
        for (var query : java.util.List.<java.util.function.BiFunction<String, String, Mono<PropertyHouseContext>>>of(
                parking::house, shared::house)) {
            StepVerifier.create(query.apply("project", "room").contextWrite(c -> c.put(AssetsHolder.class, holder)))
                    .expectNext(room).verifyComplete();
            StepVerifier.create(query.apply("other", "room").contextWrite(c -> c.put(AssetsHolder.class, holder)))
                    .expectError(AccessDenyException.class).verify();
            StepVerifier.create(query.apply("project", "foreign").contextWrite(c -> c.put(AssetsHolder.class, holder)))
                    .expectError(AccessDenyException.class).verify();
        }
    }
}
