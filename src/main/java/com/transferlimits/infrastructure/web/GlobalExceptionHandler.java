package com.transferlimits.infrastructure.web;

import com.transferlimits.domain.exception.IdempotencyKeyReusedException;
import com.transferlimits.domain.exception.InvalidLimitsException;
import com.transferlimits.domain.exception.LimitsNotConfiguredException;
import com.transferlimits.domain.exception.TransferLimitExceededException;
import com.transferlimits.domain.model.Channel;
import com.transferlimits.domain.model.TransferRejection;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Traduce todos los errores, de negocio y del framework, a RFC 9457. */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  private static final String TYPE_PREFIX = "urn:transfer-limits:problem:";
  private static final String ERROR_CODE = "errorCode";
  private static final String INVALID_FIELDS = "La petición contiene campos inválidos.";
  private static final String RETRY_AFTER_SECONDS = "1";

  /** Identificador nulo de W3C Trace Context, para una petición sin traza activa. */
  private static final String NO_TRACE = "0".repeat(32);

  private final Tracer tracer;
  private final Clock clock;

  public GlobalExceptionHandler(Tracer tracer, Clock clock) {
    this.tracer = tracer;
    this.clock = clock;
  }

  /** Rechazo por límite: 422 con el motivo y los datos de la decisión. */
  @ExceptionHandler
  public ResponseEntity<Object> handleLimitExceeded(
      TransferLimitExceededException ex, WebRequest request) {
    TransferRejection rejection = ex.getRejection();
    ProblemDetail problem =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, "LIMIT_EXCEEDED", ex.getMessage());
    problem.setProperty("rejectionReason", rejection.reason());
    problem.setProperty("limitContext", LimitContext.of(rejection));
    return respond(ex, problem, new HttpHeaders(), request);
  }

  /** Cuenta o canal sin límites: 404. */
  @ExceptionHandler
  public ResponseEntity<Object> handleNotConfigured(
      LimitsNotConfiguredException ex, WebRequest request) {
    ProblemDetail problem = problem(HttpStatus.NOT_FOUND, "LIMITS_NOT_CONFIGURED", ex.getMessage());
    return respond(ex, problem, new HttpHeaders(), request);
  }

  /** Clave de idempotencia usada en otra transferencia: 409. */
  @ExceptionHandler
  public ResponseEntity<Object> handleKeyReused(
      IdempotencyKeyReusedException ex, WebRequest request) {
    ProblemDetail problem = problem(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED", ex.getMessage());
    return respond(ex, problem, new HttpHeaders(), request);
  }

  /** Límites incoherentes entre sí: 400. */
  @ExceptionHandler
  public ResponseEntity<Object> handleInvalidLimits(InvalidLimitsException ex, WebRequest request) {
    ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "INVALID_LIMITS", ex.getMessage());
    return respond(ex, problem, new HttpHeaders(), request);
  }

  /**
   * Fallo de base de datos: 503 si es pasajero y es seguro que no se confirmó nada; si no, 500.
   * Tras intentar el COMMIT el resultado es incierto y reintentar podría duplicar el consumo.
   */
  @ExceptionHandler({DataAccessException.class, TransactionException.class})
  public ResponseEntity<Object> handleDatabaseFailure(RuntimeException ex, WebRequest request) {
    if (CommitAttemptListener.wasAttempted(request) || !DatabaseFailures.isTransient(ex)) {
      return handleUnexpected(ex, request);
    }
    LOG.warn("Base de datos ocupada o no disponible: {}", ex.getClass().getSimpleName());
    ProblemDetail problem =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.SERVICE_UNAVAILABLE,
            "No fue posible completar la operación a tiempo. Intenta de nuevo.");
    HttpHeaders headers = new HttpHeaders();
    headers.set(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS);
    return respond(ex, problem, headers, request);
  }

  /** Cualquier otro error: 500 sin detalles internos. */
  @ExceptionHandler
  public ResponseEntity<Object> handleUnexpected(Exception ex, WebRequest request) {
    LOG.error("Error inesperado", ex);
    ProblemDetail problem =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.INTERNAL_SERVER_ERROR, "Ocurrió un error inesperado.");
    return respond(ex, problem, new HttpHeaders(), request);
  }

  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<InvalidField> errors =
        ex.getBindingResult().getFieldErrors().stream()
            .map(error -> new InvalidField(error.getField(), error.getDefaultMessage()))
            .toList();
    return invalidFields(ex, errors, headers, request);
  }

  @Override
  protected ResponseEntity<Object> handleHandlerMethodValidationException(
      HandlerMethodValidationException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<InvalidField> errors =
        ex.getParameterValidationResults().stream()
            .flatMap(result ->
                result.getResolvableErrors().stream()
                    .map(error ->
                        new InvalidField(
                            error instanceof FieldError field
                                ? field.getField()
                                : result.getMethodParameter().getParameterName(),
                            error.getDefaultMessage())))
            .toList();
    return invalidFields(ex, errors, headers, request);
  }

  /** Variable de ruta que no se puede convertir, como un canal que no existe. */
  @Override
  protected ResponseEntity<Object> handleTypeMismatch(
      TypeMismatchException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    Class<?> type = ex.getRequiredType();
    String message =
        type != null && type.isEnum()
            ? "debe ser uno de: "
                + Arrays.stream(type.getEnumConstants())
                    .map(Object::toString)
                    .collect(Collectors.joining(", "))
            : "tiene un valor de tipo incorrecto";
    return invalidFields(
        ex, List.of(new InvalidField(ex.getPropertyName(), message)), headers, request);
  }

  @Override
  protected ResponseEntity<Object> handleHttpMessageNotReadable(
      HttpMessageNotReadableException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    ProblemDetail problem =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.BAD_REQUEST,
            "El cuerpo no es un JSON válido o contiene un valor de tipo incorrecto.");
    return respond(ex, problem, headers, request);
  }

  /** Punto único por el que pasa toda respuesta de error: completa los campos comunes. */
  @Override
  protected ResponseEntity<Object> createResponseEntity(
      Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
    if (body instanceof ProblemDetail problem) {
      Map<String, Object> properties = problem.getProperties();
      if (properties == null || !properties.containsKey(ERROR_CODE)) {
        HttpStatus status = HttpStatus.resolve(statusCode.value());
        classify(problem, status == null ? "HTTP_" + statusCode.value() : status.name());
      }
      if (request instanceof ServletWebRequest servletRequest) {
        problem.setInstance(instanceOf(servletRequest.getRequest().getRequestURI()));
      }
      problem.setProperty("traceId", currentTraceId());
      problem.setProperty("timestamp", OffsetDateTime.now(clock));
    }
    return super.createResponseEntity(body, headers, statusCode, request);
  }

  private ResponseEntity<Object> invalidFields(
      Exception ex, List<InvalidField> errors, HttpHeaders headers, WebRequest request) {
    ProblemDetail problem =
        ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, INVALID_FIELDS);
    problem.setProperty("errors", errors);
    return respond(ex, problem, headers, request);
  }

  private ResponseEntity<Object> respond(
      Exception ex, ProblemDetail problem, HttpHeaders headers, WebRequest request) {
    return handleExceptionInternal(
        ex, problem, headers, HttpStatusCode.valueOf(problem.getStatus()), request);
  }

  private static ProblemDetail problem(HttpStatus status, String errorCode, String detail) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    classify(problem, errorCode);
    return problem;
  }

  private static void classify(ProblemDetail problem, String errorCode) {
    String slug = errorCode.toLowerCase(Locale.ROOT).replace('_', '-');
    problem.setType(URI.create(TYPE_PREFIX + slug));
    problem.setProperty(ERROR_CODE, errorCode);
  }

  /** Ruta de la petición; la raíz si no es un URI válido, como {@code //}. */
  private static URI instanceOf(String requestUri) {
    try {
      return URI.create(requestUri);
    } catch (IllegalArgumentException invalid) {
      return URI.create("/");
    }
  }

  private String currentTraceId() {
    Span span = tracer.currentSpan();
    return span == null ? NO_TRACE : span.context().traceId();
  }

  private record InvalidField(String field, String message) {}

  private record LimitContext(
      Channel channelId,
      BigDecimal requestedAmount,
      BigDecimal dailyLimit,
      BigDecimal perOperationLimit,
      BigDecimal dailyConsumed,
      BigDecimal remainingDailyLimit) {

    static LimitContext of(TransferRejection rejection) {
      return new LimitContext(
          rejection.channelId(),
          rejection.requestedAmount(),
          rejection.limits().dailyLimit(),
          rejection.limits().perOperationLimit(),
          rejection.dailyConsumed(),
          rejection.remainingDailyLimit());
    }
  }
}
