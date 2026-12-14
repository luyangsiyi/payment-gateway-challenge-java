package com.checkout.payment.gateway.exception;

import java.util.List;
import java.util.Map;

public class PaymentRejectedException extends RuntimeException {

  private final List<FieldError> errors;

  public PaymentRejectedException(Map<String, String> errors) {
    super("Invalid payment request was REJECTED!");
    this.errors = errors.entrySet().stream()
        .map(entry -> new FieldError(entry.getKey(), entry.getValue()))
        .toList();
  }

  public List<FieldError> getErrors() {
    return errors;
  }

  public record FieldError(String field, String message) {}
}
