package co.com.cordillera.infrastructure.rci;

import co.com.cordillera.application.port.ClearingNetwork;
import co.com.cordillera.domain.Transfer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.reactive.MockClientHttpRequest;
import org.springframework.web.reactive.function.BodyInserter;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import static co.com.cordillera.support.TestData.*;
import static org.assertj.core.api.Assertions.assertThat;

class RciWebClientTest {
    private final Transfer transfer = transfer(ACCOUNTS.get(0), 250_000);
    private final List<ClientRequest> requests = new ArrayList<>();

    @ParameterizedTest
    @EnumSource(ClearingNetwork.Result.class)
    void knownReferenceIsQueriedWithoutSendingAgain(ClearingNetwork.Result state) {
        RciWebClient client = client(request -> Mono.just(reply(200, response(REFERENCE, state.name()))));
        StepVerifier.create(client.reconcile(transfer)).expectNext(state).verifyComplete();
        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).method()).isEqualTo(HttpMethod.GET);
        assertThat(requests.get(0).url().getPath()).isEqualTo("/v2/ordenes/" + REFERENCE);
    }

    @ParameterizedTest
    @EnumSource(value = ClearingNetwork.Result.class, names = {"ACEPTADA", "RECHAZADA"})
    void missingReferenceIsSubmittedWithExactContract(ClearingNetwork.Result state) {
        RciWebClient client = client(request -> {
            if (request.method() == HttpMethod.GET) {
                return Mono.just(reply(404, ""));
            }
            assertThat(request.url().getPath()).isEqualTo("/v2/ordenes");
            assertThat(request.headers().getFirst("X-Api-Key")).isEqualTo("test-api-key");
            assertThat(request.headers()).doesNotContainKey("Idempotency-Key");
            MockClientHttpRequest wire = new MockClientHttpRequest(request.method(), request.url());
            return request.body().insert(wire, bodyContext()).then(Mono.defer(wire::getBodyAsString))
                    .doOnNext(body -> {
                        try {
                            assertThat(json().readTree(body)).isEqualTo(json().readTree("""
                                    {"referencia":"CRD0000000000001","banco_origen":"0047",
                                     "cuenta_origen":"10020003344","banco_destino":"0051",
                                     "cuenta_destino":"4410098877","documento_destino":"CC 52998123","valor":250000}
                                    """));
                        } catch (IOException error) {
                            throw new AssertionError(error);
                        }
                    }).thenReturn(reply(200, response(REFERENCE, state.name())));
        });
        StepVerifier.create(client.reconcile(transfer)).expectNext(state).verifyComplete();
        assertThat(requests).extracting(ClientRequest::method).containsExactly(HttpMethod.GET, HttpMethod.POST);
    }

    @Test
    void duplicateReferenceRequiresReconciliationInsteadOfAssumingSuccess() {
        RciWebClient client = client(request -> Mono.just(request.method() == HttpMethod.GET
                ? reply(404, "") : reply(409, "{\"codigo\":\"REFERENCIA_DUPLICADA\"}")));
        StepVerifier.create(client.reconcile(transfer)).expectNext(ClearingNetwork.Result.RECIBIDA).verifyComplete();
        assertThat(requests).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 429, 500, 503})
    void failedLookupDoesNotSubmitPotentiallyAlreadyReceivedOrder(int status) {
        RciWebClient client = client(request -> Mono.just(reply(status, "{\"codigo\":\"NO_DISPONIBLE\"}")));
        unavailable(client.reconcile(transfer), "HTTP_" + status);
        assertThat(requests).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 500, 503})
    void failedSubmissionRemainsUnavailable(int status) {
        RciWebClient client = client(request -> Mono.just(request.method() == HttpMethod.GET
                ? reply(404, "") : reply(status, "{\"codigo\":\"NO_DISPONIBLE\"}")));
        unavailable(client.reconcile(transfer), "HTTP_" + status);
    }

    static Stream<Arguments> invalidReplies() {
        return Stream.of(
                Arguments.of("{\"referencia\":\"OTRA\",\"estado\":\"ACEPTADA\"}", "CONTRATO_INVALIDO"),
                Arguments.of("{\"referencia\":\"CRD0000000000001\"}", "CONTRATO_INVALIDO"),
                Arguments.of("{\"referencia\":\"CRD0000000000001\",\"estado\":\"DESCONOCIDA\"}", "CONTRATO_INVALIDO"),
                Arguments.of("{not-json", "CONTRATO_INVALIDO"),
                Arguments.of("", "RESPUESTA_VACIA"));
    }

    @ParameterizedTest
    @MethodSource("invalidReplies")
    void invalidLookupResponseIsNotSuccess(String body, String reason) {
        RciWebClient client = client(request -> Mono.just(reply(200, body)));
        unavailable(client.reconcile(transfer), reason);
        assertThat(requests).hasSize(1);
    }

    @ParameterizedTest
    @MethodSource("invalidReplies")
    void invalidPostResponseIsNotSuccess(String body, String reason) {
        RciWebClient client = client(request -> Mono.just(request.method() == HttpMethod.GET
                ? reply(404, "") : reply(200, body)));
        unavailable(client.reconcile(transfer), reason);
    }

    @Test
    void receivedStateIsNotAllowedInPostContract() {
        RciWebClient client = client(request -> Mono.just(request.method() == HttpMethod.GET
                ? reply(404, "") : reply(200, response(REFERENCE, "RECIBIDA"))));
        unavailable(client.reconcile(transfer), "CONTRATO_INVALIDO");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void timeoutsAreExplicitForLookupAndSubmission(boolean post) {
        RciWebClient client = client(request -> post && request.method() == HttpMethod.GET
                ? Mono.just(reply(404, "")) : Mono.never());
        StepVerifier.withVirtualTime(() -> client.reconcile(transfer)).thenAwait(Duration.ofSeconds(12))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(ClearingNetwork.Unavailable.class)
                        .hasMessage("TIMEOUT")).verify();
        assertThat(requests).hasSize(post ? 2 : 1);
    }

    @Test
    void transportFailureIsSanitizedAndDoesNotTriggerPost() {
        RciWebClient client = client(request -> Mono.error(new WebClientRequestException(
                new IOException("CC 1037654321"), HttpMethod.GET, URI.create("https://rci.invalid"), HttpHeaders.EMPTY)));
        unavailable(client.reconcile(transfer), "TRANSPORTE");
        assertThat(requests).hasSize(1);
    }

    private RciWebClient client(Function<ClientRequest, Mono<ClientResponse>> exchange) {
        return new RciWebClient(WebClient.builder().baseUrl("https://rci.invalid")
                .defaultHeader("X-Api-Key", "test-api-key").exchangeFunction(request -> {
                    requests.add(request);
                    return exchange.apply(request);
                }).build());
    }

    private static ClientResponse reply(int status, String body) {
        ClientResponse.Builder response = ClientResponse.create(HttpStatusCode.valueOf(status))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        return (body.isEmpty() ? response.body(Flux.empty()) : response.body(body)).build();
    }

    private static String response(String reference, String state) {
        return "{\"referencia\":\"" + reference + "\",\"estado\":\"" + state + "\",\"motivo\":null}";
    }

    private static BodyInserter.Context bodyContext() {
        return new BodyInserter.Context() {
            @Override
            public List<org.springframework.http.codec.HttpMessageWriter<?>> messageWriters() {
                return ExchangeStrategies.withDefaults().messageWriters();
            }
            @Override
            public Optional<org.springframework.http.server.reactive.ServerHttpRequest> serverRequest() {
                return Optional.empty();
            }
            @Override
            public Map<String, Object> hints() {
                return Map.of();
            }
        };
    }

    private static void unavailable(Mono<?> work, String reason) {
        StepVerifier.create(work).expectErrorSatisfies(error -> assertThat(error)
                .isInstanceOf(ClearingNetwork.Unavailable.class).hasMessage(reason)).verify();
    }
}
