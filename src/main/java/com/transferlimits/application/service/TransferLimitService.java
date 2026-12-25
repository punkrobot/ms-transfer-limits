package com.transferlimits.application.service;

import com.transferlimits.application.dto.AccountLimitsResponse;
import com.transferlimits.application.dto.ChannelLimitsResponse;
import com.transferlimits.application.dto.LimitsRequest;
import com.transferlimits.application.dto.TransferApprovalResponse;
import com.transferlimits.application.dto.TransferValidationRequest;
import com.transferlimits.domain.exception.IdempotencyKeyReusedException;
import com.transferlimits.domain.exception.LimitsNotConfiguredException;
import com.transferlimits.domain.exception.TransferLimitExceededException;
import com.transferlimits.domain.model.Channel;
import com.transferlimits.domain.model.RejectionReason;
import com.transferlimits.domain.model.TransferLimits;
import com.transferlimits.domain.model.TransferRejection;
import com.transferlimits.infrastructure.persistence.AccountChannelLimitRepository;
import com.transferlimits.infrastructure.persistence.ChannelUsage;
import com.transferlimits.infrastructure.persistence.DailyConsumptionEntity;
import com.transferlimits.infrastructure.persistence.DailyConsumptionRepository;
import com.transferlimits.infrastructure.persistence.TransferApprovalEntity;
import com.transferlimits.infrastructure.persistence.TransferApprovalRepository;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Casos de uso de límites: consultarlos, configurarlos y validar transferencias contra ellos. */
@Service
public class TransferLimitService {

  static final String OBSERVATION_NAME = "transfer.validation";

  private static final BigDecimal ZERO = new BigDecimal("0.00");

  private final AccountChannelLimitRepository limitRepository;
  private final DailyConsumptionRepository consumptionRepository;
  private final TransferApprovalRepository approvalRepository;
  private final RejectionMessageFormatter messageFormatter;
  private final ObservationRegistry observationRegistry;
  private final Clock clock;

  /** Crea el servicio con sus dependencias. */
  public TransferLimitService(
      AccountChannelLimitRepository limitRepository,
      DailyConsumptionRepository consumptionRepository,
      TransferApprovalRepository approvalRepository,
      RejectionMessageFormatter messageFormatter,
      ObservationRegistry observationRegistry,
      Clock clock) {
    this.limitRepository = limitRepository;
    this.consumptionRepository = consumptionRepository;
    this.approvalRepository = approvalRepository;
    this.messageFormatter = messageFormatter;
    this.observationRegistry = observationRegistry;
    this.clock = clock;
  }

  /** Consulta los límites de la cuenta y el consumo del día operativo. */
  @Transactional(readOnly = true)
  public AccountLimitsResponse getLimits(String accountId) {
    LocalDate today = LocalDate.now(clock);
    List<ChannelUsage> usages = limitRepository.findUsage(accountId, today);
    if (usages.isEmpty()) {
      throw new LimitsNotConfiguredException(accountId);
    }
    return new AccountLimitsResponse(
        accountId, today, usages.stream().map(TransferLimitService::toResponse).toList());
  }

  /** Crea o reemplaza los límites de un canal, conservando el consumo del día. */
  @Transactional
  public ChannelLimitsResponse putLimits(
      String accountId, Channel channelId, LimitsRequest request) {
    TransferLimits limits =
        new TransferLimits(money(request.dailyLimit()), money(request.perOperationLimit()));
    limitRepository.upsert(
        accountId, channelId.name(), limits.dailyLimit(), limits.perOperationLimit());
    BigDecimal consumed =
        consumptionRepository
            .findByAccountIdAndChannelIdAndUsageDate(accountId, channelId, LocalDate.now(clock))
            .map(DailyConsumptionEntity::getConsumedAmount)
            .orElse(ZERO);
    return ChannelLimitsResponse.of(channelId, limits, consumed);
  }

  /**
   * Valida una transferencia y, si se aprueba, registra su consumo en la misma transacción.
   *
   * <p>Con clave de idempotencia, repetir una transferencia aprobada devuelve la respuesta original
   * sin volver a consumir.
   *
   * @param idempotencyKey clave del cliente, o {@code null} si no la envió
   * @throws IdempotencyKeyReusedException si la clave ya se usó con otro canal o monto
   * @throws LimitsNotConfiguredException si el canal no tiene límites en la cuenta
   * @throws TransferLimitExceededException si excede un límite; la transacción se revierte
   */
  @Transactional
  public TransferApprovalResponse validateTransfer(
      String accountId, TransferValidationRequest request, String idempotencyKey) {
    Observation observation =
        Observation.createNotStarted(OBSERVATION_NAME, observationRegistry)
            .lowCardinalityKeyValue("channel", request.channelId().name())
            .lowCardinalityKeyValue("decision", "ERROR")
            .lowCardinalityKeyValue("rejection_reason", "NONE")
            .start();
    try (Observation.Scope scope = observation.openScope()) {
      return evaluate(
          accountId, request.channelId(), money(request.amount()), idempotencyKey, observation);
    } catch (TransferLimitExceededException rejected) {
      // Un rechazo es un resultado normal de negocio: no marca el span como error.
      throw rejected;
    } catch (IdempotencyKeyReusedException reused) {
      // Tampoco lo es un error del cliente.
      observation.lowCardinalityKeyValue("decision", "KEY_REUSED");
      throw reused;
    } catch (RuntimeException unexpected) {
      observation.error(unexpected);
      throw unexpected;
    } finally {
      observation.stop();
    }
  }

  private TransferApprovalResponse evaluate(
      String accountId,
      Channel channelId,
      BigDecimal amount,
      String idempotencyKey,
      Observation observation) {
    // El bloqueo va primero: lo que se lee después ya no puede cambiar hasta el commit.
    TransferLimits limits =
        limitRepository
            .findForUpdate(accountId, channelId)
            .orElseThrow(() -> new LimitsNotConfiguredException(accountId, channelId))
            .toLimits();

    if (idempotencyKey != null) {
      Optional<TransferApprovalEntity> previous =
          approvalRepository.findByAccountIdAndIdempotencyKey(accountId, idempotencyKey);
      if (previous.isPresent()) {
        return replay(previous.get(), accountId, channelId, amount, observation);
      }
    }

    // La hora se toma con el bloqueo ya obtenido, por si la espera cruzó la medianoche. Va en
    // microsegundos, la precisión de PostgreSQL, para que una respuesta repetida sea idéntica.
    OffsetDateTime now = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    LocalDate today = now.toLocalDate();
    consumptionRepository.insertIfAbsent(accountId, channelId.name(), today);
    DailyConsumptionEntity consumption =
        consumptionRepository
            .findByAccountIdAndChannelIdAndUsageDate(accountId, channelId, today)
            .orElseThrow(() -> new IllegalStateException("Falta la fila de consumo del día"));

    BigDecimal consumed = consumption.getConsumedAmount();
    Optional<RejectionReason> reason = limits.evaluate(consumed, amount);
    if (reason.isPresent()) {
      observation
          .lowCardinalityKeyValue("decision", "REJECTED")
          .lowCardinalityKeyValue("rejection_reason", reason.get().name());
      TransferRejection rejection =
          new TransferRejection(reason.get(), accountId, channelId, amount, limits, consumed);
      throw new TransferLimitExceededException(messageFormatter.format(rejection), rejection);
    }

    consumption.register(amount, now.toInstant());
    BigDecimal consumedAfter = consumption.getConsumedAmount();
    if (idempotencyKey != null) {
      int inserted =
          approvalRepository.insertIfAbsent(
              accountId,
              idempotencyKey,
              channelId.name(),
              amount,
              limits.dailyLimit(),
              limits.perOperationLimit(),
              consumedAfter,
              now.toInstant());
      if (inserted == 0) {
        // Solo ocurre si otro canal, que usa otro bloqueo, registró la clave mientras tanto.
        throw new IdempotencyKeyReusedException();
      }
    }
    observation.lowCardinalityKeyValue("decision", "APPROVED");
    return approval(accountId, channelId, amount, limits, consumedAfter, now);
  }

  private TransferApprovalResponse replay(
      TransferApprovalEntity previous,
      String accountId,
      Channel channelId,
      BigDecimal amount,
      Observation observation) {
    if (!previous.matches(channelId, amount)) {
      throw new IdempotencyKeyReusedException();
    }
    observation.lowCardinalityKeyValue("decision", "REPLAYED");
    return approval(
        accountId,
        channelId,
        amount,
        previous.limits(),
        previous.getDailyConsumedAfter(),
        previous.getEvaluatedAt().atZone(clock.getZone()).toOffsetDateTime());
  }

  private static TransferApprovalResponse approval(
      String accountId,
      Channel channelId,
      BigDecimal amount,
      TransferLimits limits,
      BigDecimal consumedAfter,
      OffsetDateTime evaluatedAt) {
    return new TransferApprovalResponse(
        TransferApprovalResponse.Status.APPROVED,
        accountId,
        channelId,
        amount,
        limits.dailyLimit(),
        limits.perOperationLimit(),
        consumedAfter,
        limits.remaining(consumedAfter),
        evaluatedAt);
  }

  private static ChannelLimitsResponse toResponse(ChannelUsage usage) {
    return ChannelLimitsResponse.of(
        usage.channelId(),
        new TransferLimits(usage.dailyLimit(), usage.perOperationLimit()),
        usage.consumedAmount() == null ? ZERO : usage.consumedAmount());
  }

  /** Lleva un monto ya validado a exactamente 2 decimales; nunca redondea. */
  private static BigDecimal money(BigDecimal value) {
    return value.setScale(2, RoundingMode.UNNECESSARY);
  }
}
