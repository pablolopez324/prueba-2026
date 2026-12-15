package co.com.cordillera.domain;

public record Account(String number, String document, String type, long balance,
                      long held, boolean gmfExempt, String status) {
    public long dailyLimit() {
        return type.endsWith("EMPRESA") ? 500_000_000L : 10_000_000L;
    }

    public long tax(long amount) {
        return gmfExempt ? 0 : (amount * 4 + 500) / 1000;
    }

    public void validateDebit(long amount, long dailyTotal) {
        if (!"ACTIVA".equals(status)) {
            throw new BusinessException("CUENTA_NO_ACTIVA", "La cuenta no esta activa.");
        }
        if (amount + tax(amount) > balance - held) {
            throw new BusinessException("FONDOS_INSUFICIENTES", "El saldo disponible no cubre el valor y el GMF.");
        }
        if (dailyTotal + amount > dailyLimit()) {
            throw new BusinessException("LIMITE_DIARIO", "La transferencia supera el limite diario del cliente.");
        }
    }

    @Override
    public String toString() {
        return "Account[datos protegidos]";
    }
}
