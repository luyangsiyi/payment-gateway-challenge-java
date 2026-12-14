package com.checkout.payment.gateway.exception.bankException;

import com.checkout.payment.gateway.exception.EventProcessingException;
import org.springframework.http.HttpStatus;

public class BankUnavailableException extends EventProcessingException {
  public BankUnavailableException() {
    super(HttpStatus.SERVICE_UNAVAILABLE, "BANK_UNAVAILABLE", "Bank is unavailable");
  }
}
