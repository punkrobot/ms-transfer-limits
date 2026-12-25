package com.transferlimits.infrastructure.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.hibernate.TransactionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;

class DatabaseFailuresTest {

  @Test
  void transientSpringExceptionsAreRecognized() {
    assertThat(DatabaseFailures.isTransient(new CannotAcquireLockException("x"))).isTrue();
    assertThat(DatabaseFailures.isTransient(new QueryTimeoutException("x"))).isTrue();
    assertThat(DatabaseFailures.isTransient(new DataAccessResourceFailureException("x"))).isTrue();
    assertThat(DatabaseFailures.isTransient(new CannotCreateTransactionException("x"))).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"08006", "57P01", "57014", "53300"})
  void aTransientSqlStateInTheCauseIsTransient(String sqlState) {
    assertThat(DatabaseFailures.isTransient(jpa(new SQLException("x", sqlState)))).isTrue();
  }

  @Test
  void otherSqlErrorsAreNotTransient() {
    assertThat(DatabaseFailures.isTransient(jpa(new SQLException("x", "42P01")))).isFalse();
    assertThat(DatabaseFailures.isTransient(jpa(new SQLException("sin estado")))).isFalse();
    assertThat(DatabaseFailures.isTransient(new DataIntegrityViolationException("x"))).isFalse();
  }

  @Test
  void aFailedRollbackIsTransient() {
    TransactionException rollback =
        new TransactionException(
            "Unable to rollback against JDBC Connection", new SQLException("Connection is closed"));

    assertThat(DatabaseFailures.isTransient(jpa(rollback))).isTrue();
  }

  private static JpaSystemException jpa(Exception cause) {
    return new JpaSystemException(new RuntimeException(cause));
  }
}
