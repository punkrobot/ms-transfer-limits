package com.transferlimits.domain.exception;

/** La clave de idempotencia ya identifica una transferencia distinta de la cuenta. */
public class IdempotencyKeyReusedException extends RuntimeException {

  /** Crea la excepción con su mensaje fijo. */
  public IdempotencyKeyReusedException() {
    super("La clave de idempotencia ya se usó en una transferencia con otro canal o monto.");
  }
}
