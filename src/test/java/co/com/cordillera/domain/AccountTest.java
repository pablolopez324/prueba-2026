package co.com.cordillera.domain;

import co.com.cordillera.support.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccountTest {
    static Stream<Account> seedAccounts() {
        return TestData.ACCOUNTS.stream();
    }

    @ParameterizedTest
    @MethodSource("seedAccounts")
    void appliesBusinessRulesToEverySeedAccount(Account account) {
        if ("BLOQUEADA".equals(account.status())) {
            assertBusinessError(() -> account.validateDebit(250_000, 0), "CUENTA_NO_ACTIVA");
        } else {
            assertThatCode(() -> account.validateDebit(250_000, 0)).doesNotThrowAnyException();
            assertThat(account.tax(250_000)).isEqualTo(account.gmfExempt() ? 0 : 1000);
        }
    }

    @ParameterizedTest
    @CsvSource({"1,0", "124,0", "125,1", "249,1", "250,1", "374,1", "375,2", "1234567,4938"})
    void roundsGmfToTheNearestPeso(long amount, long expected) {
        assertThat(TestData.ACCOUNTS.get(0).tax(amount)).isEqualTo(expected);
    }

    @Test
    void computesLargeAmountsWithoutOverflowAndRejectsUnavailableFunds() {
        Account account = TestData.ACCOUNTS.get(0);
        long expected = BigDecimal.valueOf(Long.MAX_VALUE).multiply(new BigDecimal("0.004"))
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
        assertThat(account.tax(Long.MAX_VALUE)).isEqualTo(expected);
        assertBusinessError(() -> account.validateDebit(Long.MAX_VALUE, 0), "FONDOS_INSUFICIENTES");
    }

    @Test
    void acceptsExactlyTheAvailableBalanceIncludingTax() {
        Account account = new Account("10020003344", TestData.LAURA, "AHORROS_PERSONA",
                251_000, 0, false, "ACTIVA");
        assertThatCode(() -> account.validateDebit(250_000, 0)).doesNotThrowAnyException();
        assertBusinessError(() -> account.validateDebit(250_001, 0), "FONDOS_INSUFICIENTES");
    }

    @Test
    void cannotSpendHeldFundsOrOmitTax() {
        Account account = TestData.ACCOUNTS.get(2);
        assertThatCode(() -> account.validateDebit(796_813, 0)).doesNotThrowAnyException();
        assertBusinessError(() -> account.validateDebit(796_814, 0), "FONDOS_INSUFICIENTES");
        assertBusinessError(() -> account.validateDebit(800_000, 0), "FONDOS_INSUFICIENTES");
    }

    @ParameterizedTest
    @CsvSource({"AHORROS_PERSONA,10000000", "CORRIENTE_PERSONA,10000000",
            "RECAUDO_EMPRESA,500000000", "CORRIENTE_EMPRESA,500000000"})
    void acceptsExactDailyLimitButNotOnePesoMore(String type, long limit) {
        Account account = new Account("20050000418", TestData.COMPANY, type,
                2_000_000_000L, 0, false, "ACTIVA");
        assertThatCode(() -> account.validateDebit(250_000, limit - 250_000)).doesNotThrowAnyException();
        assertBusinessError(() -> account.validateDebit(250_001, limit - 250_000), "LIMITE_DIARIO");
    }

    @Test
    void exemptionRemovesOnlyTaxNotBalanceOrDailyLimitRules() {
        Account account = TestData.ACCOUNTS.get(3);
        assertThat(account.tax(Long.MAX_VALUE)).isZero();
        assertBusinessError(() -> account.validateDebit(12_400_001, 0), "FONDOS_INSUFICIENTES");
        assertBusinessError(() -> account.validateDebit(10_000_001, 0), "LIMITE_DIARIO");
    }

    private static void assertBusinessError(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.code()).isEqualTo(code));
    }
}
