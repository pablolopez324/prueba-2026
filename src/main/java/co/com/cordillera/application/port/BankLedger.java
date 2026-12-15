package co.com.cordillera.application.port;

import co.com.cordillera.domain.Account;
import co.com.cordillera.domain.Movement;
import co.com.cordillera.domain.Transfer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public interface BankLedger {
    Flux<Account> lockCustomerAccounts(String document);
    Mono<Account> ownedAccount(String document, String number);
    Mono<Transfer> byIdempotency(String document, UUID key);
    Mono<Transfer> transfer(UUID id);
    Mono<Long> dailyTotal(String document, LocalDate date, Instant dayStart, Instant dayEnd);
    Mono<String> nextReference();
    Mono<Void> insertTransfer(Transfer transfer);
    Mono<Void> adjustBalance(String account, long delta);
    Mono<Void> addMovement(String account, Instant time, String type, long amount, String reference);
    Mono<Void> finish(UUID id, Transfer.State state, String reason);
    Flux<Movement> movements(String account, Instant from, Instant until, Instant beforeTime,
                             long beforeId, int limit);
    Flux<Transfer> pending(Instant now, Instant oldest, int limit);
    Mono<Boolean> claim(UUID id, Instant now, Instant until);
    Mono<Void> retryLater(UUID id, Instant nextAttempt);
}
