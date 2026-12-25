package com.transferlimits.application.dto;

import java.time.LocalDate;
import java.util.List;

/** Límites de todos los canales configurados de una cuenta. */
public record AccountLimitsResponse(
    String accountId, LocalDate businessDate, List<ChannelLimitsResponse> limits) {}
