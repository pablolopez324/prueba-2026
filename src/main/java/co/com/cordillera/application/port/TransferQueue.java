package co.com.cordillera.application.port;

import co.com.cordillera.domain.Transfer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.UUID;

public interface TransferQueue {
    Flux<Transfer> pending(Instant now, Instant oldest, int limit);
    Mono<Boolean> claim(UUID id, Instant now, Instant until);
    Mono<Void> retryLater(UUID id, Instant nextAttempt);
}
