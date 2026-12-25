package com.transferlimits.domain.model;

import com.transferlimits.domain.exception.InvalidLimitsException;
import java.math.BigDecimal;
import java.util.Optional;

/**
 * Límites de una cuenta en un canal y la regla que decide si una transferencia cabe en ellos.
 *
 * @param dailyLimit máximo acumulado por día operativo
 * @param perOperationLimit máximo por transferencia; nunca mayor que el diario
 */
public record TransferLimits(BigDecimal dailyLimit, BigDecimal perOperationLimit) {

  private static final BigDecimal ZERO = new BigDecimal("0.00");

  /** Valida que el límite por operación no exceda el diario. */
  public TransferLimits {
    if (perOperationLimit.compareTo(dailyLimit) > 0) {
      throw new InvalidLimitsException();
    }
  }

  /**
   * Evalúa una transferencia. La igualdad exacta con cualquiera de los límites se aprueba.
   *
   * @return el motivo de rechazo, o vacío si se aprueba
   */
  public Optional<RejectionReason> evaluate(BigDecimal dailyConsumed, BigDecimal amount) {
    if (amount.compareTo(perOperationLimit) > 0) {
      return Optional.of(RejectionReason.PER_OPERATION_LIMIT_EXCEEDED);
    }
    if (dailyConsumed.add(amount).compareTo(dailyLimit) > 0) {
      return Optional.of(RejectionReason.DAILY_LIMIT_EXCEEDED);
    }
    return Optional.empty();
  }

  /** Disponible del día; es cero si el límite se redujo por debajo de lo ya consumido. */
  public BigDecimal remaining(BigDecimal dailyConsumed) {
    return dailyLimit.subtract(dailyConsumed).max(ZERO);
  }
}
