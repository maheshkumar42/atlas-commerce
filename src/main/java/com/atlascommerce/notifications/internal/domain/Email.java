package com.atlascommerce.notifications.internal.domain;

import com.atlascommerce.fulfillment.ShipmentTracking;

/** What the customer reads. */
public record Email(String subject, String text) {

  /**
   * @param parcel null if the notification is not about a parcel
   */
  public static Email about(Notification notification, ShipmentTracking parcel) {
    String detail = notification.detail();
    var email =
        switch (notification.type()) {
          case ORDER_CONFIRMED ->
              new Email(
                  "We received your order",
                  """
                  Thank you for your order. We are packing it now.

                  The amount is reserved on your card. We take it when we send your parcel.
                  You can cancel the order until then.
                  """);
          case ORDER_REJECTED ->
              new Email(
                  "We cannot accept your order",
                  """
                  Sorry, we cannot accept your order. %s

                  You paid nothing.
                  """
                      .formatted(detail));
          case ORDER_CANCELLED ->
              new Email(
                  "Your order was cancelled",
                  """
                  Your order was cancelled. %s

                  You paid nothing. If your bank still shows the amount, it disappears soon.
                  """
                      .formatted(detail));
          case PAYMENT_REFUNDED ->
              new Email(
                  "We sent you a refund",
                  """
                  We returned %s to your card. Your bank may need a few days to show it.
                  """
                      .formatted(detail));
          case ORDER_SHIPPED ->
              new Email(
                  "Your order is on its way",
                  """
                  Your parcel has left our warehouse, and we charged your card.

                  Carrier: %s
                  Tracking number: %s
                  """
                      .formatted(parcel.carrier(), parcel.trackingNumber()));
          case ORDER_DELIVERED ->
              new Email("Your order was delivered", "Your parcel has arrived. Enjoy!\n");
          case DELIVERY_FAILED ->
              new Email(
                  "We could not deliver your order",
                  """
                  Sorry, your parcel did not arrive. The reason: %s

                  You get all your money back. We send you another email when it is on its way.
                  """
                      .formatted(parcel.updates().getLast().note()));
        };
    return new Email(email.subject(), email.text() + "\nOrder: " + notification.orderId() + "\n");
  }
}
