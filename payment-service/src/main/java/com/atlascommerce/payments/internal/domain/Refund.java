package com.atlascommerce.payments.internal.domain;

import com.atlascommerce.platform.Backoff;
import com.atlascommerce.platform.BaseEntity;
import com.atlascommerce.platform.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Money that goes back to the customer. Its ID is also the key we send to the provider, so the
 * provider returns the money only once.
 */
@Entity
@Table(schema = "payments", name = "refund")
public class Refund extends BaseEntity {

  public enum State {
    PENDING,
    SUCCEEDED,
    FAILED
  }

  @Column(nullable = false, updatable = false)
  private UUID paymentId;

  /** Chosen by the client. Recognizes a repeated request. */
  @Column(nullable = false, updatable = false)
  private UUID idempotencyKey;

  @Column(nullable = false, updatable = false)
  private BigDecimal amount;

  @Column(nullable = false, updatable = false, length = 200)
  private String reason;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private State state = State.PENDING;

  /** Why the provider refused it, or null. */
  @Column(length = 200)
  private String failure;

  /** When a job continues this refund, if it is still pending then. */
  @Column(nullable = false)
  private Instant nextAttemptAt;

  /** Required by JPA. */
  protected Refund() {}

  public Refund(UUID paymentId, UUID idempotencyKey, Money amount, String reason) {
    this.paymentId = paymentId;
    this.idempotencyKey = idempotencyKey;
    this.amount = amount.amount();
    this.reason = reason;
    Instant now = Instant.now();
    this.nextAttemptAt = Backoff.nextAttempt(now, now);
  }

  /** Tells whether a repeated request asks for the same thing as the first one. */
  public boolean matches(Money amount, String reason) {
    return getAmount().equals(amount) && this.reason.equals(reason);
  }

  public void planNextAttempt(Instant now) {
    nextAttemptAt = Backoff.nextAttempt(getCreatedAt(), now);
  }

  public void succeed() {
    finish(State.SUCCEEDED);
  }

  public void fail(String failure) {
    finish(State.FAILED);
    this.failure = failure;
  }

  private void finish(State result) {
    if (!isPending()) {
      throw new IllegalStateException("Refund " + getId() + " is already " + state);
    }
    state = result;
  }

  public boolean isPending() {
    return state == State.PENDING;
  }

  public UUID getPaymentId() {
    return paymentId;
  }

  public Money getAmount() {
    return Money.usd(amount);
  }

  public String getReason() {
    return reason;
  }

  public State getState() {
    return state;
  }

  public String getFailure() {
    return failure;
  }
}
