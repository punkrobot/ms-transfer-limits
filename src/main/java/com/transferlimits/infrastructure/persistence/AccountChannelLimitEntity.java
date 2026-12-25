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

/** Límites de una cuenta en un canal. Solo se escribe con el upsert del repositorio. */
@Entity
@Table(name = "account_channel_limits")
public class AccountChannelLimitEntity {

  @Id private Long id;

  @Column(name = "account_id", nullable = false, length = 64)
  private String accountId;

  @Enumerated(EnumType.STRING)
  @Column(name = "channel_id", nullable = false, length = 16)
  private Channel channelId;

  @Column(name = "daily_limit", nullable = false, precision = 19, scale = 2)
  private BigDecimal dailyLimit;

  @Column(name = "per_operation_limit", nullable = false, precision = 19, scale = 2)
  private BigDecimal perOperationLimit;

  protected AccountChannelLimitEntity() {}

  /** Crea la entidad con sus valores de negocio. */
  public AccountChannelLimitEntity(String accountId, Channel channelId, TransferLimits limits) {
    this.accountId = accountId;
    this.channelId = channelId;
    this.dailyLimit = limits.dailyLimit();
    this.perOperationLimit = limits.perOperationLimit();
  }

  /** Límites como valor de dominio. */
  public TransferLimits toLimits() {
    return new TransferLimits(dailyLimit, perOperationLimit);
  }
}
