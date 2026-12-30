package com.atlascommerce.notifications.internal.domain;

import java.util.List;

/** What an email says about a parcel. The core knows more, but we read only what we need. */
public record Parcel(String carrier, String trackingNumber, List<Update> updates) {

  /**
   * @param note may be null
   */
  public record Update(String note) {}
}
