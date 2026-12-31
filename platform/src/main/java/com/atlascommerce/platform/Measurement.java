package com.atlascommerce.platform;

import io.micrometer.core.instrument.Tags;
import java.util.function.Supplier;

/**
 * A number that we must ask for, for example with a query.
 *
 * @param name such as "atlas.orders.stuck"
 * @param source may be slow and may fail. {@link MeasurementJob} calls it in the background
 */
public record Measurement(
    String name, String description, Tags tags, Supplier<? extends Number> source) {

  public Measurement(String name, String description, Supplier<? extends Number> source) {
    this(name, description, Tags.empty(), source);
  }
}
