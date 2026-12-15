package co.com.cordillera.application.port;

import reactor.core.publisher.Mono;

public interface UnitOfWork {
    <T> Mono<T> transactional(Mono<T> work);
}
