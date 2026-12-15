package co.com.cordillera.infrastructure.security;

import co.com.cordillera.application.port.PageCursors.Cursor;
import co.com.cordillera.domain.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static co.com.cordillera.support.TestData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SignedPageCursorsTest {
    private final SignedPageCursors cursors = new SignedPageCursors("unit-test-signing-value-".repeat(2), json());

    @Test
    void roundTripKeepsPaginationButContainsNoSensitiveIdentity() {
        Cursor cursor = new Cursor(cursors.scope(LAURA, ACCOUNTS.get(0).number()),
                NOW.minusSeconds(3600), NOW, NOW.minusSeconds(10), 8, 50, NOW.plusSeconds(900));
        String token = cursors.encode(cursor);
        assertThat(cursors.decode(token)).isEqualTo(cursor);
        String payload = new String(Base64.getUrlDecoder().decode(token.split("\\.")[0]), StandardCharsets.UTF_8);
        assertThat(payload).doesNotContain(LAURA, ACCOUNTS.get(0).number(), "1037654321");
    }

    @Test
    void changingPayloadWithoutSignatureIsRejected() {
        Cursor cursor = new Cursor(cursors.scope(LAURA, ACCOUNTS.get(0).number()),
                NOW.minusSeconds(3600), NOW, NOW, 8, 50, NOW.plusSeconds(900));
        String[] parts = cursors.encode(cursor).split("\\.");
        String changed = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"size\":200}".getBytes(StandardCharsets.UTF_8)) + "." + parts[1];
        invalid(changed);
    }

    @Test
    void signatureFromAnotherSecretIsRejected() {
        SignedPageCursors other = new SignedPageCursors("different-test-value-".repeat(2), json());
        Cursor cursor = new Cursor(cursors.scope(LAURA, ACCOUNTS.get(0).number()),
                NOW.minusSeconds(3600), NOW, NOW, 8, 50, NOW.plusSeconds(900));
        assertThatThrownBy(() -> other.decode(cursors.encode(cursor))).isInstanceOf(BusinessException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "no-signature", "a.b.c", ".", "%%.%%", "e30.%%", "e30."})
    void malformedAndOversizedTokensAreRejected(String token) {
        invalid(token);
    }

    @Test
    void oversizedTokenIsRejectedBeforeDecoding() {
        invalid("a".repeat(2049));
    }

    @Test
    void signatureScopeSeparatesAccountsAndCustomers() {
        assertThat(cursors.scope(LAURA, ACCOUNTS.get(0).number()))
                .isNotEqualTo(cursors.scope(LAURA, ACCOUNTS.get(1).number()))
                .isNotEqualTo(cursors.scope(COMPANY, ACCOUNTS.get(0).number()));
    }

    @Test
    void shortSigningConfigurationFailsClosed() {
        assertThatThrownBy(() -> new SignedPageCursors("too-short", json())).isInstanceOf(IllegalArgumentException.class);
    }

    private void invalid(String token) {
        assertThatThrownBy(() -> cursors.decode(token)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.code()).isEqualTo("VALIDACION"));
    }
}
