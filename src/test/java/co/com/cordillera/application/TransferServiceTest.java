package co.com.cordillera.application;

import co.com.cordillera.application.port.TransferLedger;
import co.com.cordillera.domain.Account;
import co.com.cordillera.domain.BusinessException;
import co.com.cordillera.domain.Transfer;
import co.com.cordillera.domain.TransferOrder;
import co.com.cordillera.infrastructure.security.RequestFingerprint;
import co.com.cordillera.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static co.com.cordillera.support.TestData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TransferServiceTest {
    @Mock TransferLedger ledger;
    private TransferService service;
    private final UUID key = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new TransferService(ledger, directUnitOfWork(), new RequestFingerprint(), CLOCK);
    }

    @Test
    void registersDebitAndTaxWithOneReferenceAndColombianDay() {
        Account account = ACCOUNTS.get(0);
        prepareNew(account, 0);
        prepareWrites();
        StepVerifier.create(service.register(LAURA, key, order(account.number(), 250_000)))
                .assertNext(t -> {
                    assertThat(t.state()).isEqualTo(Transfer.State.EN_PROCESO);
                    assertThat(t.gmf()).isEqualTo(1000);
                    assertThat(t.reference()).isEqualTo(REFERENCE);
                    assertThat(t.createdAt()).isEqualTo(NOW);
                    assertThat(t.businessDate()).isEqualTo(LocalDate.of(2026, 11, 5));
                }).verifyComplete();
        verify(ledger).adjustBalance(account.number(), -251_000);
        verify(ledger).addMovement(account.number(), NOW, "TRANSFERENCIA_ENVIADA", -250_000, REFERENCE);
        verify(ledger).addMovement(account.number(), NOW, "GMF", -1000, REFERENCE);
        verify(ledger).dailyTotal(LAURA, LocalDate.of(2026, 11, 5),
                Instant.parse("2026-11-05T05:00:00Z"), Instant.parse("2026-11-06T05:00:00Z"));
    }

    @Test
    void exemptAccountDoesNotCreateZeroTaxMovement() {
        Account account = ACCOUNTS.get(1);
        prepareNew(account, 0);
        prepareWrites();
        StepVerifier.create(service.register(LAURA, key, order(account.number(), 250_000)))
                .assertNext(t -> assertThat(t.gmf()).isZero()).verifyComplete();
        verify(ledger).adjustBalance(account.number(), -250_000);
        verify(ledger, never()).addMovement(anyString(), any(), eq("GMF"), anyLong(), anyString());
    }

    @Test
    void unknownOrForeignSourceHasNoSideEffects() {
        when(ledger.lockCustomerAccounts(LAURA)).thenReturn(Flux.fromIterable(ACCOUNTS.subList(0, 2)));
        when(ledger.byIdempotency(LAURA, key)).thenReturn(Mono.empty());
        expectBusinessError(service.register(LAURA, key, order(ACCOUNTS.get(3).number(), 100)), "CUENTA_AJENA");
        verify(ledger, never()).dailyTotal(anyString(), any(), any(), any());
        verify(ledger, never()).insertTransfer(any());
    }

    @Test
    void rejectsBlockedAccountBeforeAnyWrite() {
        Account account = ACCOUNTS.get(4);
        prepareNew(account, 0);
        expectBusinessError(service.register(account.document(), key, order(account.number(), 1)), "CUENTA_NO_ACTIVA");
        verify(ledger, never()).nextReference();
        verify(ledger, never()).insertTransfer(any());
    }

    @Test
    void rejectsInsufficientAvailableFunds() {
        Account account = ACCOUNTS.get(2);
        prepareNew(account, 0);
        expectBusinessError(service.register(account.document(), key, order(account.number(), 800_000)),
                "FONDOS_INSUFICIENTES");
        verify(ledger, never()).insertTransfer(any());
    }

    @Test
    void countsPendingTransfersFromOtherAccountsTowardDailyLimit() {
        Account account = ACCOUNTS.get(3);
        prepareNew(account, 9_900_000);
        expectBusinessError(service.register(account.document(), key, order(account.number(), 100_001)), "LIMITE_DIARIO");
        verify(ledger, never()).insertTransfer(any());
    }

    @ParameterizedTest
    @EnumSource(Transfer.State.class)
    void replaysSameBodyWithoutDebitEvenIfSourceIsNowBlocked(Transfer.State state) {
        Account original = ACCOUNTS.get(0);
        Transfer stored = transfer(original, 250_000, state, 0);
        Account blocked = new Account(original.number(), LAURA, original.type(), 1, 0, false, "BLOQUEADA");
        when(ledger.lockCustomerAccounts(LAURA)).thenReturn(Flux.just(blocked));
        when(ledger.byIdempotency(LAURA, stored.idempotencyKey())).thenReturn(Mono.just(stored));
        StepVerifier.create(service.register(LAURA, stored.idempotencyKey(), stored.order()))
                .expectNext(stored).verifyComplete();
        verify(ledger, never()).insertTransfer(any());
        verify(ledger, never()).adjustBalance(anyString(), anyLong());
        verify(ledger, never()).dailyTotal(anyString(), any(), any(), any());
    }

    static Stream<TransferOrder> changedBodies() {
        TransferOrder original = order(ACCOUNTS.get(0).number(), 250_000);
        return Stream.of(
                order(ACCOUNTS.get(1).number(), 250_000),
                new TransferOrder(original.sourceAccount(), "0052", original.destinationAccount(),
                        original.destinationDocument(), original.amount(), original.description()),
                new TransferOrder(original.sourceAccount(), original.destinationBank(), "4410098878",
                        original.destinationDocument(), original.amount(), original.description()),
                new TransferOrder(original.sourceAccount(), original.destinationBank(), original.destinationAccount(),
                        "CC 52998124", original.amount(), original.description()),
                order(original.sourceAccount(), 250_001),
                new TransferOrder(original.sourceAccount(), original.destinationBank(), original.destinationAccount(),
                        original.destinationDocument(), original.amount(), "Otro concepto"));
    }

    @ParameterizedTest
    @MethodSource("changedBodies")
    void everyBodyFieldParticipatesInIdempotencyConflict(TransferOrder changed) {
        Transfer stored = transfer(ACCOUNTS.get(0), 250_000);
        when(ledger.lockCustomerAccounts(LAURA)).thenReturn(Flux.fromIterable(ACCOUNTS.subList(0, 2)));
        when(ledger.byIdempotency(LAURA, stored.idempotencyKey())).thenReturn(Mono.just(stored));
        expectBusinessError(service.register(LAURA, stored.idempotencyKey(), changed), "IDEMPOTENCIA_CONFLICTO");
        verify(ledger, never()).insertTransfer(any());
    }

    @Test
    void failedInsertDoesNotSubscribeToDebitOrMovementWrites() {
        Account account = ACCOUNTS.get(0);
        prepareNew(account, 0);
        when(ledger.nextReference()).thenReturn(Mono.just(REFERENCE));
        when(ledger.insertTransfer(any())).thenReturn(Mono.error(new IllegalStateException("insert failed")));
        AtomicBoolean debit = new AtomicBoolean();
        AtomicBoolean movements = new AtomicBoolean();
        when(ledger.adjustBalance(anyString(), anyLong())).thenReturn(Mono.fromRunnable(() -> debit.set(true)));
        when(ledger.addMovement(anyString(), any(), anyString(), anyLong(), anyString()))
                .thenReturn(Mono.fromRunnable(() -> movements.set(true)));
        StepVerifier.create(service.register(LAURA, key, order(account.number(), 250_000)))
                .expectErrorMessage("insert failed").verify();
        assertThat(debit).isFalse();
        assertThat(movements).isFalse();
    }

    @Test
    void onlyOwnerCanReadTransfer() {
        Transfer stored = transfer(ACCOUNTS.get(0), 1000);
        when(ledger.transfer(stored.id())).thenReturn(Mono.just(stored));
        StepVerifier.create(service.get(LAURA, stored.id())).expectNext(stored).verifyComplete();
        expectBusinessError(service.get(COMPANY, stored.id()), "NO_ENCONTRADA");
    }

    @Test
    void absentTransferUsesSameErrorAsForeignTransfer() {
        when(ledger.transfer(key)).thenReturn(Mono.empty());
        expectBusinessError(service.get(LAURA, key), "NO_ENCONTRADA");
    }

    @Test
    void acceptedOrderFinalizesWithoutAnotherDebit() {
        Transfer stored = prepareSettlement(ACCOUNTS.get(0), 250_000);
        when(ledger.finish(stored.id(), Transfer.State.COMPLETADA, null)).thenReturn(Mono.empty());
        StepVerifier.create(service.settle(stored, true)).verifyComplete();
        verify(ledger, never()).adjustBalance(anyString(), anyLong());
        verify(ledger, never()).addMovement(anyString(), any(), anyString(), anyLong(), anyString());
    }

    @Test
    void confirmedRejectionReturnsAmountAndTaxAsSeparateMovements() {
        Transfer stored = prepareSettlement(ACCOUNTS.get(0), 250_000);
        prepareCompensation(stored);
        StepVerifier.create(service.settle(stored, false)).verifyComplete();
        verify(ledger).adjustBalance(stored.order().sourceAccount(), 251_000);
        verify(ledger).addMovement(stored.order().sourceAccount(), NOW, "REVERSO_TRANSFERENCIA", 250_000, REFERENCE);
        verify(ledger).addMovement(stored.order().sourceAccount(), NOW, "REVERSO_GMF", 1000, REFERENCE);
        verify(ledger).finish(stored.id(), Transfer.State.RECHAZADA, "RECHAZADA_POR_RCI");
    }

    @Test
    void rejectionOfExemptAccountHasNoTaxReversal() {
        Transfer stored = prepareSettlement(ACCOUNTS.get(1), 250_000);
        prepareCompensation(stored);
        StepVerifier.create(service.settle(stored, false)).verifyComplete();
        verify(ledger).adjustBalance(stored.order().sourceAccount(), 250_000);
        verify(ledger, never()).addMovement(anyString(), any(), eq("REVERSO_GMF"), anyLong(), anyString());
    }

    @ParameterizedTest
    @EnumSource(value = Transfer.State.class, names = {"COMPLETADA", "RECHAZADA"})
    void repeatedFinalizationCannotCompensateAgain(Transfer.State state) {
        Account account = ACCOUNTS.get(0);
        Transfer stale = transfer(account, 250_000);
        Transfer current = new Transfer(stale.id(), stale.clientDocument(), stale.idempotencyKey(),
                stale.requestHash(), stale.reference(), stale.order(), stale.gmf(), state, null,
                stale.createdAt(), stale.businessDate(), 0);
        when(ledger.lockCustomerAccounts(LAURA)).thenReturn(Flux.just(account));
        when(ledger.transfer(stale.id())).thenReturn(Mono.just(current));
        StepVerifier.create(service.settle(stale, false)).verifyComplete();
        verify(ledger, never()).adjustBalance(anyString(), anyLong());
        verify(ledger, never()).finish(any(), any(), any());
    }

    private void prepareNew(Account account, long dailyTotal) {
        when(ledger.lockCustomerAccounts(account.document())).thenReturn(Flux.just(account));
        when(ledger.byIdempotency(account.document(), key)).thenReturn(Mono.empty());
        when(ledger.dailyTotal(eq(account.document()), any(), any(), any())).thenReturn(Mono.just(dailyTotal));
    }

    private void prepareWrites() {
        when(ledger.nextReference()).thenReturn(Mono.just(REFERENCE));
        when(ledger.insertTransfer(any())).thenReturn(Mono.empty());
        when(ledger.adjustBalance(anyString(), anyLong())).thenReturn(Mono.empty());
        when(ledger.addMovement(anyString(), any(), anyString(), anyLong(), anyString())).thenReturn(Mono.empty());
    }

    private Transfer prepareSettlement(Account account, long amount) {
        Transfer stored = transfer(account, amount);
        when(ledger.lockCustomerAccounts(account.document())).thenReturn(Flux.just(account));
        when(ledger.transfer(stored.id())).thenReturn(Mono.just(stored));
        return stored;
    }

    private void prepareCompensation(Transfer stored) {
        when(ledger.adjustBalance(anyString(), anyLong())).thenReturn(Mono.empty());
        when(ledger.addMovement(anyString(), any(), anyString(), anyLong(), anyString())).thenReturn(Mono.empty());
        when(ledger.finish(stored.id(), Transfer.State.RECHAZADA, "RECHAZADA_POR_RCI")).thenReturn(Mono.empty());
    }

    private static void expectBusinessError(Mono<?> work, String code) {
        StepVerifier.create(work).expectErrorSatisfies(error -> assertThat(error)
                .isInstanceOfSatisfying(BusinessException.class, business -> assertThat(business.code()).isEqualTo(code)))
                .verify();
    }
}
