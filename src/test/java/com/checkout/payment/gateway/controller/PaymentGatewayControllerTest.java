package com.checkout.payment.gateway.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.PaymentConflictException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.exception.bankException.BankUnavailableException;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@WebMvcTest(PaymentGatewayController.class)
public class PaymentGatewayControllerTest {
  private static final String REQUEST_ID = "controller-order-001";

  @Autowired
  private MockMvc mvc;

  @MockBean
  private PaymentGatewayService service;

  @Test
  public void whenPaymentWithIdExistsThenCorrectPaymentIsReturned() throws Exception {
    GetPaymentResponse payment = new GetPaymentResponse();
    payment.setId(UUID.randomUUID());
    payment.setAmount(10);
    payment.setCurrency("USD");
    payment.setStatus(PaymentStatus.AUTHORIZED);
    payment.setExpiryMonth(12);
    payment.setExpiryYear(2024);
    payment.setCardNumberLastFour(4321);
    when(service.getPaymentById(payment.getId())).thenReturn(payment);

    mvc.perform(get("/payment/{id}", payment.getId()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(payment.getStatus().getName()))
        .andExpect(jsonPath("$.cardNumberLastFour").value(payment.getCardNumberLastFour()))
        .andExpect(jsonPath("$.expiryMonth").value(payment.getExpiryMonth()))
        .andExpect(jsonPath("$.expiryYear").value(payment.getExpiryYear()))
        .andExpect(jsonPath("$.currency").value(payment.getCurrency()))
        .andExpect(jsonPath("$.amount").value(payment.getAmount()));
  }

  @Test
  public void whenPaymentWithIdDoesNotExistThen404IsReturned() throws Exception {
    UUID id = UUID.randomUUID();
    when(service.getPaymentById(id)).thenThrow(new EventProcessingException("Invalid ID"));

    mvc.perform(get("/payment/{id}", id))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.message").value("Page not found"));
  }

  @ParameterizedTest
  @CsvSource({"7, AUTHORIZED", "8, DECLINED"})
  public void processPaymentReturnsTheBankDecision(int lastFour, PaymentStatus decision) throws Exception {
    PostPaymentResponse response = response(lastFour, decision);
    when(service.processPayment(any(PostPaymentRequest.class))).thenReturn(response);

    submit(lastFour, 100, 2030, "GBP")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(response.getId().toString()))
        .andExpect(jsonPath("$.postRequestId").value(REQUEST_ID))
        .andExpect(jsonPath("$.cardNumberLastFour").value(lastFour))
        .andExpect(jsonPath("$.status").value(decision.getName()))
        .andExpect(jsonPath("$.cvv").doesNotExist())
        .andExpect(jsonPath("$.card_number").doesNotExist())
        .andExpect(jsonPath("$.cardNumber").doesNotExist());

    ArgumentCaptor<PostPaymentRequest> captor = ArgumentCaptor.forClass(PostPaymentRequest.class);
    verify(service).processPayment(captor.capture());
    assertEquals(REQUEST_ID, captor.getValue().getRequestId());
    assertEquals(lastFour, Integer.parseInt(captor.getValue().getCardNumber().substring(12)));
  }

  @Test
  public void processPaymentReturns503ForZeroEndingWhenTheBankIsUnavailable() throws Exception {
    when(service.processPayment(any(PostPaymentRequest.class))).thenThrow(new BankUnavailableException());

    submit(0, 100, 2030, "GBP")
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.message").value("Bank is unavailable"))
        .andExpect(jsonPath("$.status").doesNotExist());
  }

  @ParameterizedTest
  @CsvSource({
      "2029, GBP, expiry_month, card is expired",
      "2030, CAD, currency, 'must be one of GBP, USD, EUR'"
  })
  public void processPaymentReturnsRejectedForInvalidRequests(int expiryYear, String currency,
      String field, String message) throws Exception {
    when(service.processPayment(any(PostPaymentRequest.class)))
        .thenThrow(new PaymentRejectedException(Map.of(field, message)));

    submit(7, 100, expiryYear, currency)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value("Rejected"))
        .andExpect(jsonPath("$.errors[0].field").value(field))
        .andExpect(jsonPath("$.errors[0].message").value(message));
  }

  @Test
  public void processPaymentReturnsTheSameResponseForAnIdenticalRetry() throws Exception {
    PostPaymentResponse response = response(7, PaymentStatus.AUTHORIZED);
    when(service.processPayment(any(PostPaymentRequest.class))).thenReturn(response);

    String first = submit(7, 100, 2030, "GBP").andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    String retry = submit(7, 100, 2030, "GBP").andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();

    assertEquals(first, retry);
  }

  @Test
  public void processPaymentReturnsConflictForAChangedAmount() throws Exception {
    PostPaymentResponse response = response(7, PaymentStatus.AUTHORIZED);
    when(service.processPayment(any(PostPaymentRequest.class)))
        .thenReturn(response)
        .thenThrow(new PaymentConflictException("REQUEST_ID_CONFLICT", "Payment fields changed"));

    submit(7, 100, 2030, "GBP").andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Authorized"));
    submit(7, 101, 2030, "GBP").andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("REQUEST_ID_CONFLICT"));

    ArgumentCaptor<PostPaymentRequest> captor = ArgumentCaptor.forClass(PostPaymentRequest.class);
    verify(service, times(2)).processPayment(captor.capture());
    assertEquals(List.of(100, 101), captor.getAllValues().stream().map(PostPaymentRequest::getAmount).toList());
  }

  private ResultActions submit(int lastFour, int amount, int expiryYear, String currency) throws Exception {
    return mvc.perform(post("/payment").contentType(MediaType.APPLICATION_JSON).content("""
        {"request_id":"%s","card_number":"222240534324%04d","expiry_month":12,"expiry_year":%d,
         "currency":"%s","amount":%d,"cvv":"123"}
        """.formatted(REQUEST_ID, lastFour, expiryYear, currency, amount)));
  }

  private PostPaymentResponse response(int lastFour, PaymentStatus decision) {
    PostPaymentResponse response = new PostPaymentResponse();
    response.setId(UUID.randomUUID());
    response.setPostRequestId(REQUEST_ID);
    response.setCardNumberLastFour(lastFour);
    response.setStatus(decision);
    response.setAmount(100);
    return response;
  }
}
