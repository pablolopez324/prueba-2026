package co.com.cordillera.infrastructure.persistence;

import co.com.cordillera.application.MovementService;
import co.com.cordillera.application.TransferService;
import co.com.cordillera.application.port.UnitOfWork;
import co.com.cordillera.domain.Account;
import co.com.cordillera.domain.BusinessException;
import co.com.cordillera.domain.Movement;
import co.com.cordillera.domain.Transfer;
import co.com.cordillera.infrastructure.security.RequestFingerprint;
import co.com.cordillera.infrastructure.security.SignedPageCursors;
import io.r2dbc.pool.ConnectionPool;
import io.r2dbc.pool.ConnectionPoolConfiguration;
import io.r2dbc.spi.ConnectionFactories;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.r2dbc.connection.init.ResourceDatabasePopulator;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static co.com.cordillera.support.TestData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Timeout(20)
class BankLedgerIntegrationTest {
    private ConnectionPool pool;
    private DatabaseClient db;
    private R2dbcBankLedger ledger;
    private UnitOfWork transactions;
    private TransferService service;

    @BeforeEach
    void setUp() {
        var factory = ConnectionFactories.get("r2dbc:h2:mem:///test_" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=2000");
        pool = new ConnectionPool(ConnectionPoolConfiguration.builder(factory).initialSize(2).maxSize(8).build());
        db = DatabaseClient.create(pool);
        ledger = new R2dbcBankLedger(db);
        var operator = TransactionalOperator.create(new R2dbcTransactionManager(pool));
        transactions = new UnitOfWork() {
            @Override
            public <T> Mono<T> transactional(Mono<T> work) {
                return operator.transactional(work);
            }
        };
        service = service(ledger, CLOCK);
        StepVerifier.create(new ResourceDatabasePopulator(new ClassPathResource("schema.sql"),
                new ClassPathResource("data.sql")).populate(pool)).verifyComplete();
    }

    @AfterEach
    void cleanUp() {
        if (pool != null) {
            StepVerifier.create(db.sql("DROP ALL OBJECTS").fetch().rowsUpdated().then(pool.disposeLater()))
                    .verifyComplete();
        }
    }

    static Stream<Account> seedAccounts() {
        return ACCOUNTS.stream();
    }

    @ParameterizedTest
    @MethodSource("seedAccounts")
    void importedAccountsAreReadableOnlyByTheirOwner(Account expected) {
        assertThat(read(ledger.ownedAccount(expected.document(), expected.number()))).isEqualTo(expected);
        StepVerifier.create(ledger.ownedAccount("CC 00000000", expected.number())).verifyComplete();
    }

    @Test
    void registrationPersistsBalancesTaxAndHistoryTogether() {
        Transfer transfer = register(ACCOUNTS.get(0), 250_000);
        assertThat(read(service.get(LAURA, transfer.id()))).isEqualTo(transfer);
        assertThat(balance(ACCOUNTS.get(0))).isEqualTo(749_000);
        assertThat(entries(transfer)).extracting(Movement::type, Movement::amount)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("TRANSFERENCIA_ENVIADA", -250_000L),
                        org.assertj.core.groups.Tuple.tuple("GMF", -1000L));
        assertThat(read(daily(LAURA, LocalDate.of(2026, 11, 5)))).isEqualTo(250_000);
    }

    @Test
    void replayAfterCompletionKeepsOriginalIdAndOneDebit() {
        Transfer first = register(ACCOUNTS.get(0), 250_000);
        StepVerifier.create(service.settle(first, true)).verifyComplete();
        Transfer replay = read(service.register(LAURA, first.idempotencyKey(), first.order()));
        assertThat(replay.id()).isEqualTo(first.id());
        assertThat(replay.state()).isEqualTo(Transfer.State.COMPLETADA);
        assertThat(balance(ACCOUNTS.get(0))).isEqualTo(749_000);
        assertThat(entries(first)).hasSize(2);
    }

    @Test
    void sameKeyWithOtherBodyFailsWithoutChangingLedger() {
        Transfer first = register(ACCOUNTS.get(0), 250_000);
        businessError(service.register(LAURA, first.idempotencyKey(), order(first.order().sourceAccount(), 250_001)),
                "IDEMPOTENCIA_CONFLICTO");
        assertThat(balance(ACCOUNTS.get(0))).isEqualTo(749_000);
        assertThat(entries(first)).hasSize(2);
    }

    @Test
    void eightConcurrentRetriesCreateExactlyOneTransferAndDebit() {
        UUID key = UUID.randomUUID();
        List<Transfer> results = read(Flux.range(0, 8).flatMap(i -> service.register(LAURA, key,
                order(ACCOUNTS.get(0).number(), 250_000)).subscribeOn(Schedulers.parallel()), 8).collectList());
        assertThat(results).hasSize(8);
        assertThat(results.stream().map(Transfer::id).distinct()).hasSize(1);
        assertThat(entries(results.get(0))).hasSize(2);
        assertThat(balance(ACCOUNTS.get(0))).isEqualTo(749_000);
    }

    @Test
    void concurrentTransfersCannotOverdrawSameAccount() {
        Account account = ACCOUNTS.get(0);
        List<Outcome> outcomes = read(Flux.range(0, 2).flatMap(i -> outcome(service.register(LAURA,
                UUID.randomUUID(), order(account.number(), 600_000))).subscribeOn(Schedulers.parallel()), 2).collectList());
        assertThat(outcomes).extracting(Outcome::code).containsExactlyInAnyOrder("OK", "FONDOS_INSUFICIENTES");
        assertThat(balance(account)).isEqualTo(397_600);
        assertThat(read(daily(LAURA, LocalDate.of(2026, 11, 5)))).isEqualTo(600_000);
    }

    @ParameterizedTest
    @CsvSource({"5000000,true", "5000001,false"})
    void concurrentTransfersFromDifferentAccountsShareOneDailyLimit(long amount, boolean bothAllowed) {
        StepVerifier.create(db.sql("UPDATE accounts SET balance=6000000 WHERE document=:doc").bind("doc", LAURA)
                .fetch().rowsUpdated()).expectNext(2L).verifyComplete();
        List<Outcome> outcomes = read(Flux.fromIterable(ACCOUNTS.subList(0, 2))
                .flatMap(account -> outcome(service.register(LAURA, UUID.randomUUID(), order(account.number(), amount)))
                        .subscribeOn(Schedulers.parallel()), 2).collectList());
        assertThat(outcomes).extracting(Outcome::code)
                .containsExactlyInAnyOrder(bothAllowed ? new String[]{"OK", "OK"} : new String[]{"OK", "LIMITE_DIARIO"});
        long debit = outcomes.stream().filter(o -> o.transfer() != null)
                .mapToLong(o -> o.transfer().order().amount() + o.transfer().gmf()).sum();
        assertThat(balance(ACCOUNTS.get(0)) + balance(ACCOUNTS.get(1))).isEqualTo(12_000_000 - debit);
        assertThat(read(daily(LAURA, LocalDate.of(2026, 11, 5)))).isEqualTo(bothAllowed ? amount * 2 : amount);
    }

    @Test
    void concurrentRejectionsRefundExactlyOnceAndReleaseDailyLimit() {
        Transfer transfer = register(ACCOUNTS.get(0), 250_000);
        StepVerifier.create(Flux.range(0, 4).flatMap(i -> service.settle(transfer, false)
                .subscribeOn(Schedulers.parallel()), 4).then()).verifyComplete();
        assertThat(balance(ACCOUNTS.get(0))).isEqualTo(1_000_000);
        assertThat(entries(transfer)).hasSize(4);
        assertThat(entries(transfer).stream().mapToLong(Movement::amount).sum()).isZero();
        assertThat(read(service.get(LAURA, transfer.id())).state()).isEqualTo(Transfer.State.RECHAZADA);
        assertThat(read(daily(LAURA, LocalDate.of(2026, 11, 5)))).isZero();
    }

    @Test
    void completedTransferCannotBeRefundedByStaleRejectCallback() {
        Transfer transfer = register(ACCOUNTS.get(0), 250_000);
        StepVerifier.create(service.settle(transfer, true).then(service.settle(transfer, false))).verifyComplete();
        assertThat(balance(ACCOUNTS.get(0))).isEqualTo(749_000);
        assertThat(entries(transfer)).hasSize(2);
        assertThat(read(service.get(LAURA, transfer.id())).state()).isEqualTo(Transfer.State.COMPLETADA);
    }

    @Test
    void failureAfterDebitRollsBackTransferBalanceAndBothMovements() {
        R2dbcBankLedger failing = spy(ledger);
        doReturn(Mono.error(new IllegalStateException("tax write failed"))).when(failing)
                .addMovement(anyString(), any(), eq("GMF"), anyLong(), anyString());
        TransferService failingService = service(failing, CLOCK);
        UUID key = UUID.randomUUID();
        StepVerifier.create(failingService.register(LAURA, key, order(ACCOUNTS.get(0).number(), 250_000)))
                .expectErrorMessage("tax write failed").verify();
        assertThat(balance(ACCOUNTS.get(0))).isEqualTo(1_000_000);
        StepVerifier.create(ledger.byIdempotency(LAURA, key)).verifyComplete();
        assertThat(read(db.sql("SELECT COUNT(*) AS n FROM movements WHERE account_number='10020003344'")
                .map((row, metadata) -> row.get("n", Long.class)).one())).isEqualTo(2);
        Transfer retried = read(service.register(LAURA, key, order(ACCOUNTS.get(0).number(), 250_000)));
        assertThat(entries(retried)).hasSize(2);
        assertThat(balance(ACCOUNTS.get(0))).isEqualTo(749_000);
    }

    @Test
    void failedCompensationRollsBackRefundAndCanBeRecovered() {
        Transfer transfer = register(ACCOUNTS.get(0), 250_000);
        R2dbcBankLedger failing = spy(ledger);
        doReturn(Mono.error(new IllegalStateException("refund tax write failed"))).when(failing)
                .addMovement(anyString(), any(), eq("REVERSO_GMF"), anyLong(), anyString());
        StepVerifier.create(service(failing, CLOCK).settle(transfer, false))
                .expectErrorMessage("refund tax write failed").verify();
        assertThat(balance(ACCOUNTS.get(0))).isEqualTo(749_000);
        assertThat(entries(transfer)).hasSize(2);
        assertThat(read(service.get(LAURA, transfer.id())).state()).isEqualTo(Transfer.State.EN_PROCESO);
        StepVerifier.create(service.settle(transfer, false)).verifyComplete();
        assertThat(balance(ACCOUNTS.get(0))).isEqualTo(1_000_000);
        assertThat(entries(transfer)).hasSize(4);
    }

    @Test
    void debitCanUseExactlyAvailableFundsWithoutReducingHeldBalance() {
        Account account = ACCOUNTS.get(2);
        Transfer transfer = register(account, 796_813);
        Account result = read(ledger.ownedAccount(account.document(), account.number()));
        assertThat(result.balance()).isEqualTo(4_200_000);
        assertThat(result.held()).isEqualTo(4_200_000);
        assertThat(transfer.gmf()).isEqualTo(3187);
    }

    @ParameterizedTest
    @MethodSource("zeroTaxAccounts")
    void zeroTaxCreatesNoTaxOrTaxReversalMovement(Account account) {
        Transfer transfer = register(account, 1);
        assertThat(entries(transfer)).extracting(Movement::type).containsExactly("TRANSFERENCIA_ENVIADA");
        StepVerifier.create(service.settle(transfer, false)).verifyComplete();
        assertThat(entries(transfer)).extracting(Movement::type)
                .containsExactlyInAnyOrder("TRANSFERENCIA_ENVIADA", "REVERSO_TRANSFERENCIA");
        assertThat(balance(account)).isEqualTo(account.balance());
    }

    static Stream<Account> zeroTaxAccounts() {
        return Stream.of(ACCOUNTS.get(0), ACCOUNTS.get(1));
    }

    @Test
    void migratedTransferCountsTowardDailyLimitButChequeAndTaxDoNot() {
        assertThat(read(daily(ACCOUNTS.get(2).document(), LocalDate.of(2026, 11, 2)))).isEqualTo(1_234_567);
        assertThat(read(daily(ACCOUNTS.get(2).document(), LocalDate.of(2026, 11, 3)))).isZero();
        assertThat(read(daily(ACCOUNTS.get(7).document(), LocalDate.of(2026, 11, 4)))).isEqualTo(3_000_000);
    }

    @Test
    void dailyBoundaryIsColombianMidnightAndNextDayIsExcluded() {
        StepVerifier.create(ledger.addMovement(ACCOUNTS.get(0).number(), Instant.parse("2026-11-05T05:00:00Z"),
                "TRANSFERENCIA_ENVIADA", -100, "LEGACY-START")
                .then(ledger.addMovement(ACCOUNTS.get(0).number(), Instant.parse("2026-11-06T05:00:00Z"),
                        "TRANSFERENCIA_ENVIADA", -200, "LEGACY-END"))).verifyComplete();
        assertThat(read(daily(LAURA, LocalDate.of(2026, 11, 5)))).isEqualTo(100);
    }

    @Test
    void newBankingDayDoesNotReuseYesterdayLimit() {
        register(ACCOUNTS.get(0), 250_000);
        assertThat(read(daily(LAURA, LocalDate.of(2026, 11, 5)))).isEqualTo(250_000);
        assertThat(read(daily(LAURA, LocalDate.of(2026, 11, 6)))).isZero();
        TransferService tomorrow = service(ledger, Clock.fixed(NOW.plusSeconds(86_400), ZoneOffset.UTC));
        assertThat(read(tomorrow.register(LAURA, UUID.randomUUID(), order(ACCOUNTS.get(0).number(), 1000)))
                .businessDate()).isEqualTo(LocalDate.of(2026, 11, 6));
    }

    @Test
    void importedMovementsPageByDescendingDateAndIdWithoutDuplicates() {
        MovementService movements = movementService();
        var first = read(movements.list(LAURA, ACCOUNTS.get(0).number(),
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), 1, null));
        var second = read(movements.list(LAURA, ACCOUNTS.get(0).number(), null, null, null, first.nextCursor()));
        assertThat(first.movements()).extracting(Movement::id, Movement::amount)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(2L, -1000L));
        assertThat(second.movements()).extracting(Movement::id, Movement::amount)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(1L, -250_000L));
        assertThat(second.nextCursor()).isNull();
    }

    @Test
    void exactEndOfDateWindowIsExcludedFromFirstPage() {
        StepVerifier.create(ledger.addMovement(ACCOUNTS.get(0).number(), Instant.parse("2026-11-01T05:00:00Z"),
                "RECAUDO", 100, "BOUNDARY")).verifyComplete();
        var page = read(movementService().list(LAURA, ACCOUNTS.get(0).number(),
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), 50, null));
        assertThat(page.movements()).extracting(Movement::reference).doesNotContain("BOUNDARY");
        assertThat(page.movements()).hasSize(2);
    }

    @Test
    void newWritesDoNotEnterAnExistingCursorWindow() {
        StepVerifier.create(ledger.addMovement(ACCOUNTS.get(0).number(), NOW.minusSeconds(2), "RECAUDO", 10, "EARLIER-1")
                .then(ledger.addMovement(ACCOUNTS.get(0).number(), NOW.minusSeconds(2), "RECAUDO", 20, "EARLIER-2")))
                .verifyComplete();
        MovementService movements = movementService();
        var first = read(movements.list(LAURA, ACCOUNTS.get(0).number(), null, null, 1, null));
        StepVerifier.create(ledger.addMovement(ACCOUNTS.get(0).number(), NOW.plusSeconds(1),
                "RECAUDO", 30, "LATER")).verifyComplete();
        var second = read(movements.list(LAURA, ACCOUNTS.get(0).number(), null, null, null, first.nextCursor()));
        assertThat(first.movements()).extracting(Movement::reference).containsExactly("EARLIER-2");
        assertThat(second.movements()).extracting(Movement::reference).containsExactly("EARLIER-1");
    }

    @Test
    void claimsAreAtomicAndExpiredLeasesRecoverAfterWorkerCrash() {
        Transfer transfer = register(ACCOUNTS.get(0), 1000);
        List<Boolean> claims = read(Flux.range(0, 2).flatMap(i -> ledger.claim(transfer.id(), NOW, NOW.plusSeconds(45))
                .subscribeOn(Schedulers.parallel()), 2).collectList());
        assertThat(claims).containsExactlyInAnyOrder(true, false);
        StepVerifier.create(ledger.pending(NOW.plusSeconds(44), NOW.minusSeconds(3600), 8)).verifyComplete();
        StepVerifier.create(ledger.pending(NOW.plusSeconds(45), NOW.minusSeconds(3600), 8))
                .assertNext(t -> assertThat(t.attempts()).isEqualTo(1)).verifyComplete();
        assertThat(read(ledger.claim(transfer.id(), NOW.plusSeconds(45), NOW.plusSeconds(90)))).isTrue();
    }

    @Test
    void backoffAndTerminalStatesControlPendingEligibility() {
        Transfer transfer = register(ACCOUNTS.get(0), 1000);
        StepVerifier.create(ledger.retryLater(transfer.id(), NOW.plusSeconds(100))).verifyComplete();
        StepVerifier.create(ledger.pending(NOW.plusSeconds(99), NOW.minusSeconds(3600), 8)).verifyComplete();
        StepVerifier.create(ledger.pending(NOW.plusSeconds(100), NOW.minusSeconds(3600), 8))
                .expectNextCount(1).verifyComplete();
        StepVerifier.create(service.settle(transfer, true)).verifyComplete();
        StepVerifier.create(ledger.pending(NOW.plusSeconds(101), NOW.minusSeconds(3600), 8)).verifyComplete();
    }

    @Test
    void operationsOlderThanSevenDaysAreNotAutomaticallyDispatched() {
        register(ACCOUNTS.get(0), 1000);
        Instant later = NOW.plusSeconds(8 * 86_400);
        StepVerifier.create(ledger.pending(later, later.minusSeconds(7 * 86_400), 8)).verifyComplete();
    }

    private Transfer register(Account account, long amount) {
        return read(service.register(account.document(), UUID.randomUUID(), order(account.number(), amount)));
    }

    private TransferService service(R2dbcBankLedger repository, Clock clock) {
        return new TransferService(repository, transactions, new RequestFingerprint(), clock);
    }

    private MovementService movementService() {
        return new MovementService(ledger, new SignedPageCursors("unit-test-signing-value-".repeat(2), json()), CLOCK);
    }

    private long balance(Account account) {
        return read(ledger.ownedAccount(account.document(), account.number())).balance();
    }

    private List<Movement> entries(Transfer transfer) {
        return read(ledger.movements(transfer.order().sourceAccount(), NOW.minusSeconds(1),
                NOW.plusSeconds(1), Long.MIN_VALUE, 200).filter(m -> m.reference().equals(transfer.reference())).collectList());
    }

    private Mono<Long> daily(String document, LocalDate date) {
        return ledger.dailyTotal(document, date, date.atStartOfDay(TransferService.BANK_ZONE).toInstant(),
                date.plusDays(1).atStartOfDay(TransferService.BANK_ZONE).toInstant());
    }

    private record Outcome(Transfer transfer, String code) { }

    private static Mono<Outcome> outcome(Mono<Transfer> operation) {
        return operation.map(t -> new Outcome(t, "OK"))
                .onErrorResume(BusinessException.class, e -> Mono.just(new Outcome(null, e.code())));
    }

    private static <T> T read(Mono<T> operation) {
        AtomicReference<T> value = new AtomicReference<>();
        StepVerifier.create(operation).assertNext(value::set).verifyComplete();
        return value.get();
    }

    private static void businessError(Mono<?> work, String code) {
        StepVerifier.create(work).expectErrorSatisfies(error -> assertThat(error)
                .isInstanceOfSatisfying(BusinessException.class, business -> assertThat(business.code()).isEqualTo(code)))
                .verify();
    }
}
