package com.atlascommerce.fulfillment;

import jakarta.persistence.Embeddable;

/** The address on the parcel. The orders module has already checked it. */
@Embeddable
public record DeliveryAddress(
    String recipient,
    String line1,
    String line2,
    String city,
    String region,
    String postalCode,
    String country) {

  /** Keeps personal data out of the logs. */
  @Override
  public String toString() {
    return "DeliveryAddress[hidden]";
  }
}
