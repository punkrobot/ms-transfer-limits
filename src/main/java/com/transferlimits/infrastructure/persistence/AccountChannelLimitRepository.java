package com.transferlimits.infrastructure.persistence;

import com.transferlimits.domain.model.Channel;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Acceso a los límites por cuenta y canal. */
public interface AccountChannelLimitRepository extends Repository<AccountChannelLimitEntity, Long> {

  /**
   * Lee los límites con {@code SELECT ... FOR UPDATE}. Este bloqueo serializa toda validación y
   * todo cambio de límites de la misma cuenta y canal hasta que termine la transacción.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      """
      select l from AccountChannelLimitEntity l
      where l.accountId = :accountId and l.channelId = :channelId
      """)
  Optional<AccountChannelLimitEntity> findForUpdate(
      @Param("accountId") String accountId, @Param("channelId") Channel channelId);

  /** Límites de cada canal de la cuenta con su consumo del día, en una sola consulta. */
  @Query(
      """
      select new com.transferlimits.infrastructure.persistence.ChannelUsage(
          l.channelId, l.dailyLimit, l.perOperationLimit, c.consumedAmount)
      from AccountChannelLimitEntity l
      left join DailyConsumptionEntity c
        on c.accountId = l.accountId and c.channelId = l.channelId and c.usageDate = :usageDate
      where l.accountId = :accountId
      order by l.channelId
      """)
  List<ChannelUsage> findUsage(
      @Param("accountId") String accountId, @Param("usageDate") LocalDate usageDate);

  /** Crea o reemplaza los límites de forma atómica, aunque dos peticiones creen el mismo canal. */
  @Modifying
  @Query(
      nativeQuery = true,
      value =
          """
          INSERT INTO account_channel_limits
              (account_id, channel_id, daily_limit, per_operation_limit)
          VALUES (:accountId, :channelId, :dailyLimit, :perOperationLimit)
          ON CONFLICT (account_id, channel_id) DO UPDATE
              SET daily_limit = EXCLUDED.daily_limit,
                  per_operation_limit = EXCLUDED.per_operation_limit,
                  updated_at = now()
          """)
  void upsert(
      @Param("accountId") String accountId,
      @Param("channelId") String channelId,
      @Param("dailyLimit") BigDecimal dailyLimit,
      @Param("perOperationLimit") BigDecimal perOperationLimit);
}
