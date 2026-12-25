package com.transferlimits.infrastructure.persistence;

import com.transferlimits.domain.model.Channel;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Acceso al consumo diario por cuenta y canal. */
public interface DailyConsumptionRepository extends Repository<DailyConsumptionEntity, Long> {

  /** Asegura la fila del día en cero; no hace nada si ya existe. */
  @Modifying
  @Query(
      nativeQuery = true,
      value =
          """
          INSERT INTO daily_limit_consumption (account_id, channel_id, usage_date)
          VALUES (:accountId, :channelId, :usageDate)
          ON CONFLICT (account_id, channel_id, usage_date) DO NOTHING
          """)
  void insertIfAbsent(
      @Param("accountId") String accountId,
      @Param("channelId") String channelId,
      @Param("usageDate") LocalDate usageDate);

  /** Consumo de un día, si ya hay fila. */
  Optional<DailyConsumptionEntity> findByAccountIdAndChannelIdAndUsageDate(
      String accountId, Channel channelId, LocalDate usageDate);
}
