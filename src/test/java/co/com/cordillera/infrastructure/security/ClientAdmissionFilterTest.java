package co.com.cordillera.infrastructure.security;

import co.com.cordillera.domain.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static co.com.cordillera.support.TestData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ClientAdmissionFilterTest {
    private final AtomicLong millis = new AtomicLong(NOW.toEpochMilli());
    private final Clock clock = mock(Clock.class);
    private final ClientAdmissionFilter filter;

    ClientAdmissionFilterTest() {
        when(clock.millis()).thenAnswer(call -> millis.get());
        filter = new ClientAdmissionFilter(new SignedPageCursors("unit-test-signing-value-".repeat(2), json()), clock);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"CC 1234", "CC abcdef", "NIT 900123456", "CC 1037654321\n"})
    void rejectsMissingOrInvalidIdentity(String document) {
        expectError(filter.filter(exchange(document), chain()), "VALIDACION");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"1-1-1-1-1", "not-a-uuid", "00000000-0000-0000-0000-00000000000Z"})
    void requiresCanonicalUuidOnPost(String key) {
        MockServerHttpRequest.BodyBuilder request = MockServerHttpRequest.post("/v1/transferencias")
                .header("X-Cliente-Documento", LAURA);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        expectError(filter.filter(MockServerWebExchange.from(request.build()), chain()), "VALIDACION");
    }

    @Test
    void validPostContinuesWithNonCacheableSecurityHeaders() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/v1/transferencias")
                .header("X-Cliente-Documento", LAURA).header("Idempotency-Key", UUID.randomUUID().toString()).build());
        StepVerifier.create(filter.filter(exchange, chain())).verifyComplete();
        assertThat(exchange.getResponse().getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(exchange.getResponse().getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    void pathsOutsideBankApiDoNotRequireGatewayIdentity() {
        StepVerifier.create(filter.filter(MockServerWebExchange.from(MockServerHttpRequest.get("/unknown").build()),
                chain())).verifyComplete();
    }

    @Test
    void quotaRejectsRequest121ThenResetsAndDoesNotAffectOtherClients() {
        for (int i = 0; i < 120; i++) {
            StepVerifier.create(filter.filter(exchange(LAURA), chain())).verifyComplete();
        }
        expectError(filter.filter(exchange(LAURA), chain()), "DEMASIADAS_SOLICITUDES");
        StepVerifier.create(filter.filter(exchange(COMPANY), chain())).verifyComplete();
        millis.addAndGet(60_000);
        StepVerifier.create(filter.filter(exchange(LAURA), chain())).verifyComplete();
    }

    @Test
    void fourRequestsMayRemainActiveButFifthIsRejectedEvenAcrossMinuteBoundary() {
        List<Disposable> active = new ArrayList<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        Sinks.Empty<Void> completion = Sinks.empty();
        try {
            for (int i = 0; i < 4; i++) {
                active.add(filter.filter(exchange(LAURA), e -> completion.asMono()).subscribe(null, error::set));
            }
            assertThat(error.get()).isNull();
            millis.addAndGet(60_000);
            expectError(filter.filter(exchange(LAURA), chain()), "DEMASIADAS_SOLICITUDES");
            assertThat(completion.tryEmitEmpty()).isEqualTo(Sinks.EmitResult.OK);
            StepVerifier.create(filter.filter(exchange(LAURA), chain())).verifyComplete();
        } finally {
            active.forEach(Disposable::dispose);
        }
    }

    @Test
    void cancellationReleasesClientAndGlobalCapacity() {
        List<Disposable> active = new ArrayList<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        for (int i = 0; i < 4; i++) {
            active.add(filter.filter(exchange(LAURA), e -> Mono.never()).subscribe(null, error::set));
        }
        assertThat(error.get()).isNull();
        active.forEach(Disposable::dispose);
        StepVerifier.create(filter.filter(exchange(LAURA), chain())).verifyComplete();
    }

    @Test
    void downstreamErrorReleasesClientCapacity() {
        StepVerifier.create(filter.filter(exchange(LAURA), e -> Mono.error(new IllegalStateException("downstream"))))
                .expectErrorMessage("downstream").verify();
        List<Disposable> active = new ArrayList<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        try {
            for (int i = 0; i < 4; i++) {
                active.add(filter.filter(exchange(LAURA), e -> Mono.never()).subscribe(null, error::set));
            }
            assertThat(error.get()).isNull();
        } finally {
            active.forEach(Disposable::dispose);
        }
    }

    @Test
    void globalRequest129IsRejectedAndItsClientPermitIsNotLeaked() {
        List<Disposable> active = new ArrayList<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        try {
            for (int i = 0; i < 128; i++) {
                active.add(filter.filter(exchange("CC " + (10000000 + i)), e -> Mono.never())
                        .subscribe(null, error::set));
            }
            assertThat(error.get()).isNull();
            expectError(filter.filter(exchange("CC 20000000"), chain()), "DEMASIADAS_SOLICITUDES");
        } finally {
            active.forEach(Disposable::dispose);
        }
        StepVerifier.create(filter.filter(exchange("CC 20000000"), chain())).verifyComplete();
    }

    @Test
    void customerMapIsBoundedAndExpiredInactiveEntriesAreReclaimed() {
        for (int i = 0; i < 10_000; i++) {
            StepVerifier.create(filter.filter(exchange("CC " + (10000000 + i)), chain())).verifyComplete();
        }
        expectError(filter.filter(exchange("CC 20000000"), chain()), "DEMASIADAS_SOLICITUDES");
        millis.addAndGet(120_000);
        StepVerifier.create(filter.filter(exchange("CC 20000000"), chain())).verifyComplete();
    }

    private static MockServerWebExchange exchange(String document) {
        MockServerHttpRequest.BaseBuilder<?> builder = MockServerHttpRequest.get("/v1/cuentas/10020003344/movimientos");
        if (document != null) {
            builder.header("X-Cliente-Documento", document);
        }
        return MockServerWebExchange.from(builder.build());
    }

    private static WebFilterChain chain() {
        return exchange -> Mono.empty();
    }

    private static void expectError(Mono<?> work, String code) {
        StepVerifier.create(work).expectErrorSatisfies(error -> assertThat(error)
                .isInstanceOfSatisfying(BusinessException.class, business -> assertThat(business.code()).isEqualTo(code)))
                .verify();
    }
}
