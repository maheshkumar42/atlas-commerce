package com.atlascommerce.identity.internal.web;

import com.atlascommerce.identity.internal.application.ServiceLogin;
import com.atlascommerce.identity.internal.application.TokenKey;
import com.atlascommerce.identity.internal.application.UserService;
import com.atlascommerce.platform.Access;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** For other services, not for people. The folder "contracts" describes the answers. */
@Hidden
@RestController
class ServiceController {

  /**
   * @param permissions missing in requests of older versions, which then get all they may have
   */
  record LoginRequest(
      @NotBlank String service, @NotBlank String secret, Set<@NotBlank String> permissions) {}

  record CustomerEmail(String email) {}

  private final ServiceLogin logins;
  private final TokenKey key;
  private final UserService users;

  ServiceController(ServiceLogin logins, TokenKey key, UserService users) {
    this.logins = logins;
    this.key = key;
    this.users = users;
  }

  @PreAuthorize(Access.PUBLIC)
  @GetMapping("/.well-known/jwks.json")
  Map<String, Object> publicKeys() {
    return key.publicKeys();
  }

  @PreAuthorize(Access.PUBLIC)
  @PostMapping("/internal/v1/service-tokens")
  ServiceLogin.ServiceToken login(@Valid @RequestBody LoginRequest request) {
    return logins.login(request.service(), request.secret(), request.permissions());
  }

  @PreAuthorize(Access.READ_CUSTOMERS)
  @GetMapping("/internal/v1/customers/{id}/email")
  CustomerEmail getEmail(@PathVariable UUID id) {
    return new CustomerEmail(users.get(id).email());
  }
}
