package com.transferlimits.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.transferlimits.domain.model.Channel;
import com.transferlimits.domain.model.RejectionReason;
import com.transferlimits.domain.model.TransferLimits;
import com.transferlimits.domain.model.TransferRejection;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RejectionMessageFormatterTest {

  private final RejectionMessageFormatter formatter = new RejectionMessageFormatter();

  @Test
  void explainsAPerOperationRejection() {
    assertThat(formatter.format(rejection(RejectionReason.PER_OPERATION_LIMIT_EXCEEDED, "acc-1")))
        .isEqualTo(
            "La transferencia de 1500.00 MXN por el canal WEB de la cuenta acc-1 excede el límite"
                + " por operación de 1000.00 MXN.");
  }

  @Test
  void explainsADailyRejection() {
    assertThat(formatter.format(rejection(RejectionReason.DAILY_LIMIT_EXCEEDED, "acc-1")))
        .isEqualTo(
            "La transferencia de 1500.00 MXN por el canal WEB de la cuenta acc-1 excede el límite"
                + " diario de 5000.00 MXN: hoy se han consumido 4200.00 MXN y quedan 800.00 MXN.");
  }

  /** Sin setDisableSubstitutionInValues(true), el primer caso se expandiría a 5000.00. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "${dailyLimit}",
        "${script:javascript:java.lang.Runtime.getRuntime()}",
        "${env:HOME}",
        "${url:UTF-8:http://example.invalid/}",
        "${dns:address|example.invalid}"
      })
  void neverEvaluatesTemplatesInsideValues(String accountId) {
    assertThat(formatter.format(rejection(RejectionReason.PER_OPERATION_LIMIT_EXCEEDED, accountId)))
        .contains("de la cuenta " + accountId + " excede");
  }

  @Test
  void failsOnAnUndefinedVariable() {
    Map<String, String> values = Map.of("amount", "1.00");

    assertThatThrownBy(() -> RejectionMessageFormatter.render("${amount} ${typo}", values))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("typo");
  }

  private static TransferRejection rejection(RejectionReason reason, String accountId) {
    return new TransferRejection(
        reason,
        accountId,
        Channel.WEB,
        new BigDecimal("1500.00"),
        new TransferLimits(new BigDecimal("5000.00"), new BigDecimal("1000.00")),
        new BigDecimal("4200.00"));
  }
}
