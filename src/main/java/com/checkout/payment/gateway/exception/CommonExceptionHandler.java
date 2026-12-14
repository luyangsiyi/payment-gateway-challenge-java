package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.PaymentRejectedException.FieldError;
import com.checkout.payment.gateway.model.ErrorResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

@ControllerAdvice
public class CommonExceptionHandler {

  @ExceptionHandler(PaymentRejectedException.class)
  public ResponseEntity<ErrorResponse> handleValidation(PaymentRejectedException exception) {
    return ResponseEntity.badRequest().body(new PaymentErrorResponse(
        exception.getMessage(), PaymentStatus.REJECTED, exception.getErrors()));
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<ErrorResponse> handleMalformedPayment(HttpMessageNotReadableException exception) {
    if (exception.getMostSpecificCause() instanceof PaymentRejectedException validationException) {
      return handleValidation(validationException);
    }
    return handleValidation(new PaymentRejectedException(Map.of("body", "must be a valid JSON object")));
  }

  @ExceptionHandler(PaymentConflictException.class)
  public ResponseEntity<ErrorResponse> handleConflict(PaymentConflictException exception) {
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .body(new PaymentErrorResponse(exception.getCode(), exception.getMessage(), null, null));
  }

  @ExceptionHandler(EventProcessingException.class)
  public ResponseEntity<ErrorResponse> handleProcessing(EventProcessingException exception) {
    if (exception.getHttpStatus() == HttpStatus.NOT_FOUND) {
      return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponse("Page not found"));
    }
    return ResponseEntity.status(exception.getHttpStatus())
        .body(new PaymentErrorResponse(exception.getMessage(), null, null));
  }

}
