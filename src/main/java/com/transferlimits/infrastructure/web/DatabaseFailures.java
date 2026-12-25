package com.transferlimits.infrastructure.web;

import java.sql.SQLException;
import org.hibernate.TransactionException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

/** Reconoce los fallos pasajeros de base de datos. */
final class DatabaseFailures {

  private DatabaseFailures() {}

  /**
   * Indica si el fallo es pasajero. No dice si la transacción se confirmó: eso lo sabe {@link
   * CommitAttemptListener}.
   */
  static boolean isTransient(Exception ex) {
    if (ex instanceof TransientDataAccessException
        || ex instanceof DataAccessResourceFailureException
        || ex instanceof CannotCreateTransactionException) {
      return true;
    }
    for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
      // Hibernate no pudo revertir porque ya no hay conexión.
      if (cause instanceof TransactionException
          || (cause instanceof SQLException sql && isTransientState(sql.getSQLState()))) {
        return true;
      }
    }
    return false;
  }

  /** Conexión perdida (08), servidor apagándose (57P), sentencia cancelada o sin conexiones. */
  private static boolean isTransientState(String sqlState) {
    return sqlState != null
        && (sqlState.startsWith("08")
            || sqlState.startsWith("57P")
            || sqlState.equals("57014")
            || sqlState.equals("53300"));
  }
}
