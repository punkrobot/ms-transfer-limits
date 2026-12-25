package com.transferlimits.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.type;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.transferlimits.application.dto.AccountLimitsResponse;
import com.transferlimits.application.dto.ChannelLimitsResponse;
import com.transferlimits.application.dto.LimitsRequest;
import com.transferlimits.application.dto.TransferApprovalResponse;
import com.transferlimits.application.dto.TransferValidationRequest;
import com.transferlimits.domain.exception.IdempotencyKeyReusedException;
import com.transferlimits.domain.exception.InvalidLimitsException;
import com.transferlimits.domain.exception.LimitsNotConfiguredException;
import com.transferlimits.domain.exception.TransferLimitExceededException;
import com.transferlimits.domain.model.Channel;
import com.transferlimits.domain.model.RejectionReason;
import com.transferlimits.domain.model.TransferLimits;
import com.transferlimits.infrastructure.persistence.AccountChannelLimitEntity;
import com.transferlimits.infrastructure.persistence.AccountChannelLimitRepository;
import com.transferlimits.infrastructure.persistence.ChannelUsage;
import com.transferlimits.infrastructure.persistence.DailyConsumptionEntity;
import com.transferlimits.infrastructure.persistence.DailyConsumptionRepository;
import com.transferlimits.infrastructure.persistence.TransferApprovalEntity;
import com.transferlimits.infrastructure.persistence.TransferApprovalRepository;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.CannotAcquireLockException;

class TransferLimitServiceTest {

  private static final String ACCOUNT = "acc-1";
  private static final String KEY = "clave-1";

  /** En UTC ya es 11 de marzo; en Ciudad de México todavía es 10. */
  private static final Instant NIGHT = Instant.parse("2026-03-11T05:59:59Z");

  private static final LocalDate TODAY = LocalDate.of(2026, 3, 10);

  private final AccountChannelLimitRepository limitRepository =
      mock(AccountChannelLimitRepository.class);
  private final DailyConsumptionRepository consumptionRepository =
      mock(DailyConsumptionRepository.class);
  private final TransferApprovalRepository approvalRepository =
      mock(TransferApprovalRepository.class);
  private final List<Observation.Context> observations = new ArrayList<>();
  private TransferLimitService service;

  @BeforeEach
  void setUp() {
    service = serviceAt(NIGHT);
  }

  @Test
  void approvesAndRegistersTheConsumption() {
    givenLimits("5000.00", "1000.00");
    DailyConsumptionEntity consumption = givenConsumption(TODAY, "1500.00");

    TransferApprovalResponse response = validate("1000");

    assertThat(response)
        .isEqualTo(
            new TransferApprovalResponse(
                TransferApprovalResponse.Status.APPROVED,
                ACCOUNT,
                Channel.WEB,
                new BigDecimal("1000.00"),
                new BigDecimal("5000.00"),
                new BigDecimal("1000.00"),
                new BigDecimal("2500.00"),
                new BigDecimal("2500.00"),
                OffsetDateTime.parse("2026-03-10T23:59:59-06:00")));
    assertThat(consumption.getConsumedAmount()).isEqualTo("2500.00");
    assertThat(consumption.getOperationsCount()).isEqualTo(1);
    assertObserved("APPROVED", "NONE");
    verifyNoInteractions(approvalRepository);
  }

  @Test
  void aNewKeyIsStoredWithTheApproval() {
    service = serviceAt(NIGHT.plusNanos(123_456_789));
    givenLimits("5000.00", "1000.00");
    givenConsumption(TODAY, "1500.00");
    when(approvalRepository.insertIfAbsent(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(1);

    TransferApprovalResponse response = validate("1000", KEY);

    // PostgreSQL guarda microsegundos: la respuesta no promete más precisión de la que repetirá.
    Instant evaluatedAt = NIGHT.plusNanos(123_456_000);
    assertThat(response.evaluatedAt().toInstant()).isEqualTo(evaluatedAt);
    verify(approvalRepository)
        .insertIfAbsent(
            ACCOUNT,
            KEY,
            "WEB",
            new BigDecimal("1000.00"),
            new BigDecimal("5000.00"),
            new BigDecimal("1000.00"),
            new BigDecimal("2500.00"),
            evaluatedAt);
    assertObserved("APPROVED", "NONE");
  }

  @Test
  void repeatingAnApprovalReturnsTheOriginalWithoutConsuming() {
    // Los límites actuales ya no la aprobarían y la original es del día anterior.
    givenLimits("1.00", "1.00");
    givenApproval(Channel.WEB, "1000.00");

    assertThat(validate("1000", KEY))
        .isEqualTo(
            new TransferApprovalResponse(
                TransferApprovalResponse.Status.APPROVED,
                ACCOUNT,
                Channel.WEB,
                new BigDecimal("1000.00"),
                new BigDecimal("5000.00"),
                new BigDecimal("1000.00"),
                new BigDecimal("2500.00"),
                new BigDecimal("2500.00"),
                OffsetDateTime.parse("2026-03-09T23:59:59-06:00")));

    verifyNoInteractions(consumptionRepository);
    InOrder order = inOrder(limitRepository, approvalRepository);
    order.verify(limitRepository).findForUpdate(ACCOUNT, Channel.WEB);
    order.verify(approvalRepository).findByAccountIdAndIdempotencyKey(ACCOUNT, KEY);
    assertObserved("REPLAYED", "NONE");
  }

  @Test
  void aKeyUsedWithAnotherAmountOrChannelFails() {
    givenLimits("5000.00", "1000.00");

    givenApproval(Channel.WEB, "1000.01");
    assertThatThrownBy(() -> validate("1000.00", KEY))
        .isInstanceOf(IdempotencyKeyReusedException.class);
    givenApproval(Channel.BRANCH, "1000.00");
    assertThatThrownBy(() -> validate("1000.00", KEY))
        .isInstanceOf(IdempotencyKeyReusedException.class);

    verifyNoInteractions(consumptionRepository);
  }

  @Test
  void aKeyTakenMeanwhileByAnotherChannelFails() {
    givenLimits("5000.00", "1000.00");
    givenConsumption(TODAY, "0.00");

    assertThatThrownBy(() -> validate("1.00", KEY))
        .isInstanceOf(IdempotencyKeyReusedException.class);
    assertObserved("KEY_REUSED", "NONE");
    assertThat(observations.getFirst().getError()).isNull();
  }

  @Test
  void aRejectionDoesNotStoreTheKey() {
    givenLimits("5000.00", "1000.00");
    givenConsumption(TODAY, "0.00");

    assertThatThrownBy(() -> validate("1000.01", KEY))
        .isInstanceOf(TransferLimitExceededException.class);

    verify(approvalRepository, never())
        .insertIfAbsent(any(), any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  void approvesWhenTheDailyLimitIsReachedExactly() {
    givenLimits("5000.00", "1000.00");
    givenConsumption(TODAY, "4000.00");

    assertThat(validate("1000.00").remainingDailyLimit()).isEqualTo("0.00");
  }

  @Test
  void rejectsOverThePerOperationLimitWithoutConsuming() {
    givenLimits("5000.00", "1000.00");
    DailyConsumptionEntity consumption = givenConsumption(TODAY, "0.00");

    assertRejected("1000.01", RejectionReason.PER_OPERATION_LIMIT_EXCEEDED);

    assertThat(consumption.getConsumedAmount()).isEqualTo("0.00");
    assertThat(consumption.getOperationsCount()).isZero();
  }

  @Test
  void rejectsOverTheDailyLimitWithoutConsuming() {
    givenLimits("5000.00", "1000.00");
    DailyConsumptionEntity consumption = givenConsumption(TODAY, "4000.01");

    assertRejected("1000.00", RejectionReason.DAILY_LIMIT_EXCEEDED);

    assertThat(consumption.getConsumedAmount()).isEqualTo("4000.01");
    assertThat(consumption.getOperationsCount()).isZero();
    assertThat(observations.getFirst().getError()).isNull();
  }

  @Test
  void rejectsEverythingWhenTheLimitDropsBelowTheConsumption() {
    givenLimits("100.00", "100.00");
    givenConsumption(TODAY, "500.00");

    assertThatThrownBy(() -> validate("0.01"))
        .asInstanceOf(type(TransferLimitExceededException.class))
        .extracting(ex -> ex.getRejection().remainingDailyLimit())
        .isEqualTo(new BigDecimal("0.00"));
  }

  @Test
  void aNewBusinessDayUsesItsOwnRow() {
    service = serviceAt(NIGHT.plusSeconds(1));
    givenLimits("5000.00", "1000.00");
    givenConsumption(TODAY, "5000.00");
    givenConsumption(TODAY.plusDays(1), "0.00");

    assertThat(validate("1000.00").dailyConsumedAfter()).isEqualTo("1000.00");
  }

  @Test
  void locksBeforeEnsuringAndReadingTheConsumption() {
    givenLimits("5000.00", "1000.00");
    givenConsumption(TODAY, "0.00");

    validate("1.00");

    InOrder order = inOrder(limitRepository, consumptionRepository);
    order.verify(limitRepository).findForUpdate(ACCOUNT, Channel.WEB);
    order.verify(consumptionRepository).insertIfAbsent(ACCOUNT, "WEB", TODAY);
    order
        .verify(consumptionRepository)
        .findByAccountIdAndChannelIdAndUsageDate(ACCOUNT, Channel.WEB, TODAY);
  }

  @Test
  void failsWhenTheChannelHasNoLimits() {
    when(limitRepository.findForUpdate(ACCOUNT, Channel.WEB)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> validate("1.00"))
        .isInstanceOf(LimitsNotConfiguredException.class)
        .hasMessageContaining(ACCOUNT)
        .hasMessageContaining("WEB");
    verifyNoInteractions(consumptionRepository);
  }

  @Test
  void propagatesALockTimeoutAndMarksTheObservationAsError() {
    CannotAcquireLockException timeout = new CannotAcquireLockException("lock_timeout");
    when(limitRepository.findForUpdate(ACCOUNT, Channel.WEB)).thenThrow(timeout);

    assertThatThrownBy(() -> validate("1.00")).isSameAs(timeout);

    assertObserved("ERROR", "NONE");
    assertThat(observations.getFirst().getError()).isSameAs(timeout);
    verifyNoInteractions(consumptionRepository);
  }

  @Test
  void failsIfTheConsumptionRowIsMissing() {
    givenLimits("5000.00", "1000.00");

    assertThatThrownBy(() -> validate("1.00")).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void getLimitsReportsEachChannelWithItsUsage() {
    when(limitRepository.findUsage(ACCOUNT, TODAY))
        .thenReturn(
            List.of(
                new ChannelUsage(
                    Channel.BRANCH, new BigDecimal("900.00"), new BigDecimal("90.00"), null),
                new ChannelUsage(
                    Channel.WEB,
                    new BigDecimal("100.00"),
                    new BigDecimal("50.00"),
                    new BigDecimal("120.00"))));

    AccountLimitsResponse response = service.getLimits(ACCOUNT);

    assertThat(response.accountId()).isEqualTo(ACCOUNT);
    assertThat(response.businessDate()).isEqualTo(TODAY);
    assertThat(response.limits())
        .containsExactly(
            channelLimits(Channel.BRANCH, "900.00", "90.00", "0.00", "900.00"),
            channelLimits(Channel.WEB, "100.00", "50.00", "120.00", "0.00"));
  }

  @Test
  void getLimitsFailsWhenTheAccountHasNone() {
    when(limitRepository.findUsage(ACCOUNT, TODAY)).thenReturn(List.of());

    assertThatThrownBy(() -> service.getLimits(ACCOUNT))
        .isInstanceOf(LimitsNotConfiguredException.class)
        .hasMessageContaining(ACCOUNT);
  }

  @Test
  void putLimitsUpsertsAndKeepsTheConsumption() {
    givenConsumption(TODAY, "300.00");

    ChannelLimitsResponse response =
        service.putLimits(ACCOUNT, Channel.WEB, limitsRequest("200", "50.5"));

    // Mockito compara con equals: también comprueba que se guarda con 2 decimales.
    verify(limitRepository)
        .upsert(ACCOUNT, "WEB", new BigDecimal("200.00"), new BigDecimal("50.50"));
    assertThat(response).isEqualTo(channelLimits(Channel.WEB, "200.00", "50.50", "300.00", "0.00"));
  }

  @Test
  void putLimitsReportsZeroConsumptionWhenThereIsNoRow() {
    ChannelLimitsResponse response =
        service.putLimits(ACCOUNT, Channel.WEB, limitsRequest("200.00", "50.00"));

    assertThat(response).isEqualTo(channelLimits(Channel.WEB, "200.00", "50.00", "0.00", "200.00"));
  }

  @Test
  void putLimitsRejectsIncoherentLimitsWithoutWriting() {
    assertThatThrownBy(
            () -> service.putLimits(ACCOUNT, Channel.WEB, limitsRequest("50.00", "50.01")))
        .isInstanceOf(InvalidLimitsException.class);
    verifyNoInteractions(limitRepository);
  }

  private TransferLimitService serviceAt(Instant instant) {
    ObservationRegistry registry = ObservationRegistry.create();
    registry
        .observationConfig()
        .observationHandler(
            new ObservationHandler<>() {
              @Override
              public void onStop(Observation.Context context) {
                observations.add(context);
              }

              @Override
              public boolean supportsContext(Observation.Context context) {
                return true;
              }
            });
    return new TransferLimitService(
        limitRepository,
        consumptionRepository,
        approvalRepository,
        new RejectionMessageFormatter(),
        registry,
        Clock.fixed(instant, ZoneId.of("America/Mexico_City")));
  }

  private void givenLimits(String daily, String perOperation) {
    TransferLimits limits = new TransferLimits(new BigDecimal(daily), new BigDecimal(perOperation));
    when(limitRepository.findForUpdate(any(), any()))
        .thenReturn(Optional.of(new AccountChannelLimitEntity(ACCOUNT, Channel.WEB, limits)));
  }

  private DailyConsumptionEntity givenConsumption(LocalDate date, String consumed) {
    DailyConsumptionEntity entity =
        new DailyConsumptionEntity(ACCOUNT, Channel.WEB, date, new BigDecimal(consumed));
    when(consumptionRepository.findByAccountIdAndChannelIdAndUsageDate(ACCOUNT, Channel.WEB, date))
        .thenReturn(Optional.of(entity));
    return entity;
  }

  private TransferApprovalResponse validate(String amount) {
    return validate(amount, null);
  }

  private TransferApprovalResponse validate(String amount, String key) {
    return service.validateTransfer(
        ACCOUNT, new TransferValidationRequest(Channel.WEB, new BigDecimal(amount)), key);
  }

  private void givenApproval(Channel channel, String amount) {
    when(approvalRepository.findByAccountIdAndIdempotencyKey(ACCOUNT, KEY))
        .thenReturn(
            Optional.of(
                new TransferApprovalEntity(
                    ACCOUNT,
                    KEY,
                    channel,
                    new BigDecimal(amount),
                    new TransferLimits(new BigDecimal("5000.00"), new BigDecimal("1000.00")),
                    new BigDecimal("2500.00"),
                    NIGHT.minusSeconds(86_400))));
  }

  private void assertRejected(String amount, RejectionReason reason) {
    assertThatThrownBy(() -> validate(amount))
        .asInstanceOf(type(TransferLimitExceededException.class))
        .satisfies(ex -> assertThat(ex.getMessage()).contains(ACCOUNT, amount))
        .extracting(ex -> ex.getRejection().reason())
        .isEqualTo(reason);
    assertObserved("REJECTED", reason.name());
  }

  private void assertObserved(String decision, String rejectionReason) {
    assertThat(observations).hasSize(1);
    Observation.Context context = observations.getFirst();
    assertThat(context.getName()).isEqualTo("transfer.validation");
    assertThat(
            context.getLowCardinalityKeyValues().stream()
                .map(kv -> kv.getKey() + "=" + kv.getValue()))
        .containsExactlyInAnyOrder(
            "channel=WEB", "decision=" + decision, "rejection_reason=" + rejectionReason);
  }

  private static LimitsRequest limitsRequest(String daily, String perOperation) {
    return new LimitsRequest(new BigDecimal(daily), new BigDecimal(perOperation));
  }

  private static ChannelLimitsResponse channelLimits(
      Channel channel, String daily, String perOperation, String consumed, String remaining) {
    return new ChannelLimitsResponse(
        channel,
        new BigDecimal(daily),
        new BigDecimal(perOperation),
        new BigDecimal(consumed),
        new BigDecimal(remaining));
  }
}
