package com.transferlimits.infrastructure.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.transferlimits.application.dto.AccountLimitsResponse;
import com.transferlimits.application.dto.ChannelLimitsResponse;
import com.transferlimits.application.dto.LimitsRequest;
import com.transferlimits.application.dto.TransferApprovalResponse;
import com.transferlimits.application.dto.TransferValidationRequest;
import com.transferlimits.application.service.TransferLimitService;
import com.transferlimits.domain.exception.IdempotencyKeyReusedException;
import com.transferlimits.domain.exception.InvalidLimitsException;
import com.transferlimits.domain.exception.LimitsNotConfiguredException;
import com.transferlimits.domain.exception.TransferLimitExceededException;
import com.transferlimits.domain.model.Channel;
import com.transferlimits.domain.model.RejectionReason;
import com.transferlimits.domain.model.TransferLimits;
import com.transferlimits.domain.model.TransferRejection;
import com.transferlimits.infrastructure.config.CacheControlConfig;
import com.transferlimits.infrastructure.config.ClockConfig;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.hibernate.TransactionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionExecution;

@WebMvcTest(TransferLimitController.class)
@Import({ClockConfig.class, CacheControlConfig.class})
class TransferLimitControllerTest {

  private static final String LIMITS = "/api/v1/accounts/acc-1/limits";
  private static final String VALIDATIONS = "/api/v1/accounts/acc-1/transfer-validations";
  private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

  @Autowired private MockMvc mvc;
  @MockitoBean private TransferLimitService service;
  @MockitoBean private Tracer tracer;

  @BeforeEach
  void setUp() {
    Span span = mock(Span.class);
    TraceContext context = mock(TraceContext.class);
    when(tracer.currentSpan()).thenReturn(span);
    when(span.context()).thenReturn(context);
    when(context.traceId()).thenReturn(TRACE_ID);
  }

  @Test
  void getLimitsReturnsTheContractFields() throws Exception {
    when(service.getLimits("acc-1"))
        .thenReturn(
            new AccountLimitsResponse(
                "acc-1", LocalDate.of(2026, 3, 10), List.of(channelLimits())));

    mvc.perform(get(LIMITS))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.accountId").value("acc-1"))
        .andExpect(jsonPath("$.businessDate").value("2026-03-10"))
        .andExpect(jsonPath("$.limits[0].channelId").value("WEB"))
        .andExpect(content().string(containsString("\"dailyConsumed\":1000.00")))
        .andExpect(content().string(containsString("\"remainingDailyLimit\":4000.00")));
  }

  @Test
  void putLimitsReturnsTheCurrentLimits() throws Exception {
    LimitsRequest request = new LimitsRequest(new BigDecimal("5000.00"), new BigDecimal("1000.00"));
    when(service.putLimits("acc-1", Channel.WEB, request)).thenReturn(channelLimits());

    putLimits("WEB", "{\"dailyLimit\": 5000.00, \"perOperationLimit\": 1000.00}")
        .andExpect(status().isOk())
        .andExpect(content().string(containsString("\"dailyLimit\":5000.00")))
        .andExpect(content().string(containsString("\"perOperationLimit\":1000.00")));
  }

  @Test
  void validateTransferReturnsTheApproval() throws Exception {
    TransferValidationRequest request =
        new TransferValidationRequest(Channel.WEB, new BigDecimal("1000.00"));
    when(service.validateTransfer("acc-1", request, null))
        .thenReturn(
            new TransferApprovalResponse(
                TransferApprovalResponse.Status.APPROVED,
                "acc-1",
                Channel.WEB,
                new BigDecimal("1000.00"),
                new BigDecimal("5000.00"),
                new BigDecimal("1000.00"),
                new BigDecimal("1000.00"),
                new BigDecimal("4000.00"),
                OffsetDateTime.parse("2026-03-10T23:59:59-06:00")));

    postTransfer("{\"channelId\": \"WEB\", \"amount\": 1000.00}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("APPROVED"))
        .andExpect(jsonPath("$.evaluatedAt").value("2026-03-10T23:59:59-06:00"))
        .andExpect(content().string(containsString("\"dailyConsumedAfter\":1000.00")));
  }

  @Test
  void theIdempotencyKeyReachesTheService() throws Exception {
    postTransferWithKey("0d9f7c1e-6a51-4c0e-9f0b-2f5f3a1c7b42").andExpect(status().isOk());

    verify(service)
        .validateTransfer(
            "acc-1",
            new TransferValidationRequest(Channel.WEB, new BigDecimal("1.00")),
            "0d9f7c1e-6a51-4c0e-9f0b-2f5f3a1c7b42");
  }

  @Test
  void aReusedIdempotencyKeyIs409() throws Exception {
    when(service.validateTransfer(any(), any(), any()))
        .thenThrow(new IdempotencyKeyReusedException());

    expectProblem(postTransferWithKey("clave-1"), 409, "IDEMPOTENCY_KEY_REUSED", VALIDATIONS);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "con espacio", "a,b", "${env:HOME}"})
  void anInvalidIdempotencyKeyIs400(String key) throws Exception {
    expectProblem(postTransferWithKey(key), 400, "BAD_REQUEST", VALIDATIONS)
        .andExpect(jsonPath("$.errors.length()").value(1))
        .andExpect(jsonPath("$.errors[0].field").value("idempotencyKey"));
    verifyNoInteractions(service);
  }

  @Test
  void theIdempotencyKeyAllowsAtMost64Characters() throws Exception {
    postTransferWithKey("a".repeat(64)).andExpect(status().isOk());
    postTransferWithKey("a".repeat(65)).andExpect(status().isBadRequest());
  }

  @Test
  void aRejectionIs422WithItsContext() throws Exception {
    TransferRejection rejection =
        new TransferRejection(
            RejectionReason.DAILY_LIMIT_EXCEEDED,
            "acc-1",
            Channel.WEB,
            new BigDecimal("1000.00"),
            new TransferLimits(new BigDecimal("5000.00"), new BigDecimal("1000.00")),
            new BigDecimal("4500.00"));
    when(service.validateTransfer(any(), any(), any()))
        .thenThrow(new TransferLimitExceededException("motivo del rechazo", rejection));

    expectProblem(
            postTransfer("{\"channelId\": \"WEB\", \"amount\": 1000.00}"),
            422,
            "LIMIT_EXCEEDED",
            VALIDATIONS)
        .andExpect(jsonPath("$.type").value("urn:transfer-limits:problem:limit-exceeded"))
        .andExpect(jsonPath("$.detail").value("motivo del rechazo"))
        .andExpect(jsonPath("$.rejectionReason").value("DAILY_LIMIT_EXCEEDED"))
        .andExpect(jsonPath("$.limitContext.channelId").value("WEB"))
        .andExpect(content().string(containsString("\"dailyConsumed\":4500.00")))
        .andExpect(content().string(containsString("\"remainingDailyLimit\":500.00")));
  }

  @Test
  void apiResponsesAndErrorsAreNeverStored() throws Exception {
    mvc.perform(get(LIMITS))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    mvc.perform(delete(LIMITS))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    mvc.perform(get("/no-existe")).andExpect(header().doesNotExist(HttpHeaders.CACHE_CONTROL));
  }

  @Test
  void missingLimitsAre404() throws Exception {
    when(service.getLimits("acc-1")).thenThrow(new LimitsNotConfiguredException("acc-1"));

    expectProblem(mvc.perform(get(LIMITS)), 404, "LIMITS_NOT_CONFIGURED", LIMITS);
  }

  @Test
  void anUnknownRouteIs404() throws Exception {
    expectProblem(mvc.perform(get("/no-existe")), 404, "NOT_FOUND", "/no-existe");
  }

  @Test
  void aPathThatIsNotAValidUriKeepsTheErrorFormat() throws Exception {
    expectProblem(
        mvc.perform(
            get("/no-existe")
                .with(request -> {
                  request.setRequestURI("//");
                  return request;
                })),
        404,
        "NOT_FOUND",
        "/");
  }

  @Test
  void incoherentLimitsAre400() throws Exception {
    when(service.putLimits(any(), any(), any())).thenThrow(new InvalidLimitsException());

    expectProblem(
        putLimits("WEB", "{\"dailyLimit\": 1, \"perOperationLimit\": 2}"),
        400,
        "INVALID_LIMITS",
        LIMITS + "/WEB");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"0", "-1", "0.001", "10.005", "100000000000000000", "1e400", "1e2147483647"})
  void amountsOutsideTheContractAre400(String amount) throws Exception {
    expectProblem(
            postTransfer("{\"channelId\": \"WEB\", \"amount\": " + amount + "}"),
            400,
            "BAD_REQUEST",
            VALIDATIONS)
        .andExpect(jsonPath("$.errors[0].field").value("amount"));
    verifyNoInteractions(service);
  }

  @Test
  void missingFieldsAre400() throws Exception {
    expectProblem(putLimits("WEB", "{}"), 400, "BAD_REQUEST", LIMITS + "/WEB")
        .andExpect(jsonPath("$.errors.length()").value(2));
    expectProblem(postTransfer("{}"), 400, "BAD_REQUEST", VALIDATIONS)
        .andExpect(jsonPath("$.errors.length()").value(2));
    verifyNoInteractions(service);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{",
        "",
        "{\"channelId\": \"ATM\", \"amount\": 1.00}",
        "{\"channelId\": 1, \"amount\": 1.00}",
        "{\"channelId\": \"WEB\", \"amount\": \"1.00\"}",
        "{\"channelId\": \"WEB\", \"amount\": true}"
      })
  void unreadableBodiesAre400(String body) throws Exception {
    expectProblem(postTransfer(body), 400, "BAD_REQUEST", VALIDATIONS)
        .andExpect(jsonPath("$.detail", not(containsString("com.transferlimits"))));
    verifyNoInteractions(service);
  }

  @Test
  void anUnknownChannelInThePathIs400() throws Exception {
    expectProblem(
            putLimits("ATM", "{\"dailyLimit\": 2, \"perOperationLimit\": 1}"),
            400,
            "BAD_REQUEST",
            LIMITS + "/ATM")
        .andExpect(jsonPath("$.detail").value("La petición contiene campos inválidos."))
        .andExpect(jsonPath("$.errors.length()").value(1))
        .andExpect(jsonPath("$.errors[0].field").value("channelId"))
        .andExpect(
            jsonPath("$.errors[0].message").value("debe ser uno de: MOBILE_APP, WEB, BRANCH"));
    verifyNoInteractions(service);
  }

  @ParameterizedTest
  @ValueSource(strings = {"con espacio", "acc.1", "${env:HOME}", "ñ"})
  void anInvalidAccountIdIs400(String accountId) throws Exception {
    expectProblem(
            mvc.perform(get("/api/v1/accounts/{accountId}/limits", accountId)),
            400,
            "BAD_REQUEST",
            null)
        .andExpect(jsonPath("$.errors[0].field").value("accountId"));
    verifyNoInteractions(service);
  }

  @Test
  void theAccountIdAllowsAtMost64Characters() throws Exception {
    mvc.perform(get("/api/v1/accounts/{accountId}/limits", "a".repeat(64)))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/accounts/{accountId}/limits", "a".repeat(65)))
        .andExpect(status().isBadRequest());
  }

  @Test
  void anInvalidAccountIdAndBodyAreReportedTogether() throws Exception {
    expectProblem(
            mvc.perform(
                post("/api/v1/accounts/acc.1/transfer-validations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"channelId\": \"WEB\", \"amount\": 0}")),
            400,
            "BAD_REQUEST",
            null)
        .andExpect(jsonPath("$.errors[?(@.field == 'accountId')]").exists())
        .andExpect(jsonPath("$.errors[?(@.field == 'amount')]").exists());
  }

  @Test
  void anUnsupportedMethodIs405() throws Exception {
    expectProblem(mvc.perform(delete(LIMITS)), 405, "METHOD_NOT_ALLOWED", LIMITS)
        .andExpect(header().string(HttpHeaders.ALLOW, containsString("GET")));
  }

  @Test
  void aBodyThatIsNotJsonIs415() throws Exception {
    expectProblem(
        mvc.perform(post(VALIDATIONS).contentType(MediaType.TEXT_PLAIN).content("hola")),
        415,
        "UNSUPPORTED_MEDIA_TYPE",
        VALIDATIONS);
  }

  @Test
  void aLockTimeoutIs503WithRetryAfter() throws Exception {
    when(service.validateTransfer(any(), any(), any()))
        .thenThrow(new CannotAcquireLockException("canceling statement due to lock timeout"));

    expectProblem(
            postTransfer("{\"channelId\": \"WEB\", \"amount\": 1.00}"),
            503,
            "SERVICE_UNAVAILABLE",
            VALIDATIONS)
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"))
        .andExpect(jsonPath("$.detail", not(containsString("lock"))));
  }

  @Test
  void anUnavailableDatabaseIs503WithRetryAfter() throws Exception {
    when(service.getLimits("acc-1")).thenThrow(new CannotCreateTransactionException("sin pool"));

    expectProblem(mvc.perform(get(LIMITS)), 503, "SERVICE_UNAVAILABLE", LIMITS)
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"));
  }

  @Test
  void aConnectionLostMidTransactionIs503WithRetryAfter() throws Exception {
    when(service.validateTransfer(any(), any(), any()))
        .thenThrow(databaseFailure("Unable to rollback against JDBC Connection"));

    expectProblem(
            postTransfer("{\"channelId\": \"WEB\", \"amount\": 1.00}"),
            503,
            "SERVICE_UNAVAILABLE",
            VALIDATIONS)
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"));
  }

  @Test
  void aConnectionLostDuringTheCommitIs500WithoutRetryAfter() throws Exception {
    when(service.validateTransfer(any(), any(), any()))
        .thenAnswer(call -> {
          new CommitAttemptListener().beforeCommit(mock(TransactionExecution.class));
          throw databaseFailure("Unable to rollback against JDBC Connection");
        });

    expectProblem(
            postTransfer("{\"channelId\": \"WEB\", \"amount\": 1.00}"),
            500,
            "INTERNAL_SERVER_ERROR",
            VALIDATIONS)
        .andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER))
        .andExpect(content().string(not(containsString("JDBC"))));
  }

  @Test
  void anUnexpectedErrorIs500WithoutInternalDetails() throws Exception {
    when(service.getLimits("acc-1")).thenThrow(new IllegalStateException("dato interno"));

    expectProblem(mvc.perform(get(LIMITS)), 500, "INTERNAL_SERVER_ERROR", LIMITS)
        .andExpect(content().string(not(containsString("dato interno"))));
  }

  @Test
  void withoutAnActiveTraceTheTraceIdIsTheNullIdentifier() throws Exception {
    when(tracer.currentSpan()).thenReturn(null);

    mvc.perform(get("/no-existe")).andExpect(jsonPath("$.traceId").value("0".repeat(32)));
  }

  private ResultActions postTransferWithKey(String key) throws Exception {
    return mvc.perform(
        post(VALIDATIONS)
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"channelId\": \"WEB\", \"amount\": 1.00}"));
  }

  private static JpaSystemException databaseFailure(String message) {
    return new JpaSystemException(
        new TransactionException(message, new SQLException("conexión perdida", "08006")));
  }

  private ResultActions putLimits(String channel, String body) throws Exception {
    return mvc.perform(
        put(LIMITS + "/" + channel).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  private ResultActions postTransfer(String body) throws Exception {
    return mvc.perform(post(VALIDATIONS).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  /** Comprueba los campos que RFC 9457 y el contrato exigen en todo error. */
  private static ResultActions expectProblem(
      ResultActions result, int status, String errorCode, String instance) throws Exception {
    result
        .andExpect(status().is(status))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type", containsString("urn:transfer-limits:problem:")))
        .andExpect(jsonPath("$.title").isNotEmpty())
        .andExpect(jsonPath("$.status").value(status))
        .andExpect(jsonPath("$.detail").isNotEmpty())
        .andExpect(jsonPath("$.instance").isNotEmpty())
        .andExpect(jsonPath("$.errorCode").value(errorCode))
        .andExpect(jsonPath("$.traceId").value(TRACE_ID))
        .andExpect(jsonPath("$.timestamp").isNotEmpty());
    return instance == null ? result : result.andExpect(jsonPath("$.instance").value(instance));
  }

  private static ChannelLimitsResponse channelLimits() {
    return ChannelLimitsResponse.of(
        Channel.WEB,
        new TransferLimits(new BigDecimal("5000.00"), new BigDecimal("1000.00")),
        new BigDecimal("1000.00"));
  }
}
