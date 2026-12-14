package com.checkout.payment.gateway.exception;

public class PaymentConflictException extends RuntimeException {
  private final String code;

  public PaymentConflictException(String code, String message) {
    super(message);
    this.code = code;
  }

  public String getCode() {
    return code;
  }
}
