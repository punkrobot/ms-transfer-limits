package com.transferlimits.domain.exception;

import com.transferlimits.domain.model.TransferRejection;

/** Una transferencia excede el límite por operación o el diario. */
public class TransferLimitExceededException extends RuntimeException {

  private final transient TransferRejection rejection;

  /**
   * Crea la excepción.
   *
   * @param message motivo legible para el cliente
   * @param rejection datos con los que se tomó la decisión
   */
  public TransferLimitExceededException(String message, TransferRejection rejection) {
    super(message);
    this.rejection = rejection;
  }

  public TransferRejection getRejection() {
    return rejection;
  }
}
