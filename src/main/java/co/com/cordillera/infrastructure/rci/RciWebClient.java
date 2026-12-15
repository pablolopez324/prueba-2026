package co.com.cordillera.infrastructure.rci;

import co.com.cordillera.application.port.ClearingNetwork;
import co.com.cordillera.domain.Transfer;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.context.annotation.Profile;
import org.springframework.core.codec.DecodingException;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.concurrent.TimeoutException;

@Component
@Profile("!simulator")
public final class RciWebClient implements ClearingNetwork {
    private final WebClient client;

    public RciWebClient(WebClient clearingHttpClient) {
        this.client = clearingHttpClient;
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Order(String referencia, String bancoOrigen, String cuentaOrigen, String bancoDestino,
                        String cuentaDestino, String documentoDestino, long valor) {
        @Override
        public String toString() {
            return "Order[datos protegidos]";
        }
    }

    public record Reply(String referencia, Result estado, String motivo) {
        @Override
        public String toString() {
            return "Reply[estado=" + estado + "]";
        }
    }

    @Override
    public Mono<Result> reconcile(Transfer transfer) {
        return lookup(transfer.reference())
                .switchIfEmpty(Mono.defer(() -> submit(transfer)))
                .onErrorMap(WebClientRequestException.class, error -> new Unavailable("TRANSPORTE"))
                .onErrorMap(TimeoutException.class, error -> new Unavailable("TIMEOUT"))
                .onErrorMap(DecodingException.class, error -> new Unavailable("CONTRATO_INVALIDO"));
    }

    private Mono<Result> lookup(String reference) {
        return client.get().uri("/v2/ordenes/{reference}", reference).exchangeToMono(response -> {
            int status = response.statusCode().value();
            if (status == 404) {
                return response.releaseBody().then(Mono.empty());
            }
            if (status == 200) {
                return response.bodyToMono(Reply.class).switchIfEmpty(Mono.error(new Unavailable("RESPUESTA_VACIA")))
                        .flatMap(reply -> validate(reply, reference, false));
            }
            return response.releaseBody().then(Mono.error(new Unavailable("HTTP_" + status)));
        }).timeout(Duration.ofSeconds(12));
    }

    private Mono<Result> submit(Transfer transfer) {
        var order = transfer.order();
        Order payload = new Order(transfer.reference(), "0047", order.sourceAccount(), order.destinationBank(),
                order.destinationAccount(), order.destinationDocument(), order.amount());
        return client.post().uri("/v2/ordenes").bodyValue(payload).exchangeToMono(response -> {
            int status = response.statusCode().value();
            if (status == 409) {
                return response.releaseBody().thenReturn(Result.RECIBIDA);
            }
            if (status == 200) {
                return response.bodyToMono(Reply.class).switchIfEmpty(Mono.error(new Unavailable("RESPUESTA_VACIA")))
                        .flatMap(reply -> validate(reply, transfer.reference(), true));
            }
            return response.releaseBody().then(Mono.error(new Unavailable("HTTP_" + status)));
        }).timeout(Duration.ofSeconds(12));
    }

    private static Mono<Result> validate(Reply reply, String reference, boolean post) {
        if (!reference.equals(reply.referencia()) || reply.estado() == null
                || (post && reply.estado() == Result.RECIBIDA)) {
            return Mono.error(new Unavailable("CONTRATO_INVALIDO"));
        }
        return Mono.just(reply.estado());
    }
}
