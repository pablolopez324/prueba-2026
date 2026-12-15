package co.com.cordillera.application;

import co.com.cordillera.application.port.MovementQueries;
import co.com.cordillera.application.port.PageCursors.Cursor;
import co.com.cordillera.domain.BusinessException;
import co.com.cordillera.domain.Movement;
import co.com.cordillera.infrastructure.security.SignedPageCursors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import static co.com.cordillera.support.TestData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MovementServiceTest {
    @Mock MovementQueries ledger;
    private SignedPageCursors cursors;
    private MovementService service;
    private static final String ACCOUNT = ACCOUNTS.get(0).number();

    @BeforeEach
    void setUp() {
        cursors = new SignedPageCursors("unit-test-signing-value-".repeat(2), json());
        service = new MovementService(ledger, cursors, CLOCK);
    }

    @Test
    void defaultWindowEndsAtNowAndExcludesExactUpperBoundary() {
        ownAccount();
        rows(List.of());
        StepVerifier.create(service.list(LAURA, ACCOUNT, null, null, null, null))
                .assertNext(page -> {
                    assertThat(page.movements()).isEmpty();
                    assertThat(page.nextCursor()).isNull();
                }).verifyComplete();
        verify(ledger).movements(ACCOUNT, Instant.parse("2026-10-06T05:00:00Z"), NOW, Long.MIN_VALUE, 51);
    }

    @Test
    void returnsOnlyPageAndPreservesTieBreakingIdInContinuation() {
        ownAccount();
        Instant time = Instant.parse("2026-11-03T12:01:19Z");
        List<Movement> data = List.of(
                new Movement(9, time, "RECAUDO", 64_900, "PSE8812004421"),
                new Movement(8, time, "RECAUDO", 152_300, "PSE8812004418"),
                new Movement(7, time, "RECAUDO", 87_400, "PSE8812004417"));
        rows(data);
        StepVerifier.create(service.list(LAURA, ACCOUNT, LocalDate.of(2026, 11, 1),
                        LocalDate.of(2026, 11, 3), 2, null))
                .assertNext(page -> {
                    assertThat(page.movements()).containsExactly(data.get(0), data.get(1));
                    Cursor cursor = cursors.decode(page.nextCursor());
                    assertThat(cursor.beforeTime()).isEqualTo(time);
                    assertThat(cursor.beforeId()).isEqualTo(8);
                    assertThat(cursor.until()).isEqualTo(Instant.parse("2026-11-04T05:00:00Z"));
                    assertThat(cursor.expiresAt()).isEqualTo(NOW.plusSeconds(900));
                    assertThat(cursor.scope()).isEqualTo(cursors.scope(LAURA, ACCOUNT));
                }).verifyComplete();
        verify(ledger).movements(ACCOUNT, Instant.parse("2026-11-01T05:00:00Z"),
                Instant.parse("2026-11-04T05:00:00Z"), Long.MIN_VALUE, 3);
    }

    @Test
    void continuesWithOriginalWindowRatherThanNewDefaults() {
        ownAccount();
        rows(List.of(new Movement(7, NOW.minusSeconds(30), "GMF", -1000, REFERENCE)));
        Cursor original = new Cursor(cursors.scope(LAURA, ACCOUNT), NOW.minusSeconds(3600),
                NOW.minusSeconds(10), NOW.minusSeconds(20), 8, 2, NOW.plusSeconds(60));
        StepVerifier.create(service.list(LAURA, ACCOUNT, null, null, null, cursors.encode(original)))
                .assertNext(page -> {
                    assertThat(page.movements()).hasSize(1);
                    assertThat(page.nextCursor()).isNull();
                }).verifyComplete();
        verify(ledger).movements(ACCOUNT, original.from(), original.beforeTime(), 8, 3);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 200})
    void acceptsPageSizeBoundaries(int size) {
        ownAccount();
        rows(List.of());
        StepVerifier.create(service.list(LAURA, ACCOUNT, LocalDate.of(2025, 10, 5),
                        LocalDate.of(2025, 11, 4), size, null)).expectNextCount(1).verifyComplete();
        verify(ledger).movements(eq(ACCOUNT), any(), any(), eq(Long.MIN_VALUE), eq(size + 1));
    }

    static Stream<Arguments> invalidRanges() {
        return Stream.of(
                Arguments.of(LocalDate.of(2025, 10, 4), LocalDate.of(2025, 10, 5)),
                Arguments.of(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 6)),
                Arguments.of(LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 2)),
                Arguments.of(LocalDate.of(2026, 10, 5), LocalDate.of(2026, 11, 5)));
    }

    @ParameterizedTest
    @MethodSource("invalidRanges")
    void rejectsOldFutureReversedOrOversizedRanges(LocalDate start, LocalDate end) {
        ownAccount();
        invalid(service.list(LAURA, ACCOUNT, start, end, 50, null));
        verify(ledger, never()).movements(anyString(), any(), any(), anyLong(), anyInt());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 201, Integer.MAX_VALUE})
    void rejectsOutOfRangePageSize(int size) {
        ownAccount();
        invalid(service.list(LAURA, ACCOUNT, null, null, size, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"desde", "hasta", "tamano"})
    void cursorCannotBeCombinedWithFilters(String filter) {
        ownAccount();
        String token = cursors.encode(validCursor());
        invalid(service.list(LAURA, ACCOUNT,
                filter.equals("desde") ? LocalDate.of(2026, 11, 1) : null,
                filter.equals("hasta") ? LocalDate.of(2026, 11, 3) : null,
                filter.equals("tamano") ? 2 : null, token));
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0})
    void rejectsExpiredCursorIncludingExactExpiration(long offset) {
        ownAccount();
        Cursor c = validCursor();
        Cursor expired = new Cursor(c.scope(), c.from(), c.until(), c.beforeTime(), c.beforeId(), c.size(),
                NOW.plusSeconds(offset));
        invalid(service.list(LAURA, ACCOUNT, null, null, null, cursors.encode(expired)));
    }

    @Test
    void rejectsCursorFromAnotherAccountOrIdentity() {
        ownAccount();
        Cursor c = validCursor();
        for (String scope : List.of(cursors.scope(LAURA, ACCOUNTS.get(1).number()),
                cursors.scope(COMPANY, ACCOUNT))) {
            Cursor other = new Cursor(scope, c.from(), c.until(), c.beforeTime(), c.beforeId(), c.size(), c.expiresAt());
            invalid(service.list(LAURA, ACCOUNT, null, null, null, cursors.encode(other)));
        }
        verify(ledger, never()).movements(anyString(), any(), any(), anyLong(), anyInt());
    }

    @Test
    void ownershipIsCheckedBeforeDecodingClientCursor() {
        when(ledger.ownedAccount(LAURA, ACCOUNT)).thenReturn(Mono.empty());
        StepVerifier.create(service.list(LAURA, ACCOUNT, null, null, null, "malformed"))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOfSatisfying(BusinessException.class,
                        business -> assertThat(business.code()).isEqualTo("CUENTA_AJENA"))).verify();
        verify(ledger, never()).movements(anyString(), any(), any(), anyLong(), anyInt());
    }

    @Test
    void queryFailureIsNotReturnedAsEmptyHistory() {
        ownAccount();
        when(ledger.movements(anyString(), any(), any(), anyLong(), anyInt()))
                .thenReturn(Flux.error(new IllegalStateException("database unavailable")));
        StepVerifier.create(service.list(LAURA, ACCOUNT, null, null, null, null))
                .expectErrorMessage("database unavailable").verify();
    }

    private Cursor validCursor() {
        return new Cursor(cursors.scope(LAURA, ACCOUNT), NOW.minusSeconds(3600), NOW,
                NOW.minusSeconds(10), 8, 2, NOW.plusSeconds(60));
    }

    private void ownAccount() {
        when(ledger.ownedAccount(LAURA, ACCOUNT)).thenReturn(Mono.just(ACCOUNTS.get(0)));
    }

    private void rows(List<Movement> rows) {
        when(ledger.movements(anyString(), any(), any(), anyLong(), anyInt())).thenReturn(Flux.fromIterable(rows));
    }

    private static void invalid(Mono<?> work) {
        StepVerifier.create(work).expectErrorSatisfies(error -> assertThat(error)
                .isInstanceOfSatisfying(BusinessException.class, business -> assertThat(business.code()).isEqualTo("VALIDACION")))
                .verify();
    }
}
