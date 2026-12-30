package com.atlascommerce.payments;

/** What the orders module needs to know about a payment. */
public enum PaymentStatus {
  /** The money is held for us. */
  AUTHORIZED,
  /** The customer's bank said no. No money is held. */
  DECLINED,
  /** The result is not known yet. Ask again later, and never assume that it failed. */
  UNKNOWN,
  /** The payment was cancelled. */
  CANCELLED
}
