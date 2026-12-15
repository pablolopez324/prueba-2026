package co.com.cordillera.infrastructure.security;

import co.com.cordillera.application.port.PageCursors;
import co.com.cordillera.domain.BusinessException;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

@Component
@Order(-10)
@Profile("!simulator")
public final class ClientAdmissionFilter implements WebFilter {
    private final ConcurrentHashMap<String, Window> clients = new ConcurrentHashMap<>();
    private final Semaphore capacity = new Semaphore(128);
    private final PageCursors digests;
    private final Clock clock;

    public ClientAdmissionFilter(PageCursors digests, Clock clock) {
        this.digests = digests;
        this.clock = clock;
    }

    private static final class Window {
        private volatile long minute;
        private int requests;
        private final Semaphore active = new Semaphore(4);

        private Window(long minute) {
            this.minute = minute;
        }

        private synchronized boolean admit(long currentMinute) {
            if (minute != currentMinute) {
                minute = currentMinute;
                requests = 0;
            }
            return ++requests <= 120;
        }
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        exchange.getResponse().getHeaders().setCacheControl("no-store");
        exchange.getResponse().getHeaders().set("X-Content-Type-Options", "nosniff");
        if (!exchange.getRequest().getPath().value().startsWith("/v1/")) {
            return chain.filter(exchange);
        }
        return Mono.defer(() -> {
            String document = exchange.getRequest().getHeaders().getFirst("X-Cliente-Documento");
            if (document == null || !document.matches("(CC \\d{5,15}|NIT \\d{5,15}-\\d)")) {
                return Mono.error(new BusinessException("VALIDACION", "Se requiere un documento de cliente valido."));
            }
            if ("POST".equals(exchange.getRequest().getMethod().name())) {
                String key = exchange.getRequest().getHeaders().getFirst("Idempotency-Key");
                if (key == null || !key.matches("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")) {
                    return Mono.error(new BusinessException("VALIDACION", "Se requiere Idempotency-Key UUID valido."));
                }
            }
            long minute = clock.millis() / 60_000;
            String digest = digests.scope(document, "admission");
            if (clients.size() >= 10_000) {
                clients.entrySet().removeIf(entry -> entry.getValue().minute < minute - 1
                        && entry.getValue().active.availablePermits() == 4);
                if (!clients.containsKey(digest) && clients.size() >= 10_000) {
                    return rejected();
                }
            }
            Window window = clients.computeIfAbsent(digest, key -> new Window(minute));
            if (!window.admit(minute) || !window.active.tryAcquire()) {
                return rejected();
            }
            if (!capacity.tryAcquire()) {
                window.active.release();
                return rejected();
            }
            return chain.filter(exchange).doFinally(signal -> {
                capacity.release();
                window.active.release();
            });
        });
    }

    private static Mono<Void> rejected() {
        return Mono.error(new BusinessException("DEMASIADAS_SOLICITUDES",
                "Se alcanzo el limite de solicitudes. Intente mas tarde."));
    }
}
