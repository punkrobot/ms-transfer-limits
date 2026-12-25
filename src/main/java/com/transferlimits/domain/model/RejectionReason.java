package com.transferlimits.domain.model;

/** Límite que impide aprobar una transferencia. */
public enum RejectionReason {
  PER_OPERATION_LIMIT_EXCEEDED,
  DAILY_LIMIT_EXCEEDED
}
