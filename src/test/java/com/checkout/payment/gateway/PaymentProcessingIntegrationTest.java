package com.checkout.payment.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Execution(ExecutionMode.SAME_THREAD)
public class PaymentProcessingIntegrationTest {

  @Autowired
  private TestRestTemplate http;

  private int bankRequestsBefore;

  @BeforeAll
  public static void waitForBank() throws InterruptedException {
    HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    HttpRequest request = HttpRequest.newBuilder(URI.create(bankAdminEndpoint()))
        .timeout(Duration.ofSeconds(1))
        .build();
    Instant deadline = Instant.now().plusSeconds(20);
    while (Instant.now().isBefore(deadline)) {
      try {
        HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() == 200) {
          return;
        }
      } catch (IOException exception) {
        // The container may still be starting.
      }
      Thread.sleep(200);
    }
    throw new IllegalStateException("Mountebank did not start at " + bankAdminEndpoint());
  }

  @BeforeEach
  public void measureBankRequests() {
    bankRequestsBefore = bankRequestCount();
  }

  @ParameterizedTest
  @CsvSource({"7, Authorized", "8, Declined"})
  public void returnsTheBankDecisionForOddAndEvenEndings(int lastFour, String expectedStatus) {
    String requestId = "decision-" + lastFour;
    JsonNode response = expectStatus(submit(requestId, lastFour, 100, 2030, "GBP"), HttpStatus.OK);

    assertFalse(response.required("id").asText().isBlank());
    assertEquals(requestId, response.required("postRequestId").asText());
    assertEquals(expectedStatus, response.required("status").asText());
    assertEquals(lastFour, response.required("cardNumberLastFour").intValue());
    assertFalse(response.has("cvv"));
    assertFalse(response.has("authorization_code"));
    assertBankCalls(1);
  }

  @Test
  public void returnsAndReplays503ForTheZeroEnding() {
    JsonNode first = expectStatus(submit("zero-ending", 0, 100, 2030, "GBP"),
        HttpStatus.SERVICE_UNAVAILABLE);
    JsonNode replay = expectStatus(submit("zero-ending", 0, 100, 2030, "GBP"),
        HttpStatus.SERVICE_UNAVAILABLE);

    assertEquals("Bank is unavailable", first.required("message").asText());
    assertEquals(first, replay);
    assertFalse(first.has("id"));
    assertBankCalls(1);
  }

  @ParameterizedTest
  @CsvSource({
      "2029, GBP, expiry_month, card is expired",
      "2030, CAD, currency, 'must be one of GBP, USD, EUR'"
  })
  public void rejectsInvalidPaymentWithoutContactingTheBank(int expiryYear, String currency,
      String field, String message) {
    JsonNode response = expectStatus(submit("invalid-" + field, 7, 100, expiryYear, currency),
        HttpStatus.BAD_REQUEST);

    assertEquals("Rejected", response.required("status").asText());
    JsonNode error = response.required("errors").required(0);
    assertEquals(field, error.required("field").asText());
    assertEquals(message, error.required("message").asText());
    assertBankCalls(0);
  }

  @Test
  public void replaysTheOriginalResponseAndRetrievesItByPaymentId() {
    JsonNode first = expectStatus(submit("identical-retry", 7, 100, 2030, "GBP"), HttpStatus.OK);
    JsonNode replay = expectStatus(submit("identical-retry", 7, 100, 2030, "GBP"), HttpStatus.OK);
    String paymentId = first.required("id").asText();
    JsonNode retrieved = expectStatus(http.getForEntity("/payment/{id}", JsonNode.class, paymentId),
        HttpStatus.OK);

    assertEquals("Authorized", first.required("status").asText());
    assertEquals(first, replay);
    assertEquals(paymentId, retrieved.required("id").asText());
    assertEquals("identical-retry", retrieved.required("requestId").asText());
    assertEquals("Authorized", retrieved.required("status").asText());
    assertBankCalls(1);
  }

  @Test
  public void rejectsAChangedAmountAndPreservesTheOriginalResponse() {
    JsonNode first = expectStatus(submit("changed-amount", 7, 100, 2030, "GBP"), HttpStatus.OK);
    JsonNode conflict = expectStatus(submit("changed-amount", 7, 101, 2030, "GBP"),
        HttpStatus.CONFLICT);
    JsonNode replay = expectStatus(submit("changed-amount", 7, 100, 2030, "GBP"), HttpStatus.OK);

    assertEquals("Authorized", first.required("status").asText());
    assertEquals("REQUEST_ID_CONFLICT", conflict.required("code").asText());
    assertEquals(first, replay);
    assertBankCalls(1);
  }

  @ParameterizedTest
  @CsvSource({
      "502, BAD_GATEWAY, Bank did not return a valid decision",
      "504, GATEWAY_TIMEOUT, Timed out waiting for a bank decision"
  })
  public void returnsTheGatewayStatusForOtherBankFailures(int lastFour, HttpStatus expectedStatus,
      String message) {
    JsonNode response = expectStatus(submit("bank-error-" + lastFour, lastFour, 100, 2030, "GBP"),
        expectedStatus);

    assertEquals(message, response.required("message").asText());
    assertFalse(response.has("id"));
    assertBankCalls(1);
  }

  private ResponseEntity<JsonNode> submit(String requestId, int lastFour, int amount, int expiryYear,
      String currency) {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    String json = """
        {"request_id":"%s","card_number":"222240534324%04d","expiry_month":12,"expiry_year":%d,
         "currency":"%s","amount":%d,"cvv":"123"}
        """.formatted(requestId, lastFour, expiryYear, currency, amount);
    return http.postForEntity("/payment", new HttpEntity<>(json, headers), JsonNode.class);
  }

  private JsonNode expectStatus(ResponseEntity<JsonNode> response, HttpStatus status) {
    JsonNode body = response.getBody();
    assertEquals(status, response.getStatusCode(), String.valueOf(body));
    assertNotNull(body);
    return body;
  }

  private void assertBankCalls(int expected) {
    assertEquals(expected, bankRequestCount() - bankRequestsBefore, "Mountebank request count");
  }

  private int bankRequestCount() {
    ResponseEntity<JsonNode> response = http.getForEntity(bankAdminEndpoint(), JsonNode.class);
    return expectStatus(response, HttpStatus.OK).required("numberOfRequests").intValue();
  }

  private static String bankAdminEndpoint() {
    String url = System.getProperty("test.bank.admin-url");
    if (url == null || url.isBlank()) {
      throw new IllegalStateException("Run ./gradlew integrationTest to configure the Mountebank fixture");
    }
    return url.replaceFirst("/+$", "") + "/imposters/"
        + System.getProperty("test.bank.port", "8081");
  }

  @TestConfiguration
  public static class FixedClockConfiguration {
    @Bean
    @Primary
    public Clock fixedClock() {
      return Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
    }
  }
}
