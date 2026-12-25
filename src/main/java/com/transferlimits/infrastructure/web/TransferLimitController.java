package com.transferlimits.infrastructure.web;

import com.transferlimits.application.dto.AccountLimitsResponse;
import com.transferlimits.application.dto.ChannelLimitsResponse;
import com.transferlimits.application.dto.LimitsRequest;
import com.transferlimits.application.dto.TransferApprovalResponse;
import com.transferlimits.application.dto.TransferValidationRequest;
import com.transferlimits.application.service.TransferLimitService;
import com.transferlimits.domain.model.Channel;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** API de límites y validación de transferencias. El contrato está en openapi.yaml. */
@RestController
@RequestMapping("/api/v1/accounts/{accountId}")
public class TransferLimitController {

  private static final String ID_PATTERN = "^[A-Za-z0-9_-]{1,64}$";
  private static final String ID_MESSAGE =
      "admite de 1 a 64 letras, números, guiones y guiones bajos";

  private final TransferLimitService service;

  public TransferLimitController(TransferLimitService service) {
    this.service = service;
  }

  /** Límites y consumo del día por canal. */
  @GetMapping("/limits")
  public AccountLimitsResponse getLimits(
      @PathVariable @Pattern(regexp = ID_PATTERN, message = ID_MESSAGE) String accountId) {
    return service.getLimits(accountId);
  }

  /** Crea o reemplaza los límites de un canal. */
  @PutMapping("/limits/{channelId}")
  public ChannelLimitsResponse putLimits(
      @PathVariable @Pattern(regexp = ID_PATTERN, message = ID_MESSAGE) String accountId,
      @PathVariable Channel channelId,
      @Valid @RequestBody LimitsRequest request) {
    return service.putLimits(accountId, channelId, request);
  }

  /** Valida una transferencia y registra su consumo si se aprueba. */
  @PostMapping("/transfer-validations")
  public TransferApprovalResponse validateTransfer(
      @PathVariable @Pattern(regexp = ID_PATTERN, message = ID_MESSAGE) String accountId,
      @RequestHeader(name = "Idempotency-Key", required = false)
          @Pattern(regexp = ID_PATTERN, message = ID_MESSAGE)
          String idempotencyKey,
      @Valid @RequestBody TransferValidationRequest request) {
    return service.validateTransfer(accountId, request, idempotencyKey);
  }
}
