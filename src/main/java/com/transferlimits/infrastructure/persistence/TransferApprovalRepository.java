package com.transferlimits.infrastructure.persistence;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Acceso a las transferencias aprobadas con clave de idempotencia. */
public interface TransferApprovalRepository extends Repository<TransferApprovalEntity, Long> {

  /** Aprobación registrada con esa clave en la cuenta, si existe. */
  Optional<TransferApprovalEntity> findByAccountIdAndIdempotencyKey(
      String accountId, String idempotencyKey);

  /**
   * Registra la aprobación. Si otra transacción está usando la misma clave, espera a que termine.
   *
   * @return 1 si se registró, o 0 si la clave ya estaba usada en la cuenta
   */
  @Modifying
  @Query(
      nativeQuery = true,
      value =
          """
          INSERT INTO transfer_approvals
              (account_id, idempotency_key, channel_id, amount, daily_limit, per_operation_limit,
               daily_consumed_after, evaluated_at)
          VALUES (:accountId, :idempotencyKey, :channelId, :amount, :dailyLimit,
                  :perOperationLimit, :dailyConsumedAfter, :evaluatedAt)
          ON CONFLICT (account_id, idempotency_key) DO NOTHING
          """)
  int insertIfAbsent(
      @Param("accountId") String accountId,
      @Param("idempotencyKey") String idempotencyKey,
      @Param("channelId") String channelId,
      @Param("amount") BigDecimal amount,
      @Param("dailyLimit") BigDecimal dailyLimit,
      @Param("perOperationLimit") BigDecimal perOperationLimit,
      @Param("dailyConsumedAfter") BigDecimal dailyConsumedAfter,
      @Param("evaluatedAt") Instant evaluatedAt);
}
