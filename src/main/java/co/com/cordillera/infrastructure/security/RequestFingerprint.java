package co.com.cordillera.infrastructure.security;

import co.com.cordillera.application.port.OrderFingerprint;
import co.com.cordillera.domain.TransferOrder;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Component
@Profile("!simulator")
public final class RequestFingerprint implements OrderFingerprint {
    @Override
    public String hash(TransferOrder order) {
        String canonical = String.join("\n", order.sourceAccount(), order.destinationBank(),
                order.destinationAccount(), order.destinationDocument(), Long.toString(order.amount()),
                order.description());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 no disponible.", e);
        }
    }
}
