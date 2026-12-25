package com.transferlimits.application.service;

import com.transferlimits.domain.model.RejectionReason;
import com.transferlimits.domain.model.TransferRejection;
import java.util.Map;
import org.apache.commons.text.StringSubstitutor;
import org.springframework.stereotype.Component;

/**
 * Arma el motivo de rechazo con plantillas de Apache Commons Text.
 *
 * <p>El sustituidor solo resuelve claves del mapa y nunca vuelve a evaluar los valores, así que un
 * dato con forma de plantilla se imprime tal cual.
 */
@Component
public class RejectionMessageFormatter {

  private static final Map<RejectionReason, String> TEMPLATES =
      Map.of(
          RejectionReason.PER_OPERATION_LIMIT_EXCEEDED,
          "La transferencia de ${amount} MXN por el canal ${channelId} de la cuenta ${accountId}"
              + " excede el límite por operación de ${perOperationLimit} MXN.",
          RejectionReason.DAILY_LIMIT_EXCEEDED,
          "La transferencia de ${amount} MXN por el canal ${channelId} de la cuenta ${accountId}"
              + " excede el límite diario de ${dailyLimit} MXN: hoy se han consumido"
              + " ${dailyConsumed} MXN y quedan ${remainingDailyLimit} MXN.");

  /** Devuelve el motivo legible de un rechazo. */
  public String format(TransferRejection rejection) {
    return render(
        TEMPLATES.get(rejection.reason()),
        Map.of(
            "accountId", rejection.accountId(),
            "channelId", rejection.channelId().name(),
            "amount", rejection.requestedAmount().toPlainString(),
            "dailyLimit", rejection.limits().dailyLimit().toPlainString(),
            "perOperationLimit", rejection.limits().perOperationLimit().toPlainString(),
            "dailyConsumed", rejection.dailyConsumed().toPlainString(),
            "remainingDailyLimit", rejection.remainingDailyLimit().toPlainString()));
  }

  static String render(String template, Map<String, String> values) {
    StringSubstitutor substitutor = new StringSubstitutor(values);
    substitutor.setDisableSubstitutionInValues(true);
    substitutor.setEnableUndefinedVariableException(true);
    substitutor.setEnableSubstitutionInVariables(false);
    return substitutor.replace(template);
  }
}
