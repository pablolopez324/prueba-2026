package co.com.cordillera.infrastructure.config;

import co.com.cordillera.application.TransferService;
import co.com.cordillera.application.MovementService;
import co.com.cordillera.application.port.TransferLedger;
import co.com.cordillera.application.port.MovementQueries;
import co.com.cordillera.application.port.OrderFingerprint;
import co.com.cordillera.application.port.PageCursors;
import co.com.cordillera.application.port.UnitOfWork;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.ReactiveTransactionManager;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;

import java.time.Clock;

@Configuration
@Profile("!simulator")
public class BankConfiguration {
    @Bean
    Clock bankClock() {
        return Clock.systemUTC();
    }

    @Bean
    UnitOfWork unitOfWork(ReactiveTransactionManager manager) {
        TransactionalOperator operator = TransactionalOperator.create(manager);
        return new UnitOfWork() {
            @Override
            public <T> Mono<T> transactional(Mono<T> work) {
                return operator.transactional(work);
            }
        };
    }

    @Bean
    TransferService transferService(TransferLedger ledger, UnitOfWork work, OrderFingerprint fingerprint, Clock clock) {
        return new TransferService(ledger, work, fingerprint, clock);
    }

    @Bean
    MovementService movementService(MovementQueries ledger, PageCursors cursors, Clock clock) {
        return new MovementService(ledger, cursors, clock);
    }
}
