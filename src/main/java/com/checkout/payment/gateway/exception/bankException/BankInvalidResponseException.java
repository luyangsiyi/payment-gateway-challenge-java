package com.checkout.payment.gateway.exception.bankException;

import com.checkout.payment.gateway.exception.EventProcessingException;
import org.springframework.http.HttpStatus;

public class BankInvalidResponseException extends EventProcessingException {
  public BankInvalidResponseException() {
    super(HttpStatus.BAD_GATEWAY, "INVALID_BANK_RESPONSE", "Bank did not return a valid decision");
  }
}
