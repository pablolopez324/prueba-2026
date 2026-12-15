package co.com.cordillera.infrastructure.http;

import co.com.cordillera.domain.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.r2dbc.spi.R2dbcException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.util.UUID;

@Component
@Order(-2)
public final class ApiErrors implements WebExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);
    public record ErrorBody(String codigo, String mensaje) { }
    private final ObjectMapper json;

    public ApiErrors(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(error);
        }
        HttpStatus status;
        ErrorBody body;
        if (error instanceof BusinessException business) {
            status = switch (business.code()) {
                case "CUENTA_AJENA" -> HttpStatus.FORBIDDEN;
                case "NO_ENCONTRADA" -> HttpStatus.NOT_FOUND;
                case "NO_AUTORIZADO" -> HttpStatus.UNAUTHORIZED;
                case "IDEMPOTENCIA_CONFLICTO" -> HttpStatus.CONFLICT;
                case "DEMASIADAS_SOLICITUDES" -> HttpStatus.TOO_MANY_REQUESTS;
                case "VALIDACION" -> HttpStatus.BAD_REQUEST;
                default -> HttpStatus.UNPROCESSABLE_ENTITY;
            };
            body = new ErrorBody(business.code(), business.getMessage());
        } else if (error instanceof ResponseStatusException response && response.getStatusCode().is4xxClientError()) {
            status = HttpStatus.valueOf(response.getStatusCode().value());
            body = new ErrorBody(status == HttpStatus.NOT_FOUND ? "NO_ENCONTRADA" : "VALIDACION",
                    "Solicitud no valida.");
        } else {
            String incident = UUID.randomUUID().toString();
            boolean database = error instanceof DataAccessException || error instanceof R2dbcException;
            status = database ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.INTERNAL_SERVER_ERROR;
            body = new ErrorBody(database ? "NO_DISPONIBLE" : "ERROR_INTERNO",
                    "No fue posible procesar la solicitud. Referencia: " + incident);
            // Driver exceptions can contain SQL parameters; never log their message or stack trace.
            StackTraceElement origin = error.getStackTrace().length == 0 ? null : error.getStackTrace()[0];
            LOG.error("Solicitud fallida incidente={} tipo={} origen={}",
                    incident, error.getClass().getSimpleName(), origin);
        }
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        exchange.getResponse().getHeaders().setCacheControl("no-store");
        if (status == HttpStatus.TOO_MANY_REQUESTS || status == HttpStatus.SERVICE_UNAVAILABLE) {
            exchange.getResponse().getHeaders().set("Retry-After", "5");
        }
        try {
            return exchange.getResponse().writeWith(Mono.just(exchange.getResponse().bufferFactory()
                    .wrap(json.writeValueAsBytes(body))));
        } catch (JsonProcessingException serializationError) {
            return Mono.error(serializationError);
        }
    }
}
