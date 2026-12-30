package com.atlascommerce.platform;

/** The requested resource does not exist. Returned to the client as HTTP 404. */
public class NotFoundException extends RuntimeException {

  public NotFoundException(String message) {
    super(message);
  }
}
