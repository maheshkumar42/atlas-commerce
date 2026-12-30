package com.atlascommerce.platform;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How a service calls the core.
 *
 * @param service the name it signs in with
 * @param timeout for connecting, and again for the answer
 */
@ConfigurationProperties("atlas.core")
record CoreSettings(URI url, String service, String secret, Duration timeout) {}
