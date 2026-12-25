package com.transferlimits.domain.model;

import java.math.BigDecimal;

/** Datos exactos con los que se rechazó una transferencia. */
public record TransferRejection(
    RejectionReason reason,
    String accountId,
    Channel channelId,
    BigDecimal requestedAmount,
    TransferLimits limits,
    BigDecimal dailyConsumed) {

  /** Disponible del día en el momento del rechazo. */
  public BigDecimal remainingDailyLimit() {
    return limits.remaining(dailyConsumed);
  }
}
