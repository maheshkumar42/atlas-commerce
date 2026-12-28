package com.atlascommerce.platform;

/** The request conflicts with the current state of the data. Returned as HTTP 409. */
public class ConflictException extends RuntimeException {

  public ConflictException(String message) {
    super(message);
  }
}
