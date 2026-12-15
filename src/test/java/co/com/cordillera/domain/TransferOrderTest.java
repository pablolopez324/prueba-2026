package co.com.cordillera.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransferOrderTest {
    static Stream<Arguments> validOrders() {
        return Stream.of(
                Arguments.of("12345678", "0051", "12345678", "CC 12345", 1L, ""),
                Arguments.of("12345678901234567890", "9999", "12345678901234567890",
                        "CC 123456789012345", Long.MAX_VALUE, "a".repeat(60)),
                Arguments.of("20050000418", "0051", "4410098877", "NIT 900123456-7", 250_000L, "Arriendo"));
    }

    static Stream<Arguments> invalidOrders() {
        return Stream.of(
                Arguments.of(null, "0051", "4410098877", "CC 52998123", 1L, ""),
                Arguments.of("1234567", "0051", "4410098877", "CC 52998123", 1L, ""),
                Arguments.of("a".repeat(11), "0051", "4410098877", "CC 52998123", 1L, ""),
                Arguments.of("1".repeat(21), "0051", "4410098877", "CC 52998123", 1L, ""),
                Arguments.of("10020003344", null, "4410098877", "CC 52998123", 1L, ""),
                Arguments.of("10020003344", "051", "4410098877", "CC 52998123", 1L, ""),
                Arguments.of("10020003344", "ABCD", "4410098877", "CC 52998123", 1L, ""),
                Arguments.of("10020003344", "0047", "4410098877", "CC 52998123", 1L, ""),
                Arguments.of("10020003344", "0051", null, "CC 52998123", 1L, ""),
                Arguments.of("10020003344", "0051", "1234567", "CC 52998123", 1L, ""),
                Arguments.of("10020003344", "0051", "1".repeat(21), "CC 52998123", 1L, ""),
                Arguments.of("10020003344", "0051", "4410098877", null, 1L, ""),
                Arguments.of("10020003344", "0051", "4410098877", "CC 1234", 1L, ""),
                Arguments.of("10020003344", "0051", "4410098877", "NIT 900123456", 1L, ""),
                Arguments.of("10020003344", "0051", "4410098877", "CC 52998123\n", 1L, ""),
                Arguments.of("10020003344", "0051", "4410098877", "CC 52998123", 0L, ""),
                Arguments.of("10020003344", "0051", "4410098877", "CC 52998123", -1L, ""),
                Arguments.of("10020003344", "0051", "4410098877", "CC 52998123", 1L, null),
                Arguments.of("10020003344", "0051", "4410098877", "CC 52998123", 1L, "a".repeat(61)));
    }

    @ParameterizedTest
    @MethodSource("validOrders")
    void acceptsBoundaryValues(String source, String bank, String destination, String document, long amount, String text) {
        assertThatCode(() -> new TransferOrder(source, bank, destination, document, amount, text))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @MethodSource("invalidOrders")
    void rejectsInvalidFields(String source, String bank, String destination, String document, long amount, String text) {
        assertThatThrownBy(() -> new TransferOrder(source, bank, destination, document, amount, text))
                .isInstanceOf(BusinessException.class).hasMessage("Los datos de la transferencia no son validos.");
    }
}
