package co.com.cordillera.infrastructure.simulator;

import co.com.cordillera.application.port.ClearingNetwork.Result;
import co.com.cordillera.infrastructure.http.ApiErrors.ErrorBody;
import co.com.cordillera.infrastructure.rci.RciWebClient.Reply;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.ZonedDateTime;

import static co.com.cordillera.application.TransferService.BANK_ZONE;

@RestController
@Profile("simulator")
public final class RciSimulator {
    private final DatabaseClient db;

    public RciSimulator(DatabaseClient db) {
        this.db = db;
    }

    public record SimulatedOrder(@NotNull @Pattern(regexp = "[A-Z0-9]{16}") String referencia,
                                  @NotNull @Pattern(regexp = "0047") String bancoOrigen,
                                  @NotNull @Pattern(regexp = "\\d{8,20}") String cuentaOrigen,
                                  @NotNull @Pattern(regexp = "\\d{4}") String bancoDestino,
                                  @NotNull @Pattern(regexp = "\\d{8,20}") String cuentaDestino,
                                  @NotNull @Pattern(regexp = "(CC \\d{5,15}|NIT \\d{5,15}-\\d)") String documentoDestino,
                                  @NotNull @Min(1) Long valor) {
        @Override
        public String toString() {
            return "SimulatedOrder[datos protegidos]";
        }
    }

    @GetMapping("/v2/ordenes/{reference}")
    public Mono<ResponseEntity<Reply>> get(@PathVariable String reference) {
        if (maintenance()) {
            return Mono.just(ResponseEntity.status(503).build());
        }
        return db.sql("SELECT state FROM rci_orders WHERE reference=:ref").bind("ref", reference)
                .map((r, m) -> new Reply(reference, Result.valueOf(r.get("state", String.class)), null))
                .one().map(ResponseEntity::ok).defaultIfEmpty(ResponseEntity.notFound().build());
    }

    @PostMapping("/v2/ordenes")
    public Mono<ResponseEntity<Object>> post(@Valid @RequestBody SimulatedOrder request) {
        String bank = request.bancoDestino();
        if (maintenance() || "9003".equals(bank)) {
            return Mono.just(ResponseEntity.status(503).body(new ErrorBody("NO_DISPONIBLE", "Mantenimiento.")));
        }
        if ("9005".equals(bank)) {
            return Mono.delay(Duration.ofSeconds(15))
                    .thenReturn(ResponseEntity.status(503).body(new ErrorBody("NO_DISPONIBLE", "Tiempo agotado.")));
        }
        Result state = "9001".equals(bank) ? Result.RECHAZADA : Result.ACEPTADA;
        Duration delay = Duration.ofMillis("9002".equals(bank) ? 8000 : 900);
        return db.sql("INSERT INTO rci_orders(reference,state) VALUES(:ref,:state)")
                .bind("ref", request.referencia()).bind("state", state.name())
                .fetch().rowsUpdated()
                .flatMap(count -> {
                    if ("9007".equals(bank)) {
                        return Mono.just(ResponseEntity.status(409)
                                .<Object>body(new ErrorBody("REFERENCIA_DUPLICADA", "Referencia existente.")));
                    }
                    Duration responseDelay = "9004".equals(bank) ? Duration.ofSeconds(15) : delay;
                    return Mono.delay(responseDelay).thenReturn(ResponseEntity.ok()
                            .<Object>body(new Reply(request.referencia(), state,
                                    state == Result.RECHAZADA ? "RECHAZO_SIMULADO" : null)));
                })
                .onErrorResume(DuplicateKeyException.class, error -> Mono.just(ResponseEntity.status(409)
                        .body(new ErrorBody("REFERENCIA_DUPLICADA", "Referencia existente."))));
    }

    private static boolean maintenance() {
        ZonedDateTime now = ZonedDateTime.now(BANK_ZONE);
        return now.getDayOfWeek() == DayOfWeek.SUNDAY && now.getHour() < 2;
    }
}
