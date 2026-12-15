package co.com.cordillera.domain;

public record TransferOrder(String sourceAccount, String destinationBank, String destinationAccount,
                            String destinationDocument, long amount, String description) {
    public TransferOrder {
        if (sourceAccount == null || !sourceAccount.matches("\\d{8,20}")
                || destinationBank == null || !destinationBank.matches("\\d{4}")
                || "0047".equals(destinationBank)
                || destinationAccount == null || !destinationAccount.matches("\\d{8,20}")
                || destinationDocument == null || !destinationDocument.matches("(CC \\d{5,15}|NIT \\d{5,15}-\\d)")
                || amount <= 0 || amount > 500_000_000L
                || description == null || description.length() > 60) {
            throw new BusinessException("VALIDACION", "Los datos de la transferencia no son validos.");
        }
    }

    @Override
    public String toString() {
        return "TransferOrder[datos protegidos]";
    }
}
