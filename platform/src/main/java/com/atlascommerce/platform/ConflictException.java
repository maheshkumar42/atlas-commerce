package com.atlascommerce.platform;

import java.util.Map;

/** The request conflicts with the current state of the data. Returned as HTTP 409. */
public class ConflictException extends RuntimeException {

  private final transient Map<String, Object> details;

  public ConflictException(String message) {
    this(message, Map.of());
  }

  /**
   * @param details extra fields for the error response, for example the new total
   */
  public ConflictException(String message, Map<String, Object> details) {
    super(message);
    this.details = details;
  }

  public Map<String, Object> details() {
    return details;
  }
}
