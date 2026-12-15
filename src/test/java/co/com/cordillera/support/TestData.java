package co.com.cordillera.support;

import co.com.cordillera.application.port.UnitOfWork;
import co.com.cordillera.domain.Account;
import co.com.cordillera.domain.Transfer;
import co.com.cordillera.domain.TransferOrder;
import co.com.cordillera.infrastructure.security.RequestFingerprint;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

public final class TestData {
    public static final Instant NOW = Instant.parse("2026-11-05T15:00:00Z");
    public static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    public static final String LAURA = "CC 1037654321";
    public static final String COMPANY = "NIT 900123456-7";
    public static final String REFERENCE = "CRD0000000000001";
    public static final List<Account> ACCOUNTS = List.of(
            new Account("10020003344", LAURA, "AHORROS_PERSONA", 1_000_000, 0, false, "ACTIVA"),
            new Account("10020005871", LAURA, "AHORROS_PERSONA", 3_250_000, 0, true, "ACTIVA"),
            new Account("10020007712", "CC 71234987", "CORRIENTE_PERSONA", 5_000_000, 4_200_000, false, "ACTIVA"),
            new Account("10020009105", "CC 43876210", "AHORROS_PERSONA", 12_400_000, 0, true, "ACTIVA"),
            new Account("10020011236", "CC 98543120", "AHORROS_PERSONA", 800_000, 0, false, "BLOQUEADA"),
            new Account("20050000418", COMPANY, "RECAUDO_EMPRESA", 1_845_000_000, 0, false, "ACTIVA"),
            new Account("20050000733", "NIT 811045678-2", "RECAUDO_EMPRESA", 312_500_000, 15_000_000, false, "ACTIVA"),
            new Account("20050001290", "NIT 901567890-1", "CORRIENTE_EMPRESA", 48_700_000, 0, false, "ACTIVA"));

    private TestData() { }

    public static TransferOrder order(String source, long amount) {
        return new TransferOrder(source, "0051", "4410098877", "CC 52998123", amount, "Arriendo noviembre");
    }

    public static Transfer transfer(Account account, long amount) {
        return transfer(account, amount, Transfer.State.EN_PROCESO, 0);
    }

    public static Transfer transfer(Account account, long amount, Transfer.State state, int attempts) {
        TransferOrder order = order(account.number(), amount);
        return new Transfer(UUID.randomUUID(), account.document(), UUID.randomUUID(),
                new RequestFingerprint().hash(order), REFERENCE, order, account.tax(amount), state,
                state == Transfer.State.RECHAZADA ? "RECHAZADA_POR_RCI" : null,
                NOW, LocalDate.of(2026, 11, 5), attempts);
    }

    public static UnitOfWork directUnitOfWork() {
        return new UnitOfWork() {
            @Override
            public <T> Mono<T> transactional(Mono<T> work) {
                return work;
            }
        };
    }

    public static ObjectMapper json() {
        return JsonMapper.builder().findAndAddModules()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .serializationInclusion(JsonInclude.Include.NON_NULL)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();
    }
}
