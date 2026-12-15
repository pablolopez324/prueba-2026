package co.com.cordillera.infrastructure.persistence;

import co.com.cordillera.application.port.BankLedger;
import co.com.cordillera.domain.Account;
import co.com.cordillera.domain.Movement;
import co.com.cordillera.domain.Transfer;
import co.com.cordillera.domain.TransferOrder;
import io.r2dbc.spi.Row;
import org.springframework.context.annotation.Profile;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

@Repository
@Profile("!simulator")
public class R2dbcBankLedger implements BankLedger {
    private final DatabaseClient db;

    public R2dbcBankLedger(DatabaseClient db) {
        this.db = db;
    }

    @Override
    public Flux<Account> lockCustomerAccounts(String document) {
        return db.sql("SELECT * FROM accounts WHERE document=:doc ORDER BY number FOR UPDATE")
                .bind("doc", document).map((r, m) -> account(r)).all();
    }

    @Override
    public Mono<Account> ownedAccount(String document, String number) {
        return db.sql("SELECT * FROM accounts WHERE number=:number AND document=:doc")
                .bind("number", number).bind("doc", document).map((r, m) -> account(r)).one();
    }

    @Override
    public Mono<Transfer> byIdempotency(String document, UUID key) {
        return db.sql("SELECT * FROM transfers WHERE client_document=:doc AND idempotency_key=:key")
                .bind("doc", document).bind("key", key).map((r, m) -> transfer(r)).one();
    }

    @Override
    public Mono<Transfer> transfer(UUID id) {
        return db.sql("SELECT * FROM transfers WHERE id=:id").bind("id", id)
                .map((r, m) -> transfer(r)).one();
    }

    @Override
    public Mono<Long> dailyTotal(String document, LocalDate date, Instant start, Instant end) {
        return db.sql("""
                SELECT CAST(
                  (SELECT COALESCE(SUM(amount),0) FROM transfers
                   WHERE client_document=:doc AND business_date=:day AND status <> 'RECHAZADA')
                  + (SELECT COALESCE(-SUM(m.amount),0) FROM movements m
                     JOIN accounts a ON a.number=m.account_number
                     WHERE a.document=:doc AND m.type='TRANSFERENCIA_ENVIADA'
                     AND m.occurred_at>=:start AND m.occurred_at<:end
                     AND NOT EXISTS (SELECT 1 FROM transfers t WHERE t.reference=m.reference)) AS BIGINT) AS total
                """).bind("doc", document).bind("day", date)
                .bind("start", utc(start)).bind("end", utc(end))
                .map((r, m) -> r.get("total", Long.class)).one();
    }

    @Override
    public Mono<String> nextReference() {
        return db.sql("SELECT NEXT VALUE FOR rci_reference AS n")
                .map((r, m) -> "CRD%013d".formatted(r.get("n", Long.class))).one();
    }

    @Override
    public Mono<Void> insertTransfer(Transfer t) {
        return requireOne(db.sql("""
                INSERT INTO transfers(id,client_document,idempotency_key,request_hash,reference,
                source_account,destination_bank,destination_account,destination_document,description,
                amount,gmf,status,created_at,business_date,next_attempt,locked_until)
                VALUES(:id,:doc,:key,:hash,:ref,:source,:bank,:dest,:destdoc,:description,
                :amount,:gmf,'EN_PROCESO',:created,:day,:created,:created)
                """).bind("id", t.id()).bind("doc", t.clientDocument()).bind("key", t.idempotencyKey())
                .bind("hash", t.requestHash()).bind("ref", t.reference()).bind("source", t.order().sourceAccount())
                .bind("bank", t.order().destinationBank()).bind("dest", t.order().destinationAccount())
                .bind("destdoc", t.order().destinationDocument()).bind("description", t.order().description())
                .bind("amount", t.order().amount()).bind("gmf", t.gmf()).bind("created", utc(t.createdAt()))
                .bind("day", t.businessDate()).fetch().rowsUpdated(), "insertar transferencia");
    }

    @Override
    public Mono<Void> adjustBalance(String account, long delta) {
        return requireOne(db.sql("UPDATE accounts SET balance=balance+:delta WHERE number=:account")
                .bind("delta", delta).bind("account", account).fetch().rowsUpdated(), "actualizar saldo");
    }

    @Override
    public Mono<Void> addMovement(String account, Instant time, String type, long amount, String reference) {
        return requireOne(db.sql("""
                INSERT INTO movements(account_number,occurred_at,type,amount,reference)
                VALUES(:account,:time,:type,:amount,:ref)
                """).bind("account", account).bind("time", utc(time)).bind("type", type)
                .bind("amount", amount).bind("ref", reference).fetch().rowsUpdated(), "insertar movimiento");
    }

    @Override
    public Mono<Void> finish(UUID id, Transfer.State state, String reason) {
        DatabaseClient.GenericExecuteSpec query = db.sql("""
                UPDATE transfers SET status=:state,rejection_reason=:reason
                WHERE id=:id AND status='EN_PROCESO'
                """).bind("state", state.name()).bind("id", id);
        return requireOne((reason == null ? query.bindNull("reason", String.class) : query.bind("reason", reason))
                .fetch().rowsUpdated(), "finalizar transferencia");
    }

    @Override
    public Flux<Movement> movements(String account, Instant from, Instant beforeTime,
                                    long beforeId, int limit) {
        return db.sql("""
                SELECT id,occurred_at,type,amount,reference FROM movements
                WHERE account_number=:account AND occurred_at>=:start
                  AND occurred_at<=:before AND (occurred_at,id)<(:before,:id)
                ORDER BY account_number,occurred_at DESC,id DESC LIMIT :limit
                """).bind("account", account).bind("start", utc(from))
                .bind("before", utc(beforeTime)).bind("id", beforeId).bind("limit", limit)
                .map((r, m) -> new Movement(r.get("id", Long.class), instant(r, "occurred_at"),
                        r.get("type", String.class), r.get("amount", Long.class), r.get("reference", String.class)))
                .all();
    }

    @Override
    public Flux<Transfer> pending(Instant now, Instant oldest, int limit) {
        return db.sql("""
                SELECT * FROM transfers WHERE status='EN_PROCESO' AND next_attempt<=:now
                AND locked_until<=:now AND created_at>=:oldest ORDER BY next_attempt,id LIMIT :limit
                """).bind("now", utc(now)).bind("oldest", utc(oldest)).bind("limit", limit)
                .map((r, m) -> transfer(r)).all();
    }

    @Override
    public Mono<Boolean> claim(UUID id, Instant now, Instant until) {
        return db.sql("""
                UPDATE transfers SET locked_until=:until,attempts=attempts+1
                WHERE id=:id AND status='EN_PROCESO' AND locked_until<=:now AND next_attempt<=:now
                """).bind("until", utc(until)).bind("now", utc(now)).bind("id", id)
                .fetch().rowsUpdated().map(count -> count == 1);
    }

    @Override
    public Mono<Void> retryLater(UUID id, Instant nextAttempt) {
        return db.sql("UPDATE transfers SET next_attempt=:next,locked_until=:next WHERE id=:id AND status='EN_PROCESO'")
                .bind("next", utc(nextAttempt)).bind("id", id).fetch().rowsUpdated().then();
    }

    private static Account account(Row r) {
        return new Account(r.get("number", String.class), r.get("document", String.class),
                r.get("type", String.class), r.get("balance", Long.class), r.get("held", Long.class),
                Boolean.TRUE.equals(r.get("gmf_exempt", Boolean.class)), r.get("status", String.class));
    }

    private static Mono<Void> requireOne(Mono<Long> count, String operation) {
        return count.flatMap(rows -> rows == 1 ? Mono.empty()
                : Mono.error(new IllegalStateException("Se esperaba una fila al " + operation + ".")));
    }

    private static Transfer transfer(Row r) {
        return new Transfer(r.get("id", UUID.class), r.get("client_document", String.class),
                r.get("idempotency_key", UUID.class), r.get("request_hash", String.class),
                r.get("reference", String.class),
                new TransferOrder(r.get("source_account", String.class), r.get("destination_bank", String.class),
                        r.get("destination_account", String.class), r.get("destination_document", String.class),
                        r.get("amount", Long.class), r.get("description", String.class)),
                r.get("gmf", Long.class), Transfer.State.valueOf(r.get("status", String.class)),
                r.get("rejection_reason", String.class), instant(r, "created_at"),
                r.get("business_date", LocalDate.class), r.get("attempts", Integer.class));
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(Row row, String column) {
        return row.get(column, OffsetDateTime.class).toInstant();
    }
}
