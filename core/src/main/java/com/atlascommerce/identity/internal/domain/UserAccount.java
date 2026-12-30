package com.atlascommerce.identity.internal.domain;

import com.atlascommerce.platform.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/** A person who can sign in. */
@Entity
@Table(schema = "identity", name = "user_account")
public class UserAccount extends BaseEntity {

  @Column(nullable = false, updatable = false, length = 254)
  private String email;

  @Column(nullable = false, length = 200)
  private String passwordHash;

  @Column(nullable = false)
  private boolean active;

  @ElementCollection(fetch = FetchType.EAGER)
  @CollectionTable(
      schema = "identity",
      name = "user_role",
      joinColumns = @JoinColumn(name = "user_id"))
  @Enumerated(EnumType.STRING)
  @Column(name = "role", nullable = false, length = 30)
  private Set<Role> roles = EnumSet.noneOf(Role.class);

  /** Required by JPA. */
  protected UserAccount() {}

  public UserAccount(String email, String passwordHash, Role role) {
    this.email = normalize(email);
    this.passwordHash = passwordHash;
    this.active = true;
    this.roles.add(role);
  }

  /** Makes "Ann@Example.com" and "ann@example.com" the same account. */
  public static String normalize(String email) {
    return email.strip().toLowerCase(Locale.ROOT);
  }

  public void changePassword(String newPasswordHash) {
    this.passwordHash = newPasswordHash;
  }

  public void changeRoles(Set<Role> newRoles) {
    roles.clear();
    roles.addAll(newRoles);
  }

  public void activate() {
    this.active = true;
  }

  public void deactivate() {
    this.active = false;
  }

  /** The permissions of all roles together, in a stable order. */
  public Set<String> permissions() {
    var permissions = new TreeSet<String>();
    roles.forEach(role -> permissions.addAll(role.permissions()));
    return permissions;
  }

  public String getEmail() {
    return email;
  }

  public String getPasswordHash() {
    return passwordHash;
  }

  public boolean isActive() {
    return active;
  }

  public Set<Role> getRoles() {
    return Set.copyOf(roles);
  }
}
