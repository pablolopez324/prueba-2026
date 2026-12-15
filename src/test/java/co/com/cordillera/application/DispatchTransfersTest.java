package co.com.cordillera.application;

import co.com.cordillera.application.port.TransferQueue;
import co.com.cordillera.application.port.ClearingNetwork;
import co.com.cordillera.domain.Transfer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static co.com.cordillera.support.TestData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DispatchTransfersTest {
    @Mock TransferQueue ledger;
    @Mock ClearingNetwork network;
    @Mock TransferService transfers;
    private DispatchTransfers dispatcher;

    @BeforeEach
    void setUp() {
        dispatcher = new DispatchTransfers(ledger, network, transfers, CLOCK);
    }

    @ParameterizedTest
    @EnumSource(value = ClearingNetwork.Result.class, names = {"ACEPTADA", "RECHAZADA"})
    void confirmedResultIsSettledOnlyAfterAcquiringLease(ClearingNetwork.Result result) {
        Transfer transfer = pending(0);
        when(network.reconcile(transfer)).thenReturn(Mono.just(result));
        when(transfers.settle(transfer, result == ClearingNetwork.Result.ACEPTADA)).thenReturn(Mono.empty());
        StepVerifier.create(dispatcher.tick()).verifyComplete();
        verify(ledger).claim(transfer.id(), NOW, NOW.plusSeconds(45));
        verify(transfers).settle(transfer, result == ClearingNetwork.Result.ACEPTADA);
        verify(ledger, never()).retryLater(any(), any());
    }

    @Test
    void anotherWorkersLeasePreventsNetworkCall() {
        Transfer transfer = transfer(ACCOUNTS.get(0), 250_000);
        when(ledger.pending(NOW, NOW.minus(Duration.ofDays(7)), 8)).thenReturn(Flux.just(transfer));
        when(ledger.claim(transfer.id(), NOW, NOW.plusSeconds(45))).thenReturn(Mono.just(false));
        StepVerifier.create(dispatcher.tick()).verifyComplete();
        verifyNoInteractions(network, transfers);
    }

    @Test
    void receivedOrderRemainsPendingInsteadOfBeingRejected() {
        Transfer transfer = pending(0);
        when(network.reconcile(transfer)).thenReturn(Mono.just(ClearingNetwork.Result.RECIBIDA));
        when(ledger.retryLater(eq(transfer.id()), any())).thenReturn(Mono.empty());
        StepVerifier.create(dispatcher.tick()).verifyComplete();
        verifyNoInteractions(transfers);
        verify(ledger).retryLater(eq(transfer.id()), any());
    }

    @ParameterizedTest
    @CsvSource({"0,6,9", "1,11,14", "5,161,164", "6,301,304", "20,301,304"})
    void unavailableNetworkUsesBoundedBackoffWithJitter(int attempts, long minSeconds, long maxSeconds) {
        Transfer transfer = pending(attempts);
        when(network.reconcile(transfer)).thenReturn(Mono.error(new ClearingNetwork.Unavailable("HTTP_503")));
        when(ledger.retryLater(eq(transfer.id()), any())).thenReturn(Mono.empty());
        StepVerifier.create(dispatcher.tick()).verifyComplete();
        ArgumentCaptor<Instant> next = ArgumentCaptor.forClass(Instant.class);
        verify(ledger).retryLater(eq(transfer.id()), next.capture());
        assertThat(next.getValue()).isBetween(NOW.plusSeconds(minSeconds), NOW.plusSeconds(maxSeconds));
        verifyNoInteractions(transfers);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-11-08T05:00:00Z", "2026-11-08T06:59:59Z"})
    void sundayMaintenanceMakesNoDatabaseOrNetworkCalls(String instant) {
        dispatcher = new DispatchTransfers(ledger, network, transfers, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
        StepVerifier.create(dispatcher.tick()).verifyComplete();
        verifyNoInteractions(ledger, network, transfers);
    }

    @Test
    void sundayAtTwoAmResumesEligibleWork() {
        Instant now = Instant.parse("2026-11-08T07:00:00Z");
        dispatcher = new DispatchTransfers(ledger, network, transfers, Clock.fixed(now, ZoneOffset.UTC));
        when(ledger.pending(now, now.minus(Duration.ofDays(7)), 8)).thenReturn(Flux.empty());
        StepVerifier.create(dispatcher.tick()).verifyComplete();
        verify(ledger).pending(now, now.minus(Duration.ofDays(7)), 8);
    }

    @Test
    void unexpectedFailureIsExplicitAndDoesNotLeakSensitiveMessage() {
        Transfer transfer = pending(0);
        when(network.reconcile(transfer)).thenReturn(Mono.error(new IllegalArgumentException("CC 1037654321")));
        StepVerifier.create(dispatcher.tick()).expectErrorSatisfies(error -> {
            assertThat(error).isInstanceOf(IllegalStateException.class);
            assertThat(error.getMessage()).contains("IllegalArgumentException").doesNotContain("1037654321");
        }).verify();
        verifyNoInteractions(transfers);
    }

    @Test
    void processesAtMostFourCallsInParallel() {
        List<Transfer> batch = java.util.stream.IntStream.range(0, 8)
                .mapToObj(i -> transfer(ACCOUNTS.get(0), 1000)).toList();
        when(ledger.pending(NOW, NOW.minus(Duration.ofDays(7)), 8)).thenReturn(Flux.fromIterable(batch));
        when(ledger.claim(any(), eq(NOW), eq(NOW.plusSeconds(45)))).thenReturn(Mono.just(true));
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        when(network.reconcile(any())).thenAnswer(call -> Mono.defer(() -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            return Mono.delay(Duration.ofSeconds(1)).map(tick -> {
                active.decrementAndGet();
                return ClearingNetwork.Result.ACEPTADA;
            });
        }));
        when(transfers.settle(any(), eq(true))).thenReturn(Mono.empty());
        StepVerifier.withVirtualTime(dispatcher::tick).thenAwait(Duration.ofSeconds(2)).verifyComplete();
        assertThat(peak).hasValue(4);
        assertThat(active).hasValue(0);
        verify(transfers, times(8)).settle(any(), eq(true));
    }

    private Transfer pending(int attempts) {
        Transfer transfer = transfer(ACCOUNTS.get(0), 250_000, Transfer.State.EN_PROCESO, attempts);
        when(ledger.pending(NOW, NOW.minus(Duration.ofDays(7)), 8)).thenReturn(Flux.just(transfer));
        when(ledger.claim(transfer.id(), NOW, NOW.plusSeconds(45))).thenReturn(Mono.just(true));
        return transfer;
    }
}
