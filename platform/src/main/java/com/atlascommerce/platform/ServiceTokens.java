package com.atlascommerce.platform;

import org.springframework.http.client.ClientHttpRequestInterceptor;

/** Lets a service call the internal API of other services. */
@FunctionalInterface
public interface ServiceTokens {

  /**
   * Adds an access token to every request of an HTTP client.
   *
   * @param permissions only what the other service needs to see. It could use the token itself, so
   *     never add a permission for a third service.
   */
  ClientHttpRequestInterceptor signIn(String... permissions);
}
