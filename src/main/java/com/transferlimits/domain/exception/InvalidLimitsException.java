package com.transferlimits.domain.exception;

/** El límite por operación es mayor que el límite diario. */
public class InvalidLimitsException extends RuntimeException {

  /** Crea la excepción con su mensaje fijo. */
  public InvalidLimitsException() {
    super("perOperationLimit no puede ser mayor que dailyLimit.");
  }
}
