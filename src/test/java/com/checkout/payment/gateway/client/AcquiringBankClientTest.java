package com.checkout.payment.gateway.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withGatewayTimeout;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.bankException.BankInvalidResponseException;
import com.checkout.payment.gateway.exception.bankException.BankTimeoutException;
import com.checkout.payment.gateway.exception.bankException.BankUnavailableException;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestTemplate;

class AcquiringBankClientTest {
  private static final String BANK_URL = "http://bank.local";
  private MockRestServiceServer bank;
  private AcquiringBankClient client;
  private PostPaymentRequest payment;

  @BeforeEach
  public void setUp() {
    RestTemplate restTemplate = new RestTemplate();
    bank = MockRestServiceServer.bindTo(restTemplate).build();
    client = new AcquiringBankClient(restTemplate, new ObjectMapper(), BANK_URL + "/");

    payment = new PostPaymentRequest();
    payment.setCardNumber("2222405343240007");
    payment.setExpiryMonth(2);
    payment.setExpiryYear(2030);
    payment.setCurrency("GBP");
    payment.setAmount(100);
    payment.setCvv("012");
  }

  @AfterEach
  public void verifyBankRequest() {
    bank.verify();
  }

  @ParameterizedTest
  @MethodSource("bankDecisions")
  public void sendsTheBankPayloadAndReturnsItsDecision(String lastFour, String body,
      PaymentStatus decision) {
    payment.setCardNumber("222240534324" + lastFour);
    expectBankPayment(lastFour).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    assertEquals(decision, client.submitPayment(payment));
  }

  public static Stream<Arguments> bankDecisions() {
    return Stream.of(
        Arguments.of("0007", """
            {"authorized":true,"authorization_code":"approved-123"}
            """, PaymentStatus.AUTHORIZED),
        Arguments.of("0008", """
            {"authorized":false,"authorization_code":""}
            """, PaymentStatus.DECLINED));
  }

  @Test
  public void mapsTheZeroCardEndingToBankUnavailableWhenTheBankReturns503() {
    payment.setCardNumber("2222405343240000");
    expectBankPayment("0000").andRespond(withServiceUnavailable());

    BankUnavailableException exception = assertThrowsExactly(BankUnavailableException.class, () -> client.submitPayment(payment));
    assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.getHttpStatus());
    assertEquals("BANK_UNAVAILABLE", exception.getCode());
  }

  @ParameterizedTest
  @MethodSource("bankFailures")
  public void mapsBankFailures(ResponseCreator response,
      Class<? extends EventProcessingException> expectedException, HttpStatus status, String code) {
    bank.expect(requestTo(BANK_URL + "/payments")).andRespond(response);

    EventProcessingException exception =
        assertThrowsExactly(expectedException, () -> client.submitPayment(payment));
    assertEquals(status, exception.getHttpStatus());
    assertEquals(code, exception.getCode());
  }

  public static Stream<Arguments> bankFailures() {
    return Stream.of(
        Arguments.of(withServiceUnavailable(),
            BankUnavailableException.class, HttpStatus.SERVICE_UNAVAILABLE, "BANK_UNAVAILABLE"),
        Arguments.of(withException(new ConnectException("Connection refused")),
            BankUnavailableException.class, HttpStatus.SERVICE_UNAVAILABLE, "BANK_UNAVAILABLE"),
        Arguments.of(withException(new SocketTimeoutException("connect timed out")),
            BankUnavailableException.class, HttpStatus.SERVICE_UNAVAILABLE, "BANK_UNAVAILABLE"),
        Arguments.of(withException(new SocketTimeoutException("Read timed out")),
            BankTimeoutException.class, HttpStatus.GATEWAY_TIMEOUT, "BANK_TIMEOUT"),
        Arguments.of(withGatewayTimeout(),
            BankTimeoutException.class, HttpStatus.GATEWAY_TIMEOUT, "BANK_TIMEOUT"),
        Arguments.of(withBadRequest(),
            BankInvalidResponseException.class, HttpStatus.BAD_GATEWAY, "INVALID_BANK_RESPONSE"),
        Arguments.of(withSuccess("{", MediaType.APPLICATION_JSON),
            BankInvalidResponseException.class, HttpStatus.BAD_GATEWAY, "INVALID_BANK_RESPONSE"),
        Arguments.of(withSuccess("""
            {"authorized":true,"authorization_code":""}
            """, MediaType.APPLICATION_JSON),
            BankInvalidResponseException.class, HttpStatus.BAD_GATEWAY, "INVALID_BANK_RESPONSE"));
  }

  private ResponseActions expectBankPayment(String lastFour) {
    return bank.expect(requestTo(BANK_URL + "/payments"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(content().json("""
            {"card_number":"222240534324%s","expiry_date":"02/2030",
             "currency":"GBP","amount":100,"cvv":"012"}
            """.formatted(lastFour), true));
  }
}
