package com.checkout.payment.gateway.validator;

import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.time.Clock;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class PaymentRequestValidator {
  private static final Set<String> CURRENCIES = Set.of("GBP", "USD", "EUR");
  private final Clock clock;

  public PaymentRequestValidator(Clock clock) {
    this.clock = clock;
  }

  public Map<String, String> validate(PostPaymentRequest request) {
    if (request == null) {
      return Map.of("body", "is required");
    }
    Map<String, String> errors = new LinkedHashMap<>();
    collectFieldErrors(request, errors);
    if (!errors.isEmpty()) {
      collectExpiryError(request, errors);
    }
    return errors;
  }

  public Map<String, String> validateExpiry(PostPaymentRequest request) {
    Map<String, String> errors = new LinkedHashMap<>();
    collectExpiryError(request, errors);
    return errors;
  }

  private void collectExpiryError(PostPaymentRequest request, Map<String, String> errors) {
    if (!errors.containsKey("expiry_month") && !errors.containsKey("expiry_year")
        && YearMonth.of(request.getExpiryYear(), request.getExpiryMonth())
            .isBefore(YearMonth.now(clock))) {
      errors.put("expiry_month", "card is expired");
    }
  }

  private static void collectFieldErrors(PostPaymentRequest request, Map<String, String> errors) {
    if (request.getRequestId() == null || request.getRequestId().isBlank()) {
      errors.putIfAbsent("request_id", "must be a nonblank string");
    }
    checkDigits(errors, "card_number", request.getCardNumber(), 14, 19);
    checkDigits(errors, "cvv", request.getCvv(), 3, 4);
    checkRange(errors, "expiry_month", request.getExpiryMonth(), 1, 12);
    checkRange(errors, "expiry_year", request.getExpiryYear(), 1, 9999);
    checkRange(errors, "amount", request.getAmount(), 1, Integer.MAX_VALUE);
    if (request.getCurrency() == null || !CURRENCIES.contains(request.getCurrency())) {
      errors.putIfAbsent("currency", "must be one of GBP, USD, EUR");
    }
  }

  private static void checkDigits(Map<String, String> errors, String field, String value,
      int min, int max) {
    if (value == null || !value.matches("[0-9]{" + min + "," + max + "}")) {
      errors.putIfAbsent(field, "must contain " + min + "–" + max + " digits");
    }
  }

  private static void checkRange(Map<String, String> errors, String field, int value, int min, int max) {
    if (value < min || value > max) {
      errors.putIfAbsent(field, "must be between " + min + " and " + max);
    }
  }

  public static class RequestDeserializer extends JsonDeserializer<PostPaymentRequest> {
    private final PaymentRequestValidator validator;

    public RequestDeserializer(PaymentRequestValidator validator) {
      this.validator = validator;
    }

    @Override
    public PostPaymentRequest deserialize(JsonParser parser, DeserializationContext context)
        throws IOException {
      JsonNode body = parser.readValueAsTree();
      if (body == null || !body.isObject()) {
        throw new PaymentRejectedException(Map.of("body", "must be a JSON object"));
      }
      Map<String, String> errors = new LinkedHashMap<>();
      PostPaymentRequest request = decode(body, errors);
      if (!errors.isEmpty()) {
        collectFieldErrors(request, errors);
        validator.collectExpiryError(request, errors);
        throw new PaymentRejectedException(errors);
      }
      return request;
    }

    private PostPaymentRequest decode(JsonNode body, Map<String, String> errors) {
      PostPaymentRequest request = new PostPaymentRequest();
      request.setRequestId(text(body, "request_id", errors));
      request.setCardNumber(text(body, "card_number", errors));
      request.setExpiryMonth(integer(body, "expiry_month", errors));
      request.setExpiryYear(integer(body, "expiry_year", errors));
      request.setAmount(integer(body, "amount", errors));
      request.setCvv(text(body, "cvv", errors));
      request.setCurrency(text(body, "currency", errors));
      return request;
    }

    private String text(JsonNode body, String field, Map<String, String> errors) {
      JsonNode value = body.path(field);
      if (!value.isTextual()) {
        errors.put(field, "must be a JSON string");
      }
      return value.textValue();
    }

    private int integer(JsonNode body, String field, Map<String, String> errors) {
      JsonNode value = body.path(field);
      if (!value.isIntegralNumber() || !value.canConvertToInt()) {
        errors.put(field, "must be a JSON integer in the supported range");
      }
      return value.intValue();
    }
  }
}
