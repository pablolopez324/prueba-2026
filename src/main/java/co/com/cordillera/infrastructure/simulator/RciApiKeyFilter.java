package co.com.cordillera.infrastructure.simulator;

import co.com.cordillera.domain.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Component
@Profile("simulator")
public final class RciApiKeyFilter implements WebFilter {
    private final byte[] key;

    public RciApiKeyFilter(@Value("${rci.api-key}") String key) {
        if (key.length() < 32) {
            throw new IllegalArgumentException("RCI_API_KEY debe tener al menos 32 caracteres aleatorios.");
        }
        this.key = key.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String supplied = exchange.getRequest().getHeaders().getFirst("X-Api-Key");
        if (supplied == null || !MessageDigest.isEqual(key, supplied.getBytes(StandardCharsets.UTF_8))) {
            return Mono.error(new BusinessException("NO_AUTORIZADO", "Credenciales no validas."));
        }
        return chain.filter(exchange);
    }
}
