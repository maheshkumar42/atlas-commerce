package com.atlascommerce.payments.internal.domain;

import com.atlascommerce.platform.BaseEntity;
import com.atlascommerce.platform.Money;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The payment of one order, with everything we asked the provider to do for it. */
@Entity
@Table(schema = "payments", name = "payment")
public class Payment extends BaseEntity {

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Column(nullable = false, updatable = false)
  private BigDecimal amount;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 30)
  private PaymentState state;

  /** Needed to repeat the request while its result is unknown. Deleted after that. */
  @Column(length = 100)
  private String token;

  /** The provider's ID for the money it holds. */
  @Column(length = 100)
  private String authorizationId;

  @ElementCollection
  @CollectionTable(
      schema = "payments",
      name = "payment_operation",
      joinColumns = @JoinColumn(name = "payment_id"))
  @OrderColumn(name = "position")
  private List<Operation> operations = new ArrayList<>();

  /** Required by JPA. */
  protected Payment() {}

  private Payment(UUID orderId, Money amount, PaymentState state) {
    this.orderId = orderId;
    this.amount = amount.amount();
    this.state = state;
  }

  public static Payment authorizing(UUID orderId, Money amount, String token) {
    var payment = new Payment(orderId, amount, PaymentState.AUTHORIZATION_PENDING);
    payment.token = token;
    payment.operations.add(Operation.start(Operation.Type.AUTHORIZE));
    return payment;
  }

  /** Takes the place of the order's payment, so that a late request cannot start one. */
  public static Payment cancelledBeforeItStarted(UUID orderId, Money amount) {
    return new Payment(orderId, amount, PaymentState.VOIDED);
  }

  /** Starts giving the money back to the customer's card, if some is held. */
  public void startVoiding() {
    if (state == PaymentState.AUTHORIZED) {
      moveTo(PaymentState.VOID_PENDING);
      operations.add(Operation.start(Operation.Type.VOID));
    }
  }

  /**
   * Saves the provider's answer. Does nothing if another thread already saved it.
   *
   * @param reference the provider's ID for the money it holds
   */
  public void succeeded(UUID key, String reference) {
    finish(key, Operation.Result.SUCCEEDED, null)
        .ifPresent(type -> {
          switch (type) {
            case AUTHORIZE -> {
              moveTo(PaymentState.AUTHORIZED);
              authorizationId = reference;
              token = null;
            }
            case VOID -> moveTo(PaymentState.VOIDED);
          }
        });
  }

  /** Saves that the provider refused. Does nothing if another thread already saved it. */
  public void declined(UUID key, String reason) {
    finish(key, Operation.Result.DECLINED, reason)
        .ifPresent(type -> {
          if (type != Operation.Type.AUTHORIZE) {
            throw new IllegalStateException("The provider refused to void payment " + getId());
          }
          moveTo(PaymentState.DECLINED);
          token = null;
        });
  }

  /** Returns the type of the operation if it was still pending. */
  private Optional<Operation.Type> finish(UUID key, Operation.Result result, String detail) {
    var pending = getPendingOperation().filter(operation -> operation.key().equals(key));
    pending.ifPresent(operation ->
        operations.set(operations.indexOf(operation), operation.finish(result, detail)));
    return pending.map(Operation::type);
  }

  private void moveTo(PaymentState next) {
    if (!state.canBecome(next)) {
      throw new IllegalStateException(
          "Payment " + getId() + " is " + state + " and cannot become " + next);
    }
    this.state = next;
  }

  /** The operation whose result we do not know yet. There is never more than one. */
  public Optional<Operation> getPendingOperation() {
    return operations.stream().filter(Operation::isPending).findFirst();
  }

  public UUID getOrderId() {
    return orderId;
  }

  public Money getAmount() {
    return Money.usd(amount);
  }

  public PaymentState getState() {
    return state;
  }

  public String getToken() {
    return token;
  }

  public String getAuthorizationId() {
    return authorizationId;
  }

  public List<Operation> getOperations() {
    return List.copyOf(operations);
  }
}
