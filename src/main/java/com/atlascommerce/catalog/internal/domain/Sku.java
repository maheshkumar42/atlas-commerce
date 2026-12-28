package com.atlascommerce.catalog.internal.domain;

import jakarta.persistence.Embeddable;
import java.util.regex.Pattern;

/** A stock keeping unit: the unique business code of a product, such as BOOK-JAVA-01. */
@Embeddable
public record Sku(String value) {

  public static final String FORMAT = "[A-Z0-9][A-Z0-9-]{2,39}";

  private static final Pattern PATTERN = Pattern.compile(FORMAT);

  public Sku {
    if (value == null || !PATTERN.matcher(value).matches()) {
      throw new IllegalArgumentException("Invalid SKU: " + value);
    }
  }
}
