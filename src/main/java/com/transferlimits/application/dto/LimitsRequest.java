package com.transferlimits.application.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

/** Límites que se quieren fijar en un canal. */
public record LimitsRequest(
    @NotNull(message = "es obligatorio")
        @DecimalMin(value = "0.01", message = "debe ser mayor o igual a 0.01")
        @Digits(
            integer = 17,
            fraction = 2,
            message = "admite hasta 17 dígitos enteros y 2 decimales")
        BigDecimal dailyLimit,
    @NotNull(message = "es obligatorio")
        @DecimalMin(value = "0.01", message = "debe ser mayor o igual a 0.01")
        @Digits(
            integer = 17,
            fraction = 2,
            message = "admite hasta 17 dígitos enteros y 2 decimales")
        BigDecimal perOperationLimit) {}
