package com.transferlimits.application.dto;

import com.transferlimits.domain.model.Channel;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** Transferencia aprobada, con el consumo ya registrado. */
public record TransferApprovalResponse(
    Status status,
    String accountId,
    Channel channelId,
    BigDecimal requestedAmount,
    BigDecimal dailyLimit,
    BigDecimal perOperationLimit,
    BigDecimal dailyConsumedAfter,
    BigDecimal remainingDailyLimit,
    OffsetDateTime evaluatedAt) {

  /** Resultado de la validación; los rechazos se responden como error. */
  public enum Status {
    APPROVED
  }
}
