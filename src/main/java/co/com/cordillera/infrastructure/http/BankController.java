package co.com.cordillera.infrastructure.http;

import co.com.cordillera.application.MovementService;
import co.com.cordillera.application.TransferService;
import co.com.cordillera.domain.Transfer;
import co.com.cordillera.domain.TransferOrder;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@Profile("!simulator")
public final class BankController {
    private final TransferService transfers;
    private final MovementService movements;

    public BankController(TransferService transfers, MovementService movements) {
        this.transfers = transfers;
        this.movements = movements;
    }

    public record NewTransfer(@NotNull @Pattern(regexp = "\\d{8,20}") String cuentaOrigen,
                              @NotNull @Pattern(regexp = "\\d{4}") String bancoDestino,
                              @NotNull @Pattern(regexp = "\\d{8,20}") String cuentaDestino,
                              @NotNull @Size(max = 30) String documentoDestino,
                              @NotNull @Min(1) @Max(500_000_000) Long valor,
                              @NotNull @Size(max = 60) String descripcion) {
        TransferOrder toOrder() {
            return new TransferOrder(cuentaOrigen, bancoDestino, cuentaDestino, documentoDestino, valor, descripcion);
        }

        @Override
        public String toString() {
            return "NewTransfer[datos protegidos]";
        }
    }

    public record TransferView(UUID id, Transfer.State estado, long valor, long gmf, String cuentaOrigen,
                               String cuentaDestino, Instant creadaEn, String motivoRechazo) {
        static TransferView of(Transfer transfer) {
            return new TransferView(transfer.id(), transfer.state(), transfer.order().amount(), transfer.gmf(),
                    mask(transfer.order().sourceAccount()), mask(transfer.order().destinationAccount()),
                    transfer.createdAt(), transfer.rejectionReason());
        }

        private static String mask(String number) {
            return "****" + number.substring(number.length() - 4);
        }
    }

    public record MovementView(long id, Instant fechaHora, String tipo, long valor, String referencia) { }
    public record MovementsView(List<MovementView> movimientos, String siguienteCursor) { }

    @PostMapping("/v1/transferencias")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Mono<TransferView> register(@RequestHeader("X-Cliente-Documento") String document,
                                       @RequestHeader("Idempotency-Key") UUID key,
                                       @Valid @RequestBody NewTransfer request) {
        return transfers.register(document, key, request.toOrder()).map(TransferView::of);
    }

    @GetMapping("/v1/transferencias/{id}")
    public Mono<TransferView> get(@RequestHeader("X-Cliente-Documento") String document, @PathVariable UUID id) {
        return transfers.get(document, id).map(TransferView::of);
    }

    @GetMapping("/v1/cuentas/{numero}/movimientos")
    public Mono<MovementsView> movements(@RequestHeader("X-Cliente-Documento") String document,
                                         @PathVariable String numero,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate desde,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate hasta,
                                         @RequestParam(required = false) Integer tamano,
                                         @RequestParam(required = false) String cursor) {
        return movements.list(document, numero, desde, hasta, tamano, cursor)
                .map(page -> new MovementsView(page.movements().stream()
                        .map(m -> new MovementView(m.id(), m.occurredAt(), m.type(), m.amount(), m.reference())).toList(),
                        page.nextCursor()));
    }
}
