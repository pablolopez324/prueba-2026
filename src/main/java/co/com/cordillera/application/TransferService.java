package co.com.cordillera.application;

import co.com.cordillera.application.port.TransferLedger;
import co.com.cordillera.application.port.OrderFingerprint;
import co.com.cordillera.application.port.UnitOfWork;
import co.com.cordillera.domain.Account;
import co.com.cordillera.domain.BusinessException;
import co.com.cordillera.domain.Transfer;
import co.com.cordillera.domain.TransferOrder;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

public final class TransferService {
    public static final ZoneId BANK_ZONE = ZoneId.of("America/Bogota");
    private final TransferLedger ledger;
    private final UnitOfWork transactions;
    private final OrderFingerprint fingerprint;
    private final Clock clock;

    public TransferService(TransferLedger ledger, UnitOfWork transactions, OrderFingerprint fingerprint, Clock clock) {
        this.ledger = ledger;
        this.transactions = transactions;
        this.fingerprint = fingerprint;
        this.clock = clock;
    }

    public Mono<Transfer> register(String document, UUID key, TransferOrder order) {
        return transactions.transactional(Mono.defer(() -> ledger.lockCustomerAccounts(document).collectList()
                .flatMap(accounts -> ledger.byIdempotency(document, key)
                        .flatMap(existing -> existing.requestHash().equals(fingerprint.hash(order))
                                ? Mono.just(existing)
                                : Mono.error(new BusinessException("IDEMPOTENCIA_CONFLICTO",
                                        "La clave ya fue utilizada con otro cuerpo.")))
                        .switchIfEmpty(Mono.defer(() -> {
                            Account account = accounts.stream()
                                    .filter(a -> a.number().equals(order.sourceAccount())).findFirst()
                                    .orElseThrow(() -> new BusinessException("CUENTA_AJENA",
                                            "La cuenta no pertenece al cliente."));
                            return create(document, key, order, account);
                        })))));
    }

    private Mono<Transfer> create(String document, UUID key, TransferOrder order, Account account) {
        Instant now = clock.instant();
        LocalDate day = LocalDate.ofInstant(now, BANK_ZONE);
        return ledger.dailyTotal(document, day, day.atStartOfDay(BANK_ZONE).toInstant(),
                        day.plusDays(1).atStartOfDay(BANK_ZONE).toInstant())
                .flatMap(total -> {
                    account.validateDebit(order.amount(), total);
                    return ledger.nextReference();
                })
                .flatMap(reference -> {
                    Transfer transfer = new Transfer(UUID.randomUUID(), document, key, fingerprint.hash(order),
                            reference, order, account.tax(order.amount()), Transfer.State.EN_PROCESO, null, now, day, 0);
                    return ledger.insertTransfer(transfer)
                            .then(ledger.adjustBalance(account.number(), -order.amount() - transfer.gmf()))
                            .then(ledger.addMovement(account.number(), now, "TRANSFERENCIA_ENVIADA", -order.amount(), reference))
                            .then(transfer.gmf() == 0 ? Mono.empty()
                                    : ledger.addMovement(account.number(), now, "GMF", -transfer.gmf(), reference))
                            .thenReturn(transfer);
                });
    }

    public Mono<Transfer> get(String document, UUID id) {
        return ledger.transfer(id).filter(t -> t.clientDocument().equals(document))
                .switchIfEmpty(Mono.error(new BusinessException("NO_ENCONTRADA", "Transferencia no encontrada.")));
    }

    public Mono<Void> settle(Transfer candidate, boolean accepted) {
        return transactions.transactional(ledger.lockCustomerAccounts(candidate.clientDocument()).then()
                .then(ledger.transfer(candidate.id()))
                .filter(current -> current.state() == Transfer.State.EN_PROCESO)
                .flatMap(current -> {
                    if (accepted) {
                        return ledger.finish(current.id(), Transfer.State.COMPLETADA, null);
                    }
                    Instant now = clock.instant();
                    String account = current.order().sourceAccount();
                    return ledger.adjustBalance(account, current.order().amount() + current.gmf())
                            .then(ledger.addMovement(account, now, "REVERSO_TRANSFERENCIA",
                                    current.order().amount(), current.reference()))
                            .then(current.gmf() == 0 ? Mono.empty()
                                    : ledger.addMovement(account, now, "REVERSO_GMF", current.gmf(), current.reference()))
                            .then(ledger.finish(current.id(), Transfer.State.RECHAZADA, "RECHAZADA_POR_RCI"));
                }).then());
    }
}
