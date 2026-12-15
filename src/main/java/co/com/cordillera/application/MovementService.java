package co.com.cordillera.application;

import co.com.cordillera.application.port.BankLedger;
import co.com.cordillera.application.port.PageCursors;
import co.com.cordillera.application.port.PageCursors.Cursor;
import co.com.cordillera.domain.BusinessException;
import co.com.cordillera.domain.Movement;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

public final class MovementService {
    public record Page(List<Movement> movements, String nextCursor) { }
    private final BankLedger ledger;
    private final PageCursors cursors;
    private final Clock clock;

    public MovementService(BankLedger ledger, PageCursors cursors, Clock clock) {
        this.ledger = ledger;
        this.cursors = cursors;
        this.clock = clock;
    }

    public Mono<Page> list(String document, String account, LocalDate from, LocalDate to,
                           Integer size, String token) {
        return ledger.ownedAccount(document, account)
                .switchIfEmpty(Mono.error(new BusinessException("CUENTA_AJENA", "La cuenta no pertenece al cliente.")))
                .flatMap(owned -> {
                    Cursor cursor = cursor(document, account, from, to, size, token);
                    return ledger.movements(account, cursor.from(), cursor.until(), cursor.beforeTime(),
                                    cursor.beforeId(), cursor.size() + 1)
                            .collectList().map(rows -> {
                                boolean more = rows.size() > cursor.size();
                                List<Movement> page = List.copyOf(rows.subList(0, Math.min(rows.size(), cursor.size())));
                                String next = null;
                                if (more) {
                                    Movement last = page.get(page.size() - 1);
                                    next = cursors.encode(new Cursor(cursor.scope(), cursor.from(), cursor.until(),
                                            last.occurredAt(), last.id(), cursor.size(), cursor.expiresAt()));
                                }
                                return new Page(page, next);
                            });
                });
    }

    private Cursor cursor(String document, String account, LocalDate from, LocalDate to, Integer size, String token) {
        String scope = cursors.scope(document, account);
        Instant now = clock.instant();
        if (token != null) {
            if (from != null || to != null || size != null) {
                throw invalid("Use el cursor sin otros filtros.");
            }
            Cursor cursor = cursors.decode(token);
            if (!scope.equals(cursor.scope()) || !cursor.expiresAt().isAfter(now)) {
                throw invalid("El cursor no es valido o ha expirado.");
            }
            return cursor;
        }
        LocalDate today = LocalDate.ofInstant(now, TransferService.BANK_ZONE);
        LocalDate start = from == null ? today.minusDays(30) : from;
        LocalDate end = to == null ? today : to;
        int pageSize = size == null ? 50 : size;
        if (start.isBefore(today.minusMonths(13)) || end.isAfter(today) || end.isBefore(start)
                || ChronoUnit.DAYS.between(start, end) > 30 || pageSize < 1 || pageSize > 200) {
            throw invalid("Use un rango de hasta 31 dias dentro de los ultimos 13 meses y tamano entre 1 y 200.");
        }
        Instant until = end.plusDays(1).atStartOfDay(TransferService.BANK_ZONE).toInstant();
        if (until.isAfter(now)) {
            until = now;
        }
        return new Cursor(scope, start.atStartOfDay(TransferService.BANK_ZONE).toInstant(), until,
                until, Long.MAX_VALUE, pageSize, now.plus(Duration.ofMinutes(15)));
    }

    private static BusinessException invalid(String message) {
        return new BusinessException("VALIDACION", message);
    }
}
