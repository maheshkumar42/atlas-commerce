package com.atlascommerce.orders.internal.domain;

import jakarta.persistence.Embeddable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Where an order is sent. It is copied into the order, so later changes do not affect it.
 *
 * @param line2 optional
 * @param region the state or province. Optional, because many countries have none.
 * @param country two capital letters, for example US
 */
@Embeddable
public record Address(
    @NotBlank @Size(max = 100) String recipient,
    @NotBlank @Size(max = 200) String line1,
    @Size(max = 200) String line2,
    @NotBlank @Size(max = 100) String city,
    @Size(max = 100) String region,
    @NotBlank @Size(max = 20) String postalCode,
    @NotNull @Pattern(regexp = "[A-Z]{2}") String country) {

  public Address {
    recipient = clean(recipient);
    line1 = clean(line1);
    line2 = clean(line2);
    city = clean(city);
    region = clean(region);
    postalCode = clean(postalCode);
  }

  private static String clean(String text) {
    return text == null || text.isBlank() ? null : text.strip();
  }

  /** Keeps personal data out of the logs. */
  @Override
  public String toString() {
    return "Address[hidden]";
  }
}
