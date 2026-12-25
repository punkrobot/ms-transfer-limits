package com.transferlimits.infrastructure.web;

import java.sql.SQLException;
import org.hibernate.TransactionException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

/** Distingue los fallos de base de datos que el cliente puede reintentar sin riesgo. */
final class DatabaseFailures {

  /** Mensaje de Hibernate cuando ya no hay conexión sobre la cual revertir. */
  private static final String ROLLBACK_FAILED = "Unable to rollback";

  private DatabaseFailures() {}

  /**
   * Indica si el fallo es pasajero y es seguro que la transacción no se confirmó.
   *
   * <p>Si la conexión se pierde durante el COMMIT no se sabe si el consumo quedó registrado, y
   * reintentar podría duplicarlo: ese caso no es reintentable. Ante la duda, tampoco.
   */
  static boolean isRetryable(Exception ex) {
    boolean retryable =
        ex instanceof TransientDataAccessException
            || ex instanceof DataAccessResourceFailureException
            || ex instanceof CannotCreateTransactionException;
    for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
      if (cause instanceof TransactionException transaction) {
        // Hibernate usa esta excepción para el commit y el rollback; solo cambia el mensaje.
        String message = transaction.getMessage();
        return message != null && message.startsWith(ROLLBACK_FAILED);
      }
      retryable |= cause instanceof SQLException sql && isTransient(sql.getSQLState());
    }
    return retryable;
  }

  /** Conexión perdida (08), servidor apagándose (57P), sentencia cancelada o sin conexiones. */
  private static boolean isTransient(String sqlState) {
    return sqlState != null
        && (sqlState.startsWith("08")
            || sqlState.startsWith("57P")
            || sqlState.equals("57014")
            || sqlState.equals("53300"));
  }
}
