package co.com.cordillera.infrastructure.security;

import co.com.cordillera.application.port.PageCursors;
import co.com.cordillera.domain.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;

@Component
@Profile("!simulator")
public final class SignedPageCursors implements PageCursors {
    private final byte[] secret;
    private final ObjectMapper json;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    public SignedPageCursors(@Value("${bank.cursor-secret}") String secret, ObjectMapper json) {
        if (secret.length() < 32) {
            throw new IllegalArgumentException("CURSOR_SECRET debe tener al menos 32 caracteres aleatorios.");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.json = json;
    }

    @Override
    public String scope(String document, String account) {
        return ENCODER.encodeToString(sign((document + "|" + account).getBytes(StandardCharsets.UTF_8)));
    }

    @Override
    public String encode(Cursor cursor) {
        try {
            byte[] body = json.writeValueAsBytes(cursor);
            return ENCODER.encodeToString(body) + "." + ENCODER.encodeToString(sign(body));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("No se pudo crear el cursor.", e);
        }
    }

    @Override
    public Cursor decode(String token) {
        if (token.length() > 2048) {
            throw invalid();
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 2) {
            throw invalid();
        }
        try {
            byte[] body = DECODER.decode(parts[0]);
            if (!MessageDigest.isEqual(sign(body), DECODER.decode(parts[1]))) {
                throw invalid();
            }
            return json.readValue(body, Cursor.class);
        } catch (IllegalArgumentException | java.io.IOException e) {
            throw invalid();
        }
    }

    private byte[] sign(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC no disponible.", e);
        }
    }

    private static BusinessException invalid() {
        return new BusinessException("VALIDACION", "Cursor no valido.");
    }
}
