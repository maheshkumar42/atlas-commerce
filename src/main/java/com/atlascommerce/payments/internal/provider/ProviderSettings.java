package com.atlascommerce.payments.internal.provider;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How to reach the payment provider.
 *
 * @param timeout how long to wait for an answer. After that, the result is unknown.
 */
@ConfigurationProperties("atlas.payment-provider")
record ProviderSettings(URI url, Duration timeout) {

  ProviderSettings {
    if (url == null || timeout == null || !timeout.isPositive()) {
      throw new IllegalArgumentException("The payment provider needs a URL and a timeout");
    }
  }
}
