package co.com.cordillera.domain;

public record Account(String number, String document, String type, long balance,
                      long held, boolean gmfExempt, String status) {
    public long dailyLimit() {
        return type.endsWith("EMPRESA") ? 500_000_000L : 10_000_000L;
    }

    public long tax(long amount) {
        return gmfExempt ? 0 : (amount / 1000) * 4 + ((amount % 1000) * 4 + 500) / 1000;
    }

    public void validateDebit(long amount, long dailyTotal) {
        if (!"ACTIVA".equals(status)) {
            throw new BusinessException("CUENTA_NO_ACTIVA", "La cuenta no esta activa.");
        }
        long available = balance - held;
        if (amount > available || tax(amount) > available - amount) {
            throw new BusinessException("FONDOS_INSUFICIENTES", "El saldo disponible no cubre el valor y el GMF.");
        }
        if (amount > dailyLimit() - dailyTotal) {
            throw new BusinessException("LIMITE_DIARIO", "La transferencia supera el limite diario del cliente.");
        }
    }

    @Override
    public String toString() {
        return "Account[datos protegidos]";
    }
}
