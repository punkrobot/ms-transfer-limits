package com.transferlimits.infrastructure.web;

import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * Marca la petición justo antes de confirmar una transacción de escritura.
 *
 * <p>Si la conexión se pierde durante el COMMIT no se sabe si el cambio quedó registrado, y la
 * excepción que llega no permite distinguirlo: el rollback posterior la reemplaza por la suya.
 */
@Component
public class CommitAttemptListener implements TransactionExecutionListener {

  private static final String ATTRIBUTE = CommitAttemptListener.class.getName();

  @Override
  public void beforeCommit(TransactionExecution transaction) {
    RequestAttributes request = RequestContextHolder.getRequestAttributes();
    if (request != null && !transaction.isReadOnly()) {
      request.setAttribute(ATTRIBUTE, true, RequestAttributes.SCOPE_REQUEST);
    }
  }

  /** Indica si la petición llegó a intentar confirmar una escritura. */
  static boolean wasAttempted(RequestAttributes request) {
    return request.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST) != null;
  }
}
