package com.checkout.payment.gateway.exception.bankException;

import com.checkout.payment.gateway.exception.EventProcessingException;
import org.springframework.http.HttpStatus;

public class BankTimeoutException extends EventProcessingException {
  public BankTimeoutException() {
    super(HttpStatus.GATEWAY_TIMEOUT, "BANK_TIMEOUT", "Timed out waiting for a bank decision");
  }
}
