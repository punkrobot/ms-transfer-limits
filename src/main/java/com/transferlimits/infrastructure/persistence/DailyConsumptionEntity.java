package com.transferlimits.infrastructure.persistence;

import com.transferlimits.domain.model.Channel;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** Consumo de una cuenta y canal en un día operativo. */
@Entity
@Table(name = "daily_limit_consumption")
public class DailyConsumptionEntity {

  @Id private Long id;

  @Column(name = "account_id", nullable = false, length = 64)
  private String accountId;

  @Enumerated(EnumType.STRING)
  @Column(name = "channel_id", nullable = false, length = 16)
  private Channel channelId;

  @Column(name = "usage_date", nullable = false)
  private LocalDate usageDate;

  @Column(name = "consumed_amount", nullable = false, precision = 19, scale = 2)
  private BigDecimal consumedAmount;

  @Column(name = "operations_count", nullable = false)
  private int operationsCount;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected DailyConsumptionEntity() {}

  /** Crea la entidad con un consumo inicial. */
  public DailyConsumptionEntity(
      String accountId, Channel channelId, LocalDate usageDate, BigDecimal consumedAmount) {
    this.accountId = accountId;
    this.channelId = channelId;
    this.usageDate = usageDate;
    this.consumedAmount = consumedAmount;
  }

  /**
   * Suma una transferencia aprobada. Solo es seguro con el bloqueo de la fila de límites tomado.
   */
  public void register(BigDecimal amount, Instant at) {
    consumedAmount = consumedAmount.add(amount);
    operationsCount++;
    updatedAt = at;
  }

  public BigDecimal getConsumedAmount() {
    return consumedAmount;
  }

  public int getOperationsCount() {
    return operationsCount;
  }
}
