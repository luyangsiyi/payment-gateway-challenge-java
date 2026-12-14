package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.PaymentRejectedException.FieldError;
import com.checkout.payment.gateway.model.ErrorResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class PaymentErrorResponse extends ErrorResponse {

  public final String code;
  public final PaymentStatus status;
  public final List<FieldError> errors;

  public PaymentErrorResponse(String message, PaymentStatus status,
      List<FieldError> errors) {
    this(null, message, status, errors);
  }

  public PaymentErrorResponse(String code, String message, PaymentStatus status,
      List<FieldError> errors) {
    super(message);
    this.code = code;
    this.status = status;
    this.errors = errors;
  }

}
