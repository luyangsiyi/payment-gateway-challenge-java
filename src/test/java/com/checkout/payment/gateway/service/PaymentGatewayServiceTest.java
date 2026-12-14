package com.checkout.payment.gateway.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.checkout.payment.gateway.client.AcquiringBankClient;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.PaymentConflictException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.exception.PaymentRejectedException.FieldError;
import com.checkout.payment.gateway.exception.bankException.BankUnavailableException;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.validator.PaymentRequestValidator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;

public class PaymentGatewayServiceTest {
  private AcquiringBankClient bankClient;
  private PaymentsRepository repository;
  private PaymentGatewayService service;

  @BeforeEach
  public void setUp() {
    Clock clock = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
    bankClient = mock(AcquiringBankClient.class);
    repository = new PaymentsRepository();
    service = new PaymentGatewayService(repository, new PaymentRequestValidator(clock), bankClient);
  }

  @ParameterizedTest
  @CsvSource({"7, AUTHORIZED", "8, DECLINED"})
  public void savesTheBankDecision(int lastFour, PaymentStatus decision) {
    PostPaymentRequest request = payment(lastFour, 100);
    when(bankClient.submitPayment(request)).thenReturn(decision);

    PostPaymentResponse response = service.processPayment(request);

    assertNotNull(response.getId());
    assertEquals(decision, response.getStatus());
    assertEquals(lastFour, response.getCardNumberLastFour());
    assertEquals(request.getRequestId(), response.getPostRequestId());
    assertEquals(response.getId(), repository.getByRequestId(request.getRequestId()).orElseThrow().getId());
    verify(bankClient).submitPayment(request);
  }

  @Test
  public void recordsAndReplaysBankUnavailableForZeroEnding() {
    PostPaymentRequest request = payment(0, 100);
    BankUnavailableException failure = new BankUnavailableException();
    when(bankClient.submitPayment(request)).thenThrow(failure);

    BankUnavailableException first = assertThrowsExactly(
        BankUnavailableException.class, () -> service.processPayment(request));
    BankUnavailableException retry = assertThrowsExactly(
        BankUnavailableException.class, () -> service.processPayment(payment(0, 100)));

    assertEquals(HttpStatus.SERVICE_UNAVAILABLE, first.getHttpStatus());
    assertSame(first, retry);
    assertTrue(repository.getByRequestId(request.getRequestId()).isEmpty());
    verify(bankClient).submitPayment(any(PostPaymentRequest.class));
  }

  @ParameterizedTest
  @CsvSource({
      "2029, GBP, expiry_month, card is expired",
      "2030, CAD, currency, 'must be one of GBP, USD, EUR'"
  })
  public void rejectsInvalidPaymentBeforeCallingTheBank(int expiryYear, String currency,
      String expectedField, String expectedMessage) {
    PostPaymentRequest request = payment(7, 100);
    request.setExpiryYear(expiryYear);
    request.setCurrency(currency);

    PaymentRejectedException exception = assertThrowsExactly(
        PaymentRejectedException.class, () -> service.processPayment(request));

    assertEquals(List.of(new FieldError(expectedField, expectedMessage)), exception.getErrors());
    assertTrue(repository.getByRequestId(request.getRequestId()).isEmpty());
    assertTrue(repository.getSubmissionClaim(request.getRequestId()).isEmpty());
    verifyNoInteractions(bankClient);
  }

  @Test
  public void replaysAnIdenticalRequestWithTheOriginalPaymentId() {
    when(bankClient.submitPayment(any(PostPaymentRequest.class))).thenReturn(PaymentStatus.AUTHORIZED);

    PostPaymentResponse first = service.processPayment(payment(7, 100));
    PostPaymentResponse retry = service.processPayment(payment(7, 100));

    assertEquals(first.getId(), retry.getId());
    assertEquals(PaymentStatus.AUTHORIZED, retry.getStatus());
    verify(bankClient).submitPayment(any(PostPaymentRequest.class));
  }

  @Test
  public void rejectsADifferentCardWithTheSameLastFourUnderTheSameRequestId() {
    when(bankClient.submitPayment(any(PostPaymentRequest.class))).thenReturn(PaymentStatus.AUTHORIZED);
    service.processPayment(payment(7, 100));
    PostPaymentRequest differentCard = payment(7, 100);
    differentCard.setCardNumber("3333405343240007");

    PaymentConflictException conflict = assertThrowsExactly(
        PaymentConflictException.class, () -> service.processPayment(differentCard));

    assertEquals("REQUEST_ID_CONFLICT", conflict.getCode());
    verify(bankClient).submitPayment(any(PostPaymentRequest.class));
  }

  @Test
  public void rejectsChangingTheAmountUnderTheSameRequestId() {
    when(bankClient.submitPayment(any(PostPaymentRequest.class))).thenReturn(PaymentStatus.AUTHORIZED);
    PostPaymentResponse first = service.processPayment(payment(7, 100));

    PaymentConflictException conflict = assertThrowsExactly(
        PaymentConflictException.class, () -> service.processPayment(payment(7, 101)));

    assertEquals("REQUEST_ID_CONFLICT", conflict.getCode());
    assertEquals(100, repository.get(first.getId()).orElseThrow().getAmount());
    verify(bankClient).submitPayment(any(PostPaymentRequest.class));
  }

  @Test
  public void rejectsAConcurrentRetryWhileTheBankCallIsInProgress() throws Exception {
    CountDownLatch enteredBank = new CountDownLatch(1);
    CountDownLatch releaseBank = new CountDownLatch(1);
    when(bankClient.submitPayment(any(PostPaymentRequest.class))).thenAnswer(call -> {
      enteredBank.countDown();
      assertTrue(releaseBank.await(5, TimeUnit.SECONDS), "The bank call was not released");
      return PaymentStatus.AUTHORIZED;
    });

    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<PostPaymentResponse> first = executor.submit(() -> service.processPayment(payment(7, 100)));
      assertTrue(enteredBank.await(5, TimeUnit.SECONDS), "The first request did not reach the bank");

      PaymentConflictException conflict = assertThrowsExactly(
          PaymentConflictException.class, () -> service.processPayment(payment(7, 100)));
      assertEquals("REQUEST_IN_PROGRESS", conflict.getCode());

      releaseBank.countDown();
      assertEquals(PaymentStatus.AUTHORIZED, first.get(5, TimeUnit.SECONDS).getStatus());
      verify(bankClient).submitPayment(any(PostPaymentRequest.class));
    } finally {
      releaseBank.countDown();
      executor.shutdownNow();
    }
  }

  private PostPaymentRequest payment(int lastFour, int amount) {
    PostPaymentRequest request = new PostPaymentRequest();
    request.setRequestId("service-order-001");
    request.setCardNumber("222240534324" + String.format("%04d", lastFour));
    request.setExpiryMonth(12);
    request.setExpiryYear(2030);
    request.setCurrency("GBP");
    request.setAmount(amount);
    request.setCvv("123");
    return request;
  }
}
