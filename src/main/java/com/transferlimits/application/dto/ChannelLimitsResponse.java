package com.transferlimits.application.dto;

import com.transferlimits.domain.model.Channel;
import com.transferlimits.domain.model.TransferLimits;
import java.math.BigDecimal;

/** Límites de un canal y su consumo del día operativo. */
public record ChannelLimitsResponse(
    Channel channelId,
    BigDecimal dailyLimit,
    BigDecimal perOperationLimit,
    BigDecimal dailyConsumed,
    BigDecimal remainingDailyLimit) {

  /** Construye la respuesta calculando el disponible. */
  public static ChannelLimitsResponse of(
      Channel channelId, TransferLimits limits, BigDecimal dailyConsumed) {
    return new ChannelLimitsResponse(
        channelId,
        limits.dailyLimit(),
        limits.perOperationLimit(),
        dailyConsumed,
        limits.remaining(dailyConsumed));
  }
}
