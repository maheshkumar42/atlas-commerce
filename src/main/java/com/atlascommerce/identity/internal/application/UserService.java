package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.Customers;
import com.atlascommerce.identity.internal.domain.Role;
import com.atlascommerce.identity.internal.domain.UserAccount;
import com.atlascommerce.identity.internal.persistence.LoginSessionRepository;
import com.atlascommerce.identity.internal.persistence.UserRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Constraints;
import com.atlascommerce.platform.NotFoundException;
import com.atlascommerce.platform.Versions;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class UserService implements Customers {

  private final UserRepository users;
  private final LoginSessionRepository sessions;
  private final PasswordEncoder passwords;
  private final AuditLog audit;
  private final TransactionTemplate transaction;

  UserService(
      UserRepository users,
      LoginSessionRepository sessions,
      PasswordEncoder passwords,
      AuditLog audit,
      TransactionTemplate transaction) {
    this.users = users;
    this.sessions = sessions;
    this.passwords = passwords;
    this.audit = audit;
    this.transaction = transaction;
  }

  /** New accounts are always customers. Only an administrator can add other roles. */
  public UserView register(String email, String password) {
    return create(email, password, Role.CUSTOMER);
  }

  UserView create(String email, String password, Role role) {
    var user = new UserAccount(email, passwords.encode(password), role);
    try {
      return transaction.execute(status -> {
        UserView view = UserView.of(users.saveAndFlush(user));
        audit.recordOwnAction("user.created", view.id(), "Role: " + role);
        return view;
      });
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

  @Override
  @Transactional(readOnly = true)
  public Optional<String> findEmail(UUID customerId) {
    return users.findById(customerId).map(UserAccount::getEmail);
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
    return save(user, "user.roles-changed", "Roles: " + new TreeSet<>(roles));
  }

  @Transactional
  public UserView activate(UUID id) {
    UserAccount user = find(id);
    user.activate();
    return save(user, "user.activated", "");
  }

  /** Also ends every login, so the user cannot get new access tokens. */
  @Transactional
  public UserView deactivate(UUID id, UUID administrator) {
    requireSomeoneElse(id, administrator);
    UserAccount user = find(id);
    user.deactivate();
    UserView view = save(user, "user.deactivated", "");
    sessions.deleteByUser(id);
    return view;
  }

  /** Prevents the last administrator from locking everyone out by accident. */
  private static void requireSomeoneElse(UUID id, UUID administrator) {
    if (id.equals(administrator)) {
      throw new ConflictException("You cannot change your own access.");
    }
  }

  private UserView save(UserAccount user, String action, String details) {
    UserView view = UserView.of(users.saveAndFlush(user));
    audit.record(action, view.id(), details);
    return view;
  }

  private UserAccount find(UUID id) {
    return users
        .findById(id)
        .orElseThrow(() -> new NotFoundException("User " + id + " does not exist."));
  }
}
