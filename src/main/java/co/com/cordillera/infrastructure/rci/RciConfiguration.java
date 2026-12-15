package co.com.cordillera.infrastructure.rci;

import co.com.cordillera.application.DispatchTransfers;
import co.com.cordillera.application.TransferService;
import co.com.cordillera.application.port.TransferQueue;
import co.com.cordillera.application.port.ClearingNetwork;
import io.netty.channel.ChannelOption;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Clock;
import java.time.Duration;

@Configuration
@Profile("!simulator")
public class RciConfiguration {
    @Bean(destroyMethod = "dispose")
    ConnectionProvider rciConnections() {
        return ConnectionProvider.builder("rci").maxConnections(4).pendingAcquireMaxCount(8)
                .pendingAcquireTimeout(Duration.ofSeconds(2)).build();
    }

    @Bean
    WebClient clearingHttpClient(ConnectionProvider rciConnections,
                           @Value("${rci.url}") String url,
                           @Value("${rci.api-key}") String apiKey,
                           @Value("${rci.key-store}") String keyStorePath,
                           @Value("${rci.trust-store}") String trustStorePath,
                           @Value("${rci.store-password}") String password) throws Exception {
        if (!url.startsWith("https://") || apiKey.length() < 32) {
            throw new IllegalArgumentException("La RCI requiere HTTPS y una API key de al menos 32 caracteres.");
        }
        KeyStore keys = load(keyStorePath, password);
        KeyStore trust = load(trustStorePath, password);
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keys, password.toCharArray());
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        SslContext ssl = SslContextBuilder.forClient().keyManager(kmf).trustManager(tmf).build();
        HttpClient client = HttpClient.create(rciConnections)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2000)
                .responseTimeout(Duration.ofSeconds(10))
                .secure(spec -> spec.sslContext(ssl).handshakeTimeout(Duration.ofSeconds(3))
                        .handlerConfigurator(handler -> {
                            var parameters = handler.engine().getSSLParameters();
                            parameters.setEndpointIdentificationAlgorithm("HTTPS");
                            handler.engine().setSSLParameters(parameters);
                        }));
        return WebClient.builder().baseUrl(url).defaultHeader("X-Api-Key", apiKey)
                .codecs(config -> config.defaultCodecs().maxInMemorySize(16 * 1024))
                .clientConnector(new ReactorClientHttpConnector(client)).build();
    }

    private static KeyStore load(String path, String password) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream stream = Files.newInputStream(Path.of(path))) {
            store.load(stream, password.toCharArray());
        }
        return store;
    }

    @Bean
    DispatchTransfers dispatcher(TransferQueue ledger, ClearingNetwork network, TransferService transfers, Clock clock) {
        return new DispatchTransfers(ledger, network, transfers, clock);
    }
}
