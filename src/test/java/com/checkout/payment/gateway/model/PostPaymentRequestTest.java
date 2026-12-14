package com.checkout.payment.gateway.model;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

public class PostPaymentRequestTest {
  @Test
  public void omitsCvvFromTheStringRepresentation() {
    PostPaymentRequest request = new PostPaymentRequest();
    request.setCvv("8462");
    request.setCardNumber("2222405343248877");

    String representation = request.toString();

    assertFalse(representation.contains("cvv"));
    assertFalse(representation.contains("8462"));
    assertFalse(representation.contains("2222405343248877"));
  }
}
