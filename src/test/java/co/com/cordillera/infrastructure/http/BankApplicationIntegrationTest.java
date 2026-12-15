package co.com.cordillera.infrastructure.http;

import co.com.cordillera.application.port.ClearingNetwork;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import static co.com.cordillera.support.TestData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.r2dbc.url=r2dbc:h2:mem:///bank_application_test;DB_CLOSE_DELAY=-1",
        "spring.r2dbc.password=",
        "bank.cursor-secret=application-integration-test-value-not-a-production-key",
        "rci.worker-delay-ms=60000"
})
@AutoConfigureWebTestClient
@Import(BankApplicationIntegrationTest.FixedClockConfiguration.class)
class BankApplicationIntegrationTest {
    @Autowired WebTestClient client;
    @Autowired AdjustableClock clock;
    @MockitoBean(name = "clearingHttpClient") WebClient clearingHttpClient;
    @MockitoBean ClearingNetwork network;

    @BeforeEach
    void setUp() {
        when(network.reconcile(any())).thenReturn(Mono.just(ClearingNetwork.Result.RECIBIDA));
    }

    @Test
    void realWebFluxApplicationRegistersReadsAndReplaysWithoutDuplicateDebit() {
        client.get().uri("/v1/cuentas/10020003344/movimientos").exchange().expectStatus().isBadRequest();
        String key = UUID.randomUUID().toString();
        String body = """
                {"cuenta_origen":"10020003344","banco_destino":"0051","cuenta_destino":"4410098877",
                 "documento_destino":"CC 52998123","valor":250000,"descripcion":"Arriendo noviembre"}
                """;
        var response = client.post().uri("/v1/transferencias").header("X-Cliente-Documento", LAURA)
                .header("Idempotency-Key", key).header("Content-Type", "application/json").bodyValue(body)
                .exchange().expectStatus().isAccepted().expectBody()
                .jsonPath("$.gmf").isEqualTo(1000).jsonPath("$.cuenta_origen").isEqualTo("****3344")
                .returnResult().getResponseBody();
        assertThat(response).isNotNull();
        String id;
        try {
            id = json().readTree(response).get("id").asText();
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        }
        clock.advanceOneSecond();
        client.get().uri("/v1/transferencias/" + id).header("X-Cliente-Documento", LAURA)
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.id").isEqualTo(id);
        client.get().uri("/v1/transferencias/" + id).header("X-Cliente-Documento", COMPANY)
                .exchange().expectStatus().isNotFound().expectBody().jsonPath("$.codigo").isEqualTo("NO_ENCONTRADA");
        client.post().uri("/v1/transferencias").header("X-Cliente-Documento", LAURA)
                .header("Idempotency-Key", key).header("Content-Type", "application/json").bodyValue(body)
                .exchange().expectStatus().isAccepted().expectBody().jsonPath("$.id").isEqualTo(id);
        client.get().uri("/v1/cuentas/10020003344/movimientos").header("X-Cliente-Documento", LAURA)
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.movimientos.length()").isEqualTo(4)
                .jsonPath("$.movimientos[0].valor").isEqualTo(-1000)
                .jsonPath("$.movimientos[1].valor").isEqualTo(-250000);
        client.get().uri("/v1/cuentas/10020005871/movimientos").header("X-Cliente-Documento", COMPANY)
                .exchange().expectStatus().isForbidden().expectBody().jsonPath("$.codigo").isEqualTo("CUENTA_AJENA");
    }

    @TestConfiguration
    static class FixedClockConfiguration {
        @Bean
        @Primary
        AdjustableClock fixedClock() {
            return new AdjustableClock(NOW);
        }
    }

    static final class AdjustableClock extends Clock {
        private volatile Instant current;

        AdjustableClock(Instant current) {
            this.current = current;
        }

        void advanceOneSecond() {
            current = current.plusSeconds(1);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(current, zone);
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
