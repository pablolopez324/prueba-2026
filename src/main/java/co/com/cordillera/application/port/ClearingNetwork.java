package co.com.cordillera.application.port;

import co.com.cordillera.domain.Transfer;
import reactor.core.publisher.Mono;

public interface ClearingNetwork {
    enum Result { RECIBIDA, ACEPTADA, RECHAZADA }

    Mono<Result> reconcile(Transfer transfer);

    final class Unavailable extends RuntimeException {
        public Unavailable(String safeReason) {
            super(safeReason);
        }
    }
}
