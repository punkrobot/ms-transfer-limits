package com.transferlimits.infrastructure.persistence;

import com.transferlimits.domain.model.Channel;
import java.math.BigDecimal;

/**
 * Límites de un canal junto con su consumo de un día.
 *
 * @param consumedAmount consumo del día, o {@code null} si todavía no hay operaciones
 */
public record ChannelUsage(
    Channel channelId,
    BigDecimal dailyLimit,
    BigDecimal perOperationLimit,
    BigDecimal consumedAmount) {}
