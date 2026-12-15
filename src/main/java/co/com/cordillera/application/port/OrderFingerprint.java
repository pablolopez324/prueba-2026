package co.com.cordillera.application.port;

import co.com.cordillera.domain.TransferOrder;

public interface OrderFingerprint {
    String hash(TransferOrder order);
}
