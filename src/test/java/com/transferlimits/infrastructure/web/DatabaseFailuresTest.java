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

  private static final SQLException CONNECTION_LOST = new SQLException("conexión perdida", "08006");

  @Test
  void transientSpringExceptionsAreRetryable() {
    assertThat(DatabaseFailures.isRetryable(new CannotAcquireLockException("x"))).isTrue();
    assertThat(DatabaseFailures.isRetryable(new QueryTimeoutException("x"))).isTrue();
    assertThat(DatabaseFailures.isRetryable(new DataAccessResourceFailureException("x"))).isTrue();
    assertThat(DatabaseFailures.isRetryable(new CannotCreateTransactionException("x"))).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"08006", "57P01", "57014", "53300"})
  void aTransientSqlStateInTheCauseIsRetryable(String sqlState) {
    assertThat(DatabaseFailures.isRetryable(jpa(new SQLException("x", sqlState)))).isTrue();
  }

  @Test
  void otherSqlErrorsAreNotRetryable() {
    assertThat(DatabaseFailures.isRetryable(jpa(new SQLException("x", "42P01")))).isFalse();
    assertThat(DatabaseFailures.isRetryable(jpa(new SQLException("sin estado")))).isFalse();
    assertThat(DatabaseFailures.isRetryable(new DataIntegrityViolationException("x"))).isFalse();
  }

  @Test
  void aFailedRollbackIsRetryableBecauseNothingWasCommitted() {
    TransactionException rollback =
        new TransactionException(
            "Unable to rollback against JDBC Connection", new SQLException("Connection is closed"));

    assertThat(DatabaseFailures.isRetryable(jpa(rollback))).isTrue();
  }

  @Test
  void aFailedCommitIsNotRetryableBecauseItsOutcomeIsUnknown() {
    TransactionException commit =
        new TransactionException("Unable to commit against JDBC Connection", CONNECTION_LOST);

    assertThat(DatabaseFailures.isRetryable(jpa(commit))).isFalse();
    assertThat(
            DatabaseFailures.isRetryable(new DataAccessResourceFailureException("x", jpa(commit))))
        .isFalse();
    assertThat(DatabaseFailures.isRetryable(jpa(new TransactionException(null)))).isFalse();
  }

  private static JpaSystemException jpa(Exception cause) {
    return new JpaSystemException(new RuntimeException(cause));
  }
}
