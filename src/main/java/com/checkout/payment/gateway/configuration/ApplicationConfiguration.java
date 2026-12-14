package com.checkout.payment.gateway.configuration;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.validator.PaymentRequestValidator;
import com.checkout.payment.gateway.validator.PaymentRequestValidator.RequestDeserializer;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

@Configuration
public class ApplicationConfiguration {

  @Bean
  public RestTemplate restTemplate(RestTemplateBuilder builder) {
    return builder
        .setConnectTimeout(Duration.ofMillis(10000))
        .setReadTimeout(Duration.ofMillis(10000))
        .build();
  }
  @Bean
  public Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  public Jackson2ObjectMapperBuilderCustomizer paymentJson(PaymentRequestValidator validator) {
    return builder -> builder
        .featuresToEnable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION,
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .deserializerByType(PostPaymentRequest.class, new RequestDeserializer(validator));
  }
}
