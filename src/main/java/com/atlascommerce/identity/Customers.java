package com.atlascommerce.identity;

import java.util.Optional;
import java.util.UUID;

/** Lets other modules reach a customer without storing personal data themselves. */
public interface Customers {

  /** Returns the current email address, or nothing if the account does not exist. */
  Optional<String> findEmail(UUID customerId);
}
