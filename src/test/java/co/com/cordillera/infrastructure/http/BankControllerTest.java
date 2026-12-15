package co.com.cordillera.infrastructure.http;

import co.com.cordillera.application.MovementService;
import co.com.cordillera.application.TransferService;
import co.com.cordillera.domain.BusinessException;
import co.com.cordillera.domain.Movement;
import co.com.cordillera.domain.Transfer;
import co.com.cordillera.infrastructure.security.ClientAdmissionFilter;
import co.com.cordillera.infrastructure.security.SignedPageCursors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerCodecConfigurer;
import org.springframework.http.codec.json.Jackson2JsonDecoder;
import org.springframework.http.codec.json.Jackson2JsonEncoder;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.config.EnableWebFlux;
import org.springframework.web.reactive.config.WebFluxConfigurer;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static co.com.cordillera.support.TestData.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BankControllerTest {
    private final TransferService transfers = mock(TransferService.class);
    private final MovementService movements = mock(MovementService.class);
    private AnnotationConfigApplicationContext context;
    private WebTestClient client;
    private static final String BODY = """
            {"cuenta_origen":"10020003344","banco_destino":"0051","cuenta_destino":"4410098877",
             "documento_destino":"CC 52998123","valor":250000,"descripcion":"Arriendo noviembre"}
            """;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        context.register(HttpConfiguration.class);
        context.registerBean(BankController.class, () -> new BankController(transfers, movements));
        context.registerBean(ApiErrors.class, () -> new ApiErrors(json()));
        context.registerBean(ClientAdmissionFilter.class,
                () -> new ClientAdmissionFilter(new SignedPageCursors("unit-test-signing-value-".repeat(2), json()), CLOCK));
        context.refresh();
        client = WebTestClient.bindToApplicationContext(context).build();
    }

    @AfterEach
    void close() {
        context.close();
    }

    @Test
    void postReturns202WithMaskedAccountsAndNoDocument() {
        Transfer transfer = transfer(ACCOUNTS.get(0), 250_000);
        when(transfers.register(eq(LAURA), eq(transfer.idempotencyKey()), any())).thenReturn(Mono.just(transfer));
        post(BODY, transfer.idempotencyKey().toString()).expectStatus().isAccepted()
                .expectHeader().valueEquals("Cache-Control", "no-store")
                .expectBody().jsonPath("$.id").isEqualTo(transfer.id().toString())
                .jsonPath("$.estado").isEqualTo("EN_PROCESO")
                .jsonPath("$.valor").isEqualTo(250000).jsonPath("$.gmf").isEqualTo(1000)
                .jsonPath("$.cuenta_origen").isEqualTo("****3344")
                .jsonPath("$.cuenta_destino").isEqualTo("****8877")
                .jsonPath("$.creada_en").exists()
                .jsonPath("$.motivo_rechazo").doesNotExist()
                .jsonPath("$.documento_destino").doesNotExist();
        verify(transfers).register(LAURA, transfer.idempotencyKey(), order("10020003344", 250_000));
    }

    @ParameterizedTest
    @EnumSource(Transfer.State.class)
    void getReturnsAllStatesAndRejectionReasonOnlyWhenApplicable(Transfer.State state) {
        Transfer transfer = transfer(ACCOUNTS.get(0), 250_000, state, 0);
        when(transfers.get(LAURA, transfer.id())).thenReturn(Mono.just(transfer));
        var response = client.get().uri("/v1/transferencias/" + transfer.id())
                .header("X-Cliente-Documento", LAURA).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.estado").isEqualTo(state.name())
                .jsonPath("$.cuenta_origen").isEqualTo("****3344");
        if (state == Transfer.State.RECHAZADA) {
            response.jsonPath("$.motivo_rechazo").isEqualTo("RECHAZADA_POR_RCI");
        } else {
            response.jsonPath("$.motivo_rechazo").doesNotExist();
        }
    }

    @Test
    void movementsExposeOnlyContractFieldsAndForwardFilters() {
        Movement movement = new Movement(2, NOW, "GMF", -1000, REFERENCE);
        when(movements.list(LAURA, "10020003344", LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 3), 2, null))
                .thenReturn(Mono.just(new MovementService.Page(List.of(movement), "next")));
        client.get().uri("/v1/cuentas/10020003344/movimientos?desde=2026-11-01&hasta=2026-11-03&tamano=2")
                .header("X-Cliente-Documento", LAURA).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.movimientos.length()").isEqualTo(1)
                .jsonPath("$.movimientos[0].id").isEqualTo(2)
                .jsonPath("$.movimientos[0].fecha_hora").exists()
                .jsonPath("$.movimientos[0].tipo").isEqualTo("GMF")
                .jsonPath("$.movimientos[0].valor").isEqualTo(-1000)
                .jsonPath("$.movimientos[0].referencia").isEqualTo(REFERENCE)
                .jsonPath("$.siguiente_cursor").isEqualTo("next")
                .jsonPath("$.documento").doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"valor\":250000}", "{}",
            "{\"cuenta_origen\":\"10020003344\",\"banco_destino\":\"0051\",\"cuenta_destino\":\"4410098877\",\"documento_destino\":\"CC 52998123\",\"valor\":0,\"descripcion\":\"x\"}",
            "{\"cuenta_origen\":\"10020003344\",\"banco_destino\":\"0051\",\"cuenta_destino\":\"4410098877\",\"documento_destino\":\"CC 52998123\",\"valor\":1.5,\"descripcion\":\"x\"}",
            "{\"cuenta_origen\":\"10020003344\",\"banco_destino\":\"0051\",\"cuenta_destino\":\"4410098877\",\"documento_destino\":\"CC 52998123\",\"valor\":\"250000\",\"descripcion\":\"x\"}",
            "{not-json"
    })
    void invalidJsonOrRequiredFieldsDoNotReachUseCase(String body) {
        post(body, UUID.randomUUID().toString()).expectStatus().isBadRequest()
                .expectBody().jsonPath("$.codigo").isEqualTo("VALIDACION")
                .jsonPath("$.mensaje").isEqualTo("Solicitud no valida.");
        verifyNoInteractions(transfers);
    }

    @Test
    void unknownJsonPropertiesAreRejected() {
        post(BODY.stripTrailing().replaceFirst("\\}$", ",\"extra\":\"value\"}"), UUID.randomUUID().toString())
                .expectStatus().isBadRequest().expectBody().jsonPath("$.codigo").isEqualTo("VALIDACION");
        verifyNoInteractions(transfers);
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-uuid", "1-1-1-1-1"})
    void invalidIdempotencyHeaderIsRejectedBeforeUseCase(String key) {
        post(BODY, key).expectStatus().isBadRequest().expectBody().jsonPath("$.codigo").isEqualTo("VALIDACION");
        verifyNoInteractions(transfers);
    }

    @Test
    void missingIdentityAndMissingIdempotencyAreRejected() {
        client.post().uri("/v1/transferencias").contentType(MediaType.APPLICATION_JSON).bodyValue(BODY)
                .exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.codigo").isEqualTo("VALIDACION");
        client.post().uri("/v1/transferencias").header("X-Cliente-Documento", LAURA)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(BODY).exchange()
                .expectStatus().isBadRequest().expectBody().jsonPath("$.codigo").isEqualTo("VALIDACION");
        verifyNoInteractions(transfers);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/v1/transferencias/not-a-uuid",
            "/v1/cuentas/10020003344/movimientos?desde=not-a-date",
            "/v1/cuentas/10020003344/movimientos?tamano=not-a-number"
    })
    void malformedPathAndQueryValuesHaveSanitizedValidationError(String uri) {
        client.get().uri(uri).header("X-Cliente-Documento", LAURA).exchange().expectStatus().isBadRequest()
                .expectBody().jsonPath("$.codigo").isEqualTo("VALIDACION");
        verifyNoInteractions(transfers, movements);
    }

    @ParameterizedTest
    @CsvSource({"VALIDACION,400", "CUENTA_AJENA,403", "NO_ENCONTRADA,404", "IDEMPOTENCIA_CONFLICTO,409",
            "CUENTA_NO_ACTIVA,422", "FONDOS_INSUFICIENTES,422", "LIMITE_DIARIO,422", "DEMASIADAS_SOLICITUDES,429"})
    void businessFailuresUseContractStatusAndTwoFieldBody(String code, int status) {
        when(transfers.register(eq(LAURA), any(), any())).thenReturn(Mono.error(new BusinessException(code, "Rechazo")));
        var response = post(BODY, UUID.randomUUID().toString()).expectStatus().isEqualTo(status)
                .expectBody().jsonPath("$.codigo").isEqualTo(code).jsonPath("$.mensaje").isEqualTo("Rechazo");
        response.jsonPath("$.length()").isEqualTo(2);
    }

    @Test
    void databaseFailureReturnsRetryable503WithoutSensitiveDriverMessage() {
        when(transfers.register(eq(LAURA), any(), any()))
                .thenReturn(Mono.error(new DataAccessResourceFailureException("CC 1037654321 cuenta 10020003344")));
        post(BODY, UUID.randomUUID().toString()).expectStatus().isEqualTo(503).expectHeader().valueEquals("Retry-After", "5")
                .expectBody().jsonPath("$.codigo").isEqualTo("NO_DISPONIBLE")
                .jsonPath("$.mensaje").value(value -> org.assertj.core.api.Assertions.assertThat(value.toString())
                        .doesNotContain("1037654321", "10020003344", "DataAccess"));
    }

    @Test
    void unexpectedFailureIs500NotSuccessAndDoesNotExposeInternals() {
        when(transfers.register(eq(LAURA), any(), any()))
                .thenReturn(Mono.error(new IllegalStateException("CC 1037654321 internal detail")));
        post(BODY, UUID.randomUUID().toString()).expectStatus().is5xxServerError()
                .expectBody().jsonPath("$.codigo").isEqualTo("ERROR_INTERNO")
                .jsonPath("$.mensaje").value(value -> org.assertj.core.api.Assertions.assertThat(value.toString())
                        .contains("Referencia:").doesNotContain("1037654321", "internal detail"));
    }

    private WebTestClient.ResponseSpec post(String body, String key) {
        return client.post().uri("/v1/transferencias").header("X-Cliente-Documento", LAURA)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    @Configuration
    @EnableWebFlux
    static class HttpConfiguration implements WebFluxConfigurer {
        @Override
        public void configureHttpMessageCodecs(ServerCodecConfigurer codecs) {
            codecs.defaultCodecs().jackson2JsonEncoder(new Jackson2JsonEncoder(json()));
            codecs.defaultCodecs().jackson2JsonDecoder(new Jackson2JsonDecoder(json()));
        }
    }
}
