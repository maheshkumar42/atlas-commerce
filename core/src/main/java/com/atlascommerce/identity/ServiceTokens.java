package com.atlascommerce.identity;

/** Lets other modules of the core call other services. */
public interface ServiceTokens {

  /** Returns a new access token that is valid for some minutes and allows only this. */
  String create(String permission);
}
