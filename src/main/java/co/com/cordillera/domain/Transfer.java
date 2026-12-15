package co.com.cordillera.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record Transfer(UUID id, String clientDocument, UUID idempotencyKey, String requestHash,
                       String reference, TransferOrder order, long gmf, State state, String rejectionReason,
                       Instant createdAt, LocalDate businessDate, int attempts) {
    public enum State { EN_PROCESO, COMPLETADA, RECHAZADA }

    @Override
    public String toString() {
        return "Transfer[id=" + id + ", state=" + state + "]";
    }
}
