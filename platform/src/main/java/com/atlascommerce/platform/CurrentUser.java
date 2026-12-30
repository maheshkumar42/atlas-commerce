package com.atlascommerce.platform;

import java.security.Principal;
import java.util.UUID;

public final class CurrentUser {

  private CurrentUser() {}

  /** The name of a signed-in user is the subject of the access token, which is the user's ID. */
  public static UUID id(Principal principal) {
    return UUID.fromString(principal.getName());
  }
}
