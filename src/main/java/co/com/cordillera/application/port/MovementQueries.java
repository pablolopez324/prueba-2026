package co.com.cordillera.application.port;

import co.com.cordillera.domain.Account;
import co.com.cordillera.domain.Movement;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;

public interface MovementQueries {
    Mono<Account> ownedAccount(String document, String number);
    Flux<Movement> movements(String account, Instant from, Instant beforeTime, long beforeId, int limit);
}
