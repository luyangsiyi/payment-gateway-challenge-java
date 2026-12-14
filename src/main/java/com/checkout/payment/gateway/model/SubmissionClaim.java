package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.exception.EventProcessingException;

public class SubmissionClaim {

  private final String fingerprint;
  private volatile EventProcessingException failure;

  public SubmissionClaim(String fingerprint) {
    this.fingerprint = fingerprint;
  }

  public String getFingerprint() {
    return fingerprint;
  }

  public EventProcessingException getFailure() {
    return failure;
  }

  public void recordFailure(EventProcessingException failure) {
    this.failure = failure;
  }
}
