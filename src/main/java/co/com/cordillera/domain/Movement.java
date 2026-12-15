package co.com.cordillera.domain;

import java.time.Instant;

public record Movement(long id, Instant occurredAt, String type, long amount, String reference) { }
