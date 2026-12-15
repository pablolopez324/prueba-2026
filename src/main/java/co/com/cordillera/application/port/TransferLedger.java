package co.com.cordillera.application.port;

import co.com.cordillera.domain.Account;
import co.com.cordillera.domain.Transfer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public interface TransferLedger {
    Flux<Account> lockCustomerAccounts(String document);
    Mono<Transfer> byIdempotency(String document, UUID key);
    Mono<Transfer> transfer(UUID id);
    Mono<Long> dailyTotal(String document, LocalDate date, Instant dayStart, Instant dayEnd);
    Mono<String> nextReference();
    Mono<Void> insertTransfer(Transfer transfer);
    Mono<Void> adjustBalance(String account, long delta);
    Mono<Void> addMovement(String account, Instant time, String type, long amount, String reference);
    Mono<Void> finish(UUID id, Transfer.State state, String reason);
}
