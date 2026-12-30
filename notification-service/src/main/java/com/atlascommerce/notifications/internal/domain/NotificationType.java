package com.atlascommerce.notifications.internal.domain;

/** What an email tells the customer. */
public enum NotificationType {
  ORDER_CONFIRMED,
  ORDER_REJECTED,
  ORDER_CANCELLED,
  PAYMENT_REFUNDED,
  ORDER_SHIPPED,
  ORDER_DELIVERED,
  DELIVERY_FAILED;

  /** Whether the email says something about the parcel, such as its tracking number. */
  public boolean needsParcel() {
    return this == ORDER_SHIPPED || this == DELIVERY_FAILED;
  }
}
