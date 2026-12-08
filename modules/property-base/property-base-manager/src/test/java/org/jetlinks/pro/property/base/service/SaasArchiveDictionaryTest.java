package org.jetlinks.pro.property.base.service;

import org.hswebframework.web.authorization.Authentication;
import org.hswebframework.web.authorization.exception.AccessDenyException;
import org.hswebframework.web.authorization.simple.SimpleAuthentication;
import org.hswebframework.web.exception.BusinessException;
import org.jetlinks.core.command.CommandSupport;
import org.jetlinks.pro.dictionary.cmd.GetItemsCommand;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class SaasArchiveDictionaryTest {
    private final CommandSupport support = mock(CommandSupport.class);
    private final SaasArchiveDictionary dictionaries = new SaasArchiveDictionary(null) {
        @Override
        Mono<CommandSupport> platformSupport() {
            return Mono.just(support);
        }
    };
    private final Context caller = Context.of(Authentication.class, new SimpleAuthentication());

    @Test
    void readsPrefixedDictionaryAndRejectsDisabledOptionsOnNewRecords() {
        when(support.execute(ArgumentMatchers.<GetItemsCommand<Flux<Object>>>any())).thenAnswer(call -> {
            GetItemsCommand<?> command = call.getArgument(0);
            assertEquals("GetItems", command.getCommandId());
            assertEquals("property-house-state", command.getId());
            return Flux.just(
                    Map.of("value", "occupied", "text", "Moved in", "status", 1, "ordinal", 2),
                    Map.of("value", "vacant", "text", "Vacant", "status", 1, "ordinal", 1),
                    Map.of("value", "retired", "text", "Retired", "status", 0, "ordinal", 3));
        });

        StepVerifier.create(dictionaries.items("house-state").contextWrite(caller))
                .expectNext(List.of(
                        new SaasArchiveDictionary.Option("house-state", "vacant", "Vacant", true),
                        new SaasArchiveDictionary.Option("house-state", "occupied", "Moved in", true),
                        new SaasArchiveDictionary.Option("house-state", "retired", "Retired", false)))
                .verifyComplete();
        StepVerifier.create(dictionaries.validateSelection("house-state", "occupied", null).contextWrite(caller))
                .verifyComplete();
        StepVerifier.create(dictionaries.validateSelection("house-state", "retired", null).contextWrite(caller))
                .expectErrorSatisfies(error -> assertEquals("error.property_archive_dictionary_value_unavailable",
                        ((BusinessException) error).getI18nCode()))
                .verify();
    }

    @Test
    void deniesUnauthenticatedReadAndAllowsAnUnchangedHistoricalValue() {
        StepVerifier.create(dictionaries.items("house-state"))
                .expectError(AccessDenyException.class)
                .verify();
        StepVerifier.create(dictionaries.validateSelection("house-state", "retired", "retired"))
                .verifyComplete();
        verifyNoInteractions(support);
    }
}
