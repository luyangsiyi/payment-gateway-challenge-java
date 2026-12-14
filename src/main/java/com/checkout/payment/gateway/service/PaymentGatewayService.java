package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.client.AcquiringBankClient;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.PaymentConflictException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.model.SubmissionClaim;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.validator.PaymentRequestValidator;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class PaymentGatewayService {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayService.class);

  private static final String HMAC_ALGORITHM = "HmacSHA256";

  private final PaymentsRepository paymentsRepository;
  private final PaymentRequestValidator paymentRequestValidator;
  private final AcquiringBankClient acquiringBankClient;
  private final SecretKey fingerprintKey = generateFingerprintKey();

  public PaymentGatewayService(PaymentsRepository paymentsRepository,
      PaymentRequestValidator paymentRequestValidator, AcquiringBankClient acquiringBankClient) {
    this.paymentsRepository = paymentsRepository;
    this.paymentRequestValidator = paymentRequestValidator;
    this.acquiringBankClient = acquiringBankClient;
  }

  public GetPaymentResponse getPaymentById(UUID id) {
    LOG.debug("Requesting access to to payment with ID {}", id);
    PostPaymentResponse postPaymentResponse = paymentsRepository.get(id).orElseThrow(() -> new EventProcessingException("Invalid ID"));
    return convertToGetPaymentResponse(postPaymentResponse);
  }

  public PostPaymentResponse processPayment(PostPaymentRequest postPaymentRequest) {
    // Step 1: validate the request
    Map<String, String> validateErrors = paymentRequestValidator.validate(postPaymentRequest);
    if (!validateErrors.isEmpty()) {
      throw new PaymentRejectedException(validateErrors);
    }
    // Step 2: look for a saved response and checking the submission claim
    String requestId = postPaymentRequest.getRequestId();
    Optional<PostPaymentResponse> existingResponse = paymentsRepository.getByRequestId(requestId);
    Optional<SubmissionClaim> existingClaim = paymentsRepository.getSubmissionClaim(requestId);
    if (existingResponse.isPresent() || existingClaim.isPresent()) {
      return replay(requestId, fingerprint(postPaymentRequest), existingClaim);
    }
    // Step 3: continue with new request
    // TODO: [Future Enhancement] Persist the payment attempt and outbox entry before acknowledging the merchant.
    //  Use a durable queue and idempotent workers to recover unacknowledged work after a crash.
    return submit(postPaymentRequest);
  }

  private PostPaymentResponse replay(String requestId, String requestFingerprint, Optional<SubmissionClaim> existingClaim) {
    // The original fingerprint is required to verify that this is the same request.
    SubmissionClaim claim = existingClaim.orElse(null);
    if (claim == null || !claim.getFingerprint().equals(requestFingerprint)) {
      throw new PaymentConflictException("REQUEST_ID_CONFLICT",
          "request_id is already associated with different payment fields");
    }

    // The first submission may have saved its response since the duplicate check.
    Optional<PostPaymentResponse> savedResponse = paymentsRepository.getByRequestId(requestId);
    if (savedResponse.isPresent()) {
      LOG.info("Replay the request with same request id {} and fingerprint and return the previous response", requestId);
      return savedResponse.get();
    }

    // Replay a recorded failure without sending another request to the bank.
    EventProcessingException failure = claim.getFailure();
    if (failure != null) {
      // TODO: [Future Enhancement] Classify bank failures before replaying them. Return definitive failures as recorded.
      //  Allow merchant to retry transient failures with same request id only when the first call had no effect or the bank guarantees
      //  deduplication with the original bank idempotency key. Need to align with both merchant and bank.
      throw failure;
    }

    throw new PaymentConflictException("REQUEST_IN_PROGRESS", "Payment with the same request is still in progress");
  }

  private PostPaymentResponse submit(PostPaymentRequest postPaymentRequest) {
    String requestId = postPaymentRequest.getRequestId();
    // Check current expiry again to avoid the scenario that the card is not expired in Step 1 validation stage but expired in submission
    Map<String, String> expiryErrors = paymentRequestValidator.validateExpiry(postPaymentRequest);
    if (!expiryErrors.isEmpty()) {
      LOG.error("Card in the request with request id {} wad expired during submission process", requestId);
      throw new PaymentRejectedException(expiryErrors);
    }

    String requestFingerprint = fingerprint(postPaymentRequest);
    SubmissionClaim claim = new SubmissionClaim(requestFingerprint);
    // Two requests can both pass Step 2 check duplication stage before either claims the ID.
    // Only the request that creates the claim atomically can call the bank.
    Optional<SubmissionClaim> previous = paymentsRepository.claimSubmission(requestId, claim);
    if (previous.isPresent()) {
      LOG.info("Replay the request with same request id {} and fingerprint and return the previous response", requestId);
      return replay(requestId, requestFingerprint, previous);
    }
    return submitAndSave(postPaymentRequest, claim);
  }

  private PostPaymentResponse submitAndSave(PostPaymentRequest request, SubmissionClaim claim) {
    try {
      PaymentStatus status = acquiringBankClient.submitPayment(request);
      PostPaymentResponse response = createPaymentResponse(request, status);
      paymentsRepository.add(response);
      LOG.info("Payment request request id {} is processed successfully with status {}", request.getRequestId(), response.getStatus());
      return response;
    } catch (EventProcessingException exception) {
      // TODO: [Future Enhancement] Reconcile unknown bank outcomes through signed webhooks or a status lookup in async ways.
      claim.recordFailure(exception);
      throw exception;
    } catch (RuntimeException exception) {
      LOG.error("Unexpected payment processing failure ({})", exception.getClass().getSimpleName());
      EventProcessingException failure = internalError();
      claim.recordFailure(failure);
      throw failure;
    }
  }

  private PostPaymentResponse createPaymentResponse(PostPaymentRequest request, PaymentStatus status) {
    PostPaymentResponse payment = new PostPaymentResponse();
    payment.setId(UUID.randomUUID());
    payment.setPostRequestId(request.getRequestId());
    payment.setStatus(status);
    String cardNumber = request.getCardNumber();
    payment.setCardNumberLastFour(Integer.parseInt(cardNumber.substring(cardNumber.length() - 4)));
    payment.setExpiryMonth(request.getExpiryMonth());
    payment.setExpiryYear(request.getExpiryYear());
    payment.setCurrency(request.getCurrency());
    payment.setAmount(request.getAmount());
    return payment;
  }

  private String fingerprint(PostPaymentRequest request) {
    // This in-memory fingerprint is for detecting identical retries without retaining raw card details.
    String fields = request.getCardNumber() + ":" + request.getExpiryMonth() + ":"
        + request.getExpiryYear() + ":" + request.getCurrency() + ":" + request.getAmount()
        + ":" + request.getCvv();
    try {
      Mac mac = Mac.getInstance(HMAC_ALGORITHM);
      mac.init(fingerprintKey);
      return HexFormat.of().formatHex(mac.doFinal(fields.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException exception) {
      throw internalError();
    }
  }

  private SecretKey generateFingerprintKey() {
    try {
      return KeyGenerator.getInstance(HMAC_ALGORITHM).generateKey();
    } catch (GeneralSecurityException exception) {
      throw new IllegalStateException("Could not initialize request fingerprints", exception);
    }
  }

  private EventProcessingException internalError() {
    return new EventProcessingException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Unexpected payment gateway failure");
  }

  private GetPaymentResponse convertToGetPaymentResponse(PostPaymentResponse postPaymentResponse) {
    GetPaymentResponse getPaymentResponse = new GetPaymentResponse();
    getPaymentResponse.setId((postPaymentResponse.getId()));
    getPaymentResponse.setStatus(postPaymentResponse.getStatus());
    getPaymentResponse.setCardNumberLastFour(postPaymentResponse.getCardNumberLastFour());
    getPaymentResponse.setExpiryMonth(postPaymentResponse.getExpiryMonth());
    getPaymentResponse.setExpiryYear(postPaymentResponse.getExpiryYear());
    getPaymentResponse.setCurrency(postPaymentResponse.getCurrency());
    getPaymentResponse.setAmount(postPaymentResponse.getAmount());
    getPaymentResponse.setRequestId(postPaymentResponse.getPostRequestId());
    return getPaymentResponse;
  }
}
