package com.transferlimits.infrastructure.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.TransactionExecution;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class CommitAttemptListenerTest {

  private final CommitAttemptListener listener = new CommitAttemptListener();
  private final TransactionExecution transaction = mock(TransactionExecution.class);
  private final ServletRequestAttributes request =
      new ServletRequestAttributes(new MockHttpServletRequest());

  @AfterEach
  void clear() {
    RequestContextHolder.resetRequestAttributes();
  }

  @Test
  void aWriteCommitMarksTheRequest() {
    RequestContextHolder.setRequestAttributes(request);
    assertThat(CommitAttemptListener.wasAttempted(request)).isFalse();

    listener.beforeCommit(transaction);

    assertThat(CommitAttemptListener.wasAttempted(request)).isTrue();
  }

  @Test
  void aReadOnlyCommitDoesNotMarkTheRequest() {
    RequestContextHolder.setRequestAttributes(request);
    when(transaction.isReadOnly()).thenReturn(true);

    listener.beforeCommit(transaction);

    assertThat(CommitAttemptListener.wasAttempted(request)).isFalse();
  }

  @Test
  void aCommitOutsideARequestIsIgnored() {
    assertThatCode(() -> listener.beforeCommit(transaction)).doesNotThrowAnyException();
  }
}
