package com.transferlimits.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.transferlimits.domain.exception.InvalidLimitsException;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TransferLimitsTest {

  private final TransferLimits limits = limits("5000.00", "1000.00");

  @ParameterizedTest
  @CsvSource({
    "0.00, 0.01",
    "0.00, 1000.00", // igual al límite por operación
    "4000.00, 1000.00", // igual al límite diario
    "4000.00, 1000", // misma cantidad con otra escala
    "4999.99, 0.01"
  })
  void approvesUpToTheExactLimit(BigDecimal consumed, BigDecimal amount) {
    assertThat(limits.evaluate(consumed, amount)).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "0.00, 1000.01, PER_OPERATION_LIMIT_EXCEEDED",
    "5000.00, 1000.01, PER_OPERATION_LIMIT_EXCEEDED", // exceden ambos: gana el de operación
    "4000.01, 1000.00, DAILY_LIMIT_EXCEEDED",
    "5000.00, 0.01, DAILY_LIMIT_EXCEEDED"
  })
  void rejectsOneCentOverTheLimit(
      BigDecimal consumed, BigDecimal amount, RejectionReason expected) {
    assertThat(limits.evaluate(consumed, amount)).contains(expected);
  }

  @ParameterizedTest
  @CsvSource({"0.00, 5000.00", "4999.99, 0.01", "5000.00, 0.00", "7000.00, 0.00"})
  void remainingIsNeverNegative(BigDecimal consumed, BigDecimal expected) {
    assertThat(limits.remaining(consumed)).isEqualTo(expected);
  }

  @Test
  void perOperationLimitCanEqualTheDailyLimit() {
    assertThat(limits("100.00", "100.00").perOperationLimit()).isEqualByComparingTo("100");
  }

  @Test
  void perOperationLimitCannotExceedTheDailyLimit() {
    assertThatThrownBy(() -> limits("100.00", "100.01"))
        .isInstanceOf(InvalidLimitsException.class)
        .hasMessageContaining("perOperationLimit");
  }

  private static TransferLimits limits(String daily, String perOperation) {
    return new TransferLimits(new BigDecimal(daily), new BigDecimal(perOperation));
  }
}
