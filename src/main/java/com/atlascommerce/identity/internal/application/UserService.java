package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.internal.domain.Role;
import com.atlascommerce.identity.internal.domain.UserAccount;
import com.atlascommerce.identity.internal.persistence.LoginSessionRepository;
import com.atlascommerce.identity.internal.persistence.UserRepository;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Constraints;
import com.atlascommerce.platform.NotFoundException;
import com.atlascommerce.platform.Versions;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

  private final UserRepository users;
  private final LoginSessionRepository sessions;
  private final PasswordEncoder passwords;

  UserService(UserRepository users, LoginSessionRepository sessions, PasswordEncoder passwords) {
    this.users = users;
    this.sessions = sessions;
    this.passwords = passwords;
  }

  /** New accounts are always customers. Only an administrator can add other roles. */
  public UserView register(String email, String password) {
    return create(email, password, Role.CUSTOMER);
  }

  UserView create(String email, String password, Role role) {
    var user = new UserAccount(email, passwords.encode(password), role);
    try {
      return UserView.of(users.saveAndFlush(user));
    } catch (DataIntegrityViolationException e) {
      if (Constraints.isViolated("uk_user_account_email", e)) {
        throw new ConflictException("An account with this email already exists.");
      }
      throw e;
    }
  }

  @Transactional(readOnly = true)
  public UserView get(UUID id) {
    return UserView.of(find(id));
  }

  @Transactional(readOnly = true)
  public UserView findByEmail(String email) {
    return users
        .findByEmail(UserAccount.normalize(email))
        .map(UserView::of)
        .orElseThrow(() -> new NotFoundException("No account has this email."));
  }

  @Transactional
  public UserView changeRoles(UUID id, Set<Role> roles, long expectedVersion, UUID administrator) {
    requireSomeoneElse(id, administrator);
    UserAccount user = find(id);
    Versions.requireMatch(user, expectedVersion);
    user.changeRoles(roles);
    return UserView.of(users.saveAndFlush(user));
  }

  @Transactional
  public UserView activate(UUID id) {
    UserAccount user = find(id);
    user.activate();
    return UserView.of(users.saveAndFlush(user));
  }

  /** Also ends every login, so the user cannot get new access tokens. */
  @Transactional
  public UserView deactivate(UUID id, UUID administrator) {
    requireSomeoneElse(id, administrator);
    UserAccount user = find(id);
    user.deactivate();
    UserView view = UserView.of(users.saveAndFlush(user));
    sessions.deleteByUser(id);
    return view;
  }

  /** Prevents the last administrator from locking everyone out by accident. */
  private static void requireSomeoneElse(UUID id, UUID administrator) {
    if (id.equals(administrator)) {
      throw new ConflictException("You cannot change your own access.");
    }
  }

  private UserAccount find(UUID id) {
    return users
        .findById(id)
        .orElseThrow(() -> new NotFoundException("User " + id + " does not exist."));
  }
}
