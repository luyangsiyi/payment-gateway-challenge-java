package com.checkout.payment.gateway.exception;

import org.springframework.http.HttpStatus;

public class EventProcessingException extends RuntimeException {
  private final HttpStatus httpStatus;
  private final String code;

  public EventProcessingException(String message) {
    this(HttpStatus.NOT_FOUND, null, message);
  }

  public EventProcessingException(HttpStatus httpStatus, String code, String message) {
    super(message);
    this.httpStatus = httpStatus;
    this.code = code;
  }

  public HttpStatus getHttpStatus() {
    return httpStatus;
  }

  public String getCode() {
    return code;
  }
}
