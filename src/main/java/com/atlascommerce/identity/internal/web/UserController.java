package com.atlascommerce.identity.internal.web;

import com.atlascommerce.identity.internal.application.PasswordService;
import com.atlascommerce.identity.internal.application.UserService;
import com.atlascommerce.identity.internal.application.UserView;
import com.atlascommerce.identity.internal.domain.Role;
import com.atlascommerce.platform.Access;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize(Access.MANAGE_USERS)
@RequestMapping("/api/v1/users")
class UserController {

  record FindUserRequest(@NotBlank @Size(max = 254) String email) {}

  record ChangeRolesRequest(@NotEmpty Set<@NotNull Role> roles, @NotNull Long version) {}

  record ChangePasswordRequest(
      @NotBlank @Size(max = 100) String currentPassword, @NewPassword String newPassword) {}

  private final UserService users;
  private final PasswordService passwords;

  UserController(UserService users, PasswordService passwords) {
    this.users = users;
    this.passwords = passwords;
  }

  @GetMapping("/me")
  @PreAuthorize(Access.SIGNED_IN)
  UserView me(Principal principal) {
    return users.get(userId(principal));
  }

  /** Ends every login, so the client must sign in again. */
  @PostMapping("/me/password")
  @PreAuthorize(Access.SIGNED_IN)
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void changePassword(@Valid @RequestBody ChangePasswordRequest request, Principal principal) {
    passwords.change(userId(principal), request.currentPassword(), request.newPassword());
  }

  @GetMapping("/{id}")
  UserView get(@PathVariable UUID id) {
    return users.get(id);
  }

  /** Uses POST because URLs are often logged, and an email is personal data. */
  @PostMapping("/search")
  UserView search(@Valid @RequestBody FindUserRequest request) {
    return users.findByEmail(request.email());
  }

  @PutMapping("/{id}/roles")
  UserView changeRoles(
      @PathVariable UUID id, @Valid @RequestBody ChangeRolesRequest request, Principal principal) {
    return users.changeRoles(id, request.roles(), request.version(), userId(principal));
  }

  @PostMapping("/{id}/activate")
  UserView activate(@PathVariable UUID id) {
    return users.activate(id);
  }

  @PostMapping("/{id}/deactivate")
  UserView deactivate(@PathVariable UUID id, Principal principal) {
    return users.deactivate(id, userId(principal));
  }

  /** The name of a signed-in user is the subject of the access token, which is the user's ID. */
  private static UUID userId(Principal principal) {
    return UUID.fromString(principal.getName());
  }
}
