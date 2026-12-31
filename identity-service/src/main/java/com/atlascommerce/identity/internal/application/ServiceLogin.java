package com.atlascommerce.identity.internal.application;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.atlascommerce.identity.internal.domain.ServiceAccount;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;

/** Lets other services sign in. Their secrets are random and long, so guessing is hopeless. */
@Service
@EnableConfigurationProperties(ServiceLogin.Settings.class)
public class ServiceLogin {

  /**
   * @param serviceSecrets by the name of the service
   */
  @ConfigurationProperties("atlas.security")
  record Settings(Map<String, String> serviceSecrets) {}

  public record ServiceToken(String accessToken, long expiresInSeconds) {

    /** Keeps the token out of logs. */
    @Override
    public String toString() {
      return "ServiceToken[hidden]";
    }
  }

  private final AccessTokens tokens;
  private final Settings settings;

  ServiceLogin(AccessTokens tokens, Settings settings) {
    this.tokens = tokens;
    this.settings = settings;
  }

  /**
   * @param permissions what the token is for, or null for everything that the service may do
   */
  public ServiceToken login(String service, String secret, Set<String> permissions) {
    var account =
        ServiceAccount.find(service)
            .filter(found -> isCorrect(settings.serviceSecrets().get(found.serviceName()), secret))
            .orElseThrow(() -> new BadCredentialsException("The service or the secret is wrong."));
    if (permissions != null && !account.permissions().containsAll(permissions)) {
      throw new BadCredentialsException("The service must not do this.");
    }
    return new ServiceToken(
        tokens.create(
            account.serviceName(), permissions == null ? account.permissions() : permissions),
        AccessTokens.TIME_LIMIT.toSeconds());
  }

  /** Takes the same time for every wrong secret, so nobody can find it letter by letter. */
  private static boolean isCorrect(String expected, String secret) {
    return expected != null
        && !expected.isBlank()
        && MessageDigest.isEqual(expected.getBytes(UTF_8), secret.getBytes(UTF_8));
  }
}
