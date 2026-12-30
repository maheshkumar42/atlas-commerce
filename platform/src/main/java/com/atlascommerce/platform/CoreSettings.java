package com.atlascommerce.platform;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * How a service calls the core. If one of these is missing, the service does not start.
 *
 * @param service the name it signs in with
 * @param timeout for connecting, and again for the answer
 */
@ConfigurationProperties("atlas.core")
@Validated
record CoreSettings(
    @NotNull URI url,
    @NotBlank String service,
    @NotBlank String secret,
    @NotNull Duration timeout) {}
