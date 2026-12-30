package com.atlascommerce.payments;

/** What the orders module needs to know about a payment. */
public enum PaymentStatus {
  /** The money is held for us. */
  AUTHORIZED,
  /** We have the money. */
  CAPTURED,
  /** The provider said no. */
  DECLINED,
  /** The result is not known yet. Ask again later, and never assume that it failed. */
  UNKNOWN,
  /** The payment was cancelled. */
  CANCELLED
}
