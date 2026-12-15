package co.com.cordillera.application;

import co.com.cordillera.application.port.TransferQueue;
import co.com.cordillera.application.port.ClearingNetwork;
import co.com.cordillera.domain.Transfer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.concurrent.ThreadLocalRandom;

public final class DispatchTransfers {
    private static final Logger LOG = LoggerFactory.getLogger(DispatchTransfers.class);
    private final TransferQueue ledger;
    private final ClearingNetwork network;
    private final TransferService transfers;
    private final Clock clock;

    public DispatchTransfers(TransferQueue ledger, ClearingNetwork network, TransferService transfers, Clock clock) {
        this.ledger = ledger;
        this.network = network;
        this.transfers = transfers;
        this.clock = clock;
    }

    public Mono<Void> tick() {
        return Mono.defer(() -> {
            Instant now = clock.instant();
            ZonedDateTime local = now.atZone(TransferService.BANK_ZONE);
            if (local.getDayOfWeek() == DayOfWeek.SUNDAY && local.getHour() < 2) {
                return Mono.empty();
            }
            return ledger.pending(now, now.minus(Duration.ofDays(7)), 8)
                    .flatMap(this::dispatch, 4).then();
        }).onErrorMap(error -> new IllegalStateException(
                "Fallo del despachador; las operaciones permanecen recuperables. Tipo="
                        + error.getClass().getSimpleName()));
    }

    private Mono<Void> dispatch(Transfer transfer) {
        return Mono.defer(() -> {
            Instant now = clock.instant();
            return ledger.claim(transfer.id(), now, now.plusSeconds(45))
                    .filter(Boolean::booleanValue)
                    .flatMap(claimed -> network.reconcile(transfer)
                            .flatMap(result -> switch (result) {
                                case ACEPTADA -> transfers.settle(transfer, true);
                                case RECHAZADA -> transfers.settle(transfer, false);
                                case RECIBIDA -> reschedule(transfer, "RECIBIDA");
                            })
                            .onErrorResume(ClearingNetwork.Unavailable.class,
                                    error -> reschedule(transfer, error.getMessage())));
        });
    }

    private Mono<Void> reschedule(Transfer transfer, String safeReason) {
        long seconds = Math.min(300, 5L << Math.min(transfer.attempts(), 6));
        long jitter = ThreadLocalRandom.current().nextLong(1, 5);
        LOG.warn("RCI pendiente transferencia={} causa={} intento={}",
                transfer.id(), safeReason, transfer.attempts() + 1);
        return ledger.retryLater(transfer.id(), clock.instant().plusSeconds(seconds + jitter));
    }
}
