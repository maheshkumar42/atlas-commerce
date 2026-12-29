package com.atlascommerce.identity.internal.web;

import com.atlascommerce.identity.internal.application.LoginService;
import com.atlascommerce.identity.internal.application.Tokens;
import com.atlascommerce.identity.internal.application.UserService;
import com.atlascommerce.identity.internal.application.UserView;
import com.atlascommerce.platform.Access;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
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
      @NotBlank @Email @Size(max = 254) String email, @NotNull @Size(min = 12) String password) {

    /** The limit of bcrypt. */
    @Schema(hidden = true)
    @AssertTrue(message = "password must not be longer than 72 bytes")
    boolean isPasswordShortEnough() {
      return password == null || password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
  }

  record LoginRequest(
      @NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 100) String password) {}

  record RefreshTokenRequest(@NotBlank @Size(max = 200) String refreshToken) {}

  private final UserService users;
  private final LoginService logins;

  AuthController(UserService users, LoginService logins) {
    this.users = users;
    this.logins = logins;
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
}
