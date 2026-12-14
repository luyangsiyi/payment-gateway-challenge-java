package com.checkout.payment.gateway.validator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.exception.PaymentRejectedException.FieldError;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.validator.PaymentRequestValidator.RequestDeserializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

public class PaymentRequestValidatorTest {
  private final PaymentRequestValidator validator = new PaymentRequestValidator(
      Clock.fixed(Instant.parse("2030-01-31T23:59:59Z"), ZoneOffset.UTC));
  private PostPaymentRequest payment;

  @BeforeEach
  public void setUp() {
    payment = new PostPaymentRequest();
    payment.setRequestId("validator-test");
    payment.setCardNumber("2222405343240007");
    payment.setExpiryMonth(2);
    payment.setExpiryYear(2030);
    payment.setCurrency("GBP");
    payment.setAmount(100);
    payment.setCvv("123");
  }

  @Test
  public void reportsMissingBody() {
    assertEquals(Map.of("body", "is required"), validator.validate(null));
  }

  @ParameterizedTest
  @ValueSource(strings = {"GBP", "USD", "EUR"})
  public void acceptsSupportedCurrencies(String currency) {
    payment.setCurrency(currency);

    assertTrue(validator.validate(payment).isEmpty());
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "gbp", "CAD"})
  public void rejectsUnsupportedCurrency(String currency) {
    payment.setCurrency(currency);

    assertEquals(Map.of("currency", "must be one of GBP, USD, EUR"), validator.validate(payment));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" \t"})
  public void rejectsMissingOrBlankRequestId(String requestId) {
    payment.setRequestId(requestId);

    assertEquals(Map.of("request_id", "must be a nonblank string"), validator.validate(payment));
  }

  @Test
  public void returnsAllFieldErrorsTogether() {
    payment.setRequestId("");
    payment.setCardNumber("invalid");
    payment.setExpiryMonth(13);
    payment.setExpiryYear(0);
    payment.setCurrency("CAD");
    payment.setAmount(0);
    payment.setCvv("10000");

    assertEquals(Map.of(
        "request_id", "must be a nonblank string",
        "card_number", "must contain 14–19 digits",
        "expiry_month", "must be between 1 and 12",
        "expiry_year", "must be between 1 and 9999",
        "currency", "must be one of GBP, USD, EUR",
        "amount", "must be between 1 and 2147483647",
        "cvv", "must contain 3–4 digits"), validator.validate(payment));
  }

  @ParameterizedTest
  @CsvSource({"00000000000000, 000, 1", "9999999999999999999, 9999, 2147483647"})
  public void acceptsInclusiveNumericBoundaries(String cardNumber, String cvv, int amount) {
    payment.setCardNumber(cardNumber);
    payment.setCvv(cvv);
    payment.setAmount(amount);

    assertTrue(validator.validate(payment).isEmpty());
  }

  @ParameterizedTest
  @CsvSource({"2029, 12, true", "2030, 1, false", "2030, 2, false"})
  public void validatesExpiryAtTheMonthBoundary(int year, int month, boolean expired) {
    payment.setExpiryYear(year);
    payment.setExpiryMonth(month);

    assertTrue(validator.validate(payment).isEmpty());
    Map<String, String> expectedErrors = expired ? Map.of("expiry_month", "card is expired") : Map.of();
    assertEquals(expectedErrors, validator.validateExpiry(payment));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"1234567890123", "12345678901234567890", "222240534324887x",
      "2222 405343248877", "２２２２４０５３４３２４８８７７"})
  public void rejectsInvalidCardNumbers(String cardNumber) {
    payment.setCardNumber(cardNumber);
    assertTrue(validator.validate(payment).containsKey("card_number"));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"0", "12", "12345", "12a", " 123", "１２３"})
  public void rejectsInvalidCvvs(String cvv) {
    payment.setCvv(cvv);
    assertTrue(validator.validate(payment).containsKey("cvv"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"123", "1234", "000", "012", "0001"})
  public void acceptsThreeOrFourDigitCvvs(String cvv) {
    payment.setCvv(cvv);
    assertTrue(validator.validate(payment).isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "{\"card_number\":2222405343248877,\"cvv\":\"123\"}",
      "{\"card_number\":\"2222405343248877\",\"cvv\":123}"
  })
  public void rejectsNumericCardDetailsDuringDecoding(String fields) {
    ObjectMapper mapper = new ObjectMapper().registerModule(new SimpleModule()
        .addDeserializer(PostPaymentRequest.class, new RequestDeserializer(validator)));
    assertThrowsExactly(PaymentRejectedException.class,
        () -> mapper.readValue(fields, PostPaymentRequest.class));
  }

  @Test
  public void deserializerReportsMissingAndInvalidFieldsTogether() {
    ObjectMapper mapper = new ObjectMapper().registerModule(new SimpleModule()
        .addDeserializer(PostPaymentRequest.class, new RequestDeserializer(validator)));
    String body = """
        {"request_id":"validator-test","expiry_month":2,"expiry_year":2030,
         "currency":"CAD","amount":"100","cvv":"123"}
        """;

    PaymentRejectedException exception = assertThrowsExactly(PaymentRejectedException.class,
        () -> mapper.readValue(body, PostPaymentRequest.class));
    assertEquals(List.of(
        new FieldError("card_number", "must be a JSON string"),
        new FieldError("amount", "must be a JSON integer in the supported range"),
        new FieldError("currency", "must be one of GBP, USD, EUR")), exception.getErrors());
  }
}
