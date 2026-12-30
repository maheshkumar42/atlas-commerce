package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.internal.domain.Role;
import com.atlascommerce.identity.internal.domain.UserAccount;
import java.util.Set;
import java.util.UUID;

/** An account without its password hash. */
public record UserView(UUID id, String email, Set<Role> roles, boolean active, long version) {

  static UserView of(UserAccount user) {
    return new UserView(
        user.getId(), user.getEmail(), user.getRoles(), user.isActive(), user.getVersion());
  }
}
