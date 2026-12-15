package co.com.cordillera.infrastructure.rci;

import co.com.cordillera.application.DispatchTransfers;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
@Profile("!simulator")
public final class TransferWorker {
    private final DispatchTransfers dispatcher;

    public TransferWorker(DispatchTransfers dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Scheduled(fixedDelayString = "${rci.worker-delay-ms}")
    public Mono<Void> sendPending() {
        return Mono.defer(dispatcher::tick);
    }
}
