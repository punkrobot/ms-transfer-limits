package com.transferlimits.infrastructure.persistence;

import com.transferlimits.domain.model.Channel;
import com.transferlimits.domain.model.TransferLimits;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;

/** Transferencia aprobada con clave de idempotencia. Solo se escribe con el SQL del repositorio. */
@Entity
@Table(name = "transfer_approvals")
public class TransferApprovalEntity {

  @Id private Long id;

  @Column(name = "account_id", nullable = false, length = 64)
  private String accountId;

  @Column(name = "idempotency_key", nullable = false, length = 64)
  private String idempotencyKey;

  @Enumerated(EnumType.STRING)
  @Column(name = "channel_id", nullable = false, length = 16)
  private Channel channelId;

  @Column(name = "amount", nullable = false, precision = 19, scale = 2)
  private BigDecimal amount;

  @Column(name = "daily_limit", nullable = false, precision = 19, scale = 2)
  private BigDecimal dailyLimit;

  @Column(name = "per_operation_limit", nullable = false, precision = 19, scale = 2)
  private BigDecimal perOperationLimit;

  @Column(name = "daily_consumed_after", nullable = false, precision = 19, scale = 2)
  private BigDecimal dailyConsumedAfter;

  @Column(name = "evaluated_at", nullable = false)
  private Instant evaluatedAt;

  protected TransferApprovalEntity() {}

  /** Crea la entidad con los datos de la aprobación. */
  public TransferApprovalEntity(
      String accountId,
      String idempotencyKey,
      Channel channelId,
      BigDecimal amount,
      TransferLimits limits,
      BigDecimal dailyConsumedAfter,
      Instant evaluatedAt) {
    this.accountId = accountId;
    this.idempotencyKey = idempotencyKey;
    this.channelId = channelId;
    this.amount = amount;
    this.dailyLimit = limits.dailyLimit();
    this.perOperationLimit = limits.perOperationLimit();
    this.dailyConsumedAfter = dailyConsumedAfter;
    this.evaluatedAt = evaluatedAt;
  }

  /** Indica si la aprobación corresponde a la misma transferencia. */
  public boolean matches(Channel otherChannel, BigDecimal otherAmount) {
    return channelId == otherChannel && amount.compareTo(otherAmount) == 0;
  }

  /** Límites vigentes al aprobar. */
  public TransferLimits limits() {
    return new TransferLimits(dailyLimit, perOperationLimit);
  }

  public BigDecimal getDailyConsumedAfter() {
    return dailyConsumedAfter;
  }

  public Instant getEvaluatedAt() {
    return evaluatedAt;
  }
}
