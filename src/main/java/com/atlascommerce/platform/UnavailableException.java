package com.atlascommerce.platform;

/** Another system that we need does not answer. Returned as HTTP 503. */
public class UnavailableException extends RuntimeException {

  public UnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
