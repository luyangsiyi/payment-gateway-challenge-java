package com.checkout.payment.gateway.client;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.bankException.BankInvalidResponseException;
import com.checkout.payment.gateway.exception.bankException.BankTimeoutException;
import com.checkout.payment.gateway.exception.bankException.BankUnavailableException;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.SocketTimeoutException;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpServerErrorException.GatewayTimeout;
import org.springframework.web.client.HttpServerErrorException.ServiceUnavailable;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

@Component
public class AcquiringBankClient {

  private final RestTemplate restTemplate;
  private final ObjectMapper objectMapper;
  private final String paymentUrl;

  public AcquiringBankClient(RestTemplate restTemplate, ObjectMapper objectMapper,
                             @Value("${bank.base-url:http://localhost:8080}") String baseUrl) {
    this.restTemplate = restTemplate;
    this.objectMapper = objectMapper;
    this.paymentUrl = baseUrl.replaceFirst("/+$", "") + "/payments";
  }

  public PaymentStatus submitPayment(PostPaymentRequest request) {
    BankRequest payload = toBankRequest(request);
    try {
      // TODO: [Future Enhancement] Enforce a rate limit to avoid overwhelming the bank
      ResponseEntity<String> response = restTemplate.postForEntity(paymentUrl, payload, String.class);
      if (response.getStatusCode() != HttpStatus.OK || !response.hasBody()) {
        throw new BankInvalidResponseException();
      }
      JsonNode body = objectMapper.readTree(response.getBody());
      if (body == null || !body.isObject()) {
        throw new BankInvalidResponseException();
      }
      JsonNode authorized = body.path("authorized");
      JsonNode code = body.path("authorization_code");
      if (!authorized.isBoolean() || !code.isTextual() || (authorized.booleanValue() && code.textValue().isBlank())) {
        throw new BankInvalidResponseException();
      }
      return authorized.booleanValue() ? PaymentStatus.AUTHORIZED : PaymentStatus.DECLINED;
    } catch (ResourceAccessException exception) {
      Throwable cause = exception.getMostSpecificCause();
      if (cause instanceof SocketTimeoutException
          && !"connect timed out".equalsIgnoreCase(cause.getMessage())) {
        throw new BankTimeoutException();
      }
      throw new BankUnavailableException();
    } catch (ServiceUnavailable exception) {
      throw new BankUnavailableException();
    } catch (GatewayTimeout exception) {
      throw new BankTimeoutException();
    } catch (RestClientException | JsonProcessingException exception) {
      throw new BankInvalidResponseException();
    }
  }

  private BankRequest toBankRequest(PostPaymentRequest request) {
    // TODO: [Future Enhancement] Send a bank-supported token or payment-session reference over TLS for queued authorizations.
    String expiry = String.format(Locale.ROOT, "%02d/%04d",
        request.getExpiryMonth(), request.getExpiryYear());
    return new BankRequest(request.getCardNumber(), expiry, request.getCurrency(), request.getAmount(),
        request.getCvv());
  }

  public record BankRequest(@JsonProperty("card_number") String cardNumber,
      @JsonProperty("expiry_date") String expiry, String currency, int amount, String cvv) {

    @Override
    public String toString() {
      return "BankRequest[card details redacted]";
    }
  }
}
