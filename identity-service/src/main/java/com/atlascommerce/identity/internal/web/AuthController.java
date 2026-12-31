package com.atlascommerce.identity.internal.web;

import com.atlascommerce.identity.internal.application.LoginService;
import com.atlascommerce.identity.internal.application.PasswordService;
import com.atlascommerce.identity.internal.application.Tokens;
import com.atlascommerce.identity.internal.application.UserService;
import com.atlascommerce.identity.internal.application.UserView;
import com.atlascommerce.platform.Access;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize(Access.PUBLIC)
@RequestMapping("/api/v1/auth")
class AuthController {

  record RegisterRequest(
      @NotBlank @Email @Size(max = 254) String email, @NewPassword String password) {}

  record LoginRequest(
      @NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 100) String password) {}

  record RefreshTokenRequest(@NotBlank @Size(max = 200) String refreshToken) {}

  record ResetRequest(@NotBlank @Size(max = 254) String email) {}

  record ConfirmResetRequest(
      @NotBlank @Size(max = 200) String code, @NewPassword String newPassword) {}

  private final UserService users;
  private final LoginService logins;
  private final PasswordService passwords;

  AuthController(UserService users, LoginService logins, PasswordService passwords) {
    this.users = users;
    this.logins = logins;
    this.passwords = passwords;
  }

  @PostMapping("/register")
  @ResponseStatus(HttpStatus.CREATED)
  UserView register(@Valid @RequestBody RegisterRequest request) {
    return users.register(request.email(), request.password());
  }

  @PostMapping("/login")
  Tokens login(@Valid @RequestBody LoginRequest request) {
    return logins.login(request.email(), request.password());
  }

  @PostMapping("/refresh")
  Tokens refresh(@Valid @RequestBody RefreshTokenRequest request) {
    return logins
        .refresh(request.refreshToken())
        .orElseThrow(() -> new BadCredentialsException("Sign in again."));
  }

  @PostMapping("/logout")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void logout(@Valid @RequestBody RefreshTokenRequest request) {
    logins.logout(request.refreshToken());
  }

  /** Always gives the same answer, so it does not reveal who has an account. */
  @PostMapping("/password-reset")
  @ResponseStatus(HttpStatus.ACCEPTED)
  void requestPasswordReset(@Valid @RequestBody ResetRequest request) {
    passwords.requestReset(request.email());
  }

  @PostMapping("/password-reset/confirm")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void resetPassword(@Valid @RequestBody ConfirmResetRequest request) {
    passwords.reset(request.code(), request.newPassword());
  }
}
