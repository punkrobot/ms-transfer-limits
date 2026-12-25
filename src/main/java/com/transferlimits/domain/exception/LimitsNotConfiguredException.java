package com.transferlimits.domain.exception;

import com.transferlimits.domain.model.Channel;

/** La cuenta no tiene límites configurados. */
public class LimitsNotConfiguredException extends RuntimeException {

  /** Ningún canal de la cuenta tiene límites. */
  public LimitsNotConfiguredException(String accountId) {
    super("La cuenta %s no tiene límites configurados.".formatted(accountId));
  }

  /** El canal indicado no tiene límites en la cuenta. */
  public LimitsNotConfiguredException(String accountId, Channel channelId) {
    super(
        "La cuenta %s no tiene límites configurados para el canal %s."
            .formatted(accountId, channelId));
  }
}
