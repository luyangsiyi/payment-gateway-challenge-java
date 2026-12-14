package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.model.SubmissionClaim;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentsRepository {

  private final ConcurrentMap<UUID, PostPaymentResponse> payments = new ConcurrentHashMap<>();
  private final ConcurrentMap<String, SubmissionClaim> submissionClaims = new ConcurrentHashMap<>();

  public void add(PostPaymentResponse payment) {
    payments.put(payment.getId(), payment);
  }

  public Optional<PostPaymentResponse> get(UUID id) {
    return Optional.ofNullable(payments.get(id));
  }

  public Optional<PostPaymentResponse> getByRequestId(String requestId) {
    if (requestId == null) {
      return Optional.empty();
    }
    return payments.values().stream()
        .filter(payment -> requestId.equals(payment.getPostRequestId()))
        .findFirst();
  }

  public Optional<String> getFingerprint(String requestId) {
    return getSubmissionClaim(requestId).map(SubmissionClaim::getFingerprint);
  }

  public Optional<SubmissionClaim> getSubmissionClaim(String requestId) {
    return Optional.ofNullable(submissionClaims.get(requestId));
  }

  public Optional<SubmissionClaim> claimSubmission(String requestId, SubmissionClaim claim) {
    return Optional.ofNullable(submissionClaims.putIfAbsent(requestId, claim));
  }

}
